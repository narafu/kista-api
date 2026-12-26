package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.event.CycleCompletedEvent;
import com.kista.tradingcore.trading.application.event.CycleRotationFailedEvent;
import com.kista.tradingcore.trading.application.event.NewCycleStartedEvent;
import com.kista.tradingcore.trading.application.event.SeedShortageEvent;
import com.kista.tradingcore.trading.application.event.StrategyAutoPausedEvent;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyInfiniteDetail;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.util.NoSuchElementException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.kista.shared.kernel.StrategyDefaults;

// 사이클 종료(holdings==0) 시 재시작 정책(CycleRestartPolicy)에 따라 새 StrategyCycle + 시작 스냅샷 생성
// 자동 시작 꺼짐 → 전략 PAUSED / 켜짐 → 직전 사이클 최종 원장 기준 시드(손실은 전부, 수익은 재투자 비율만큼) — 증권사 잔고 조회 없음
// 완료 이벤트(CycleCompletedEvent) 발행도 여기서 — 어떤 리스너 예외든 PAUSE 보장 try 안에서 나가야 좀비(ACTIVE+종료 사이클)가 안 생긴다
// package-private — application/service 패키지 전용
@Service
@RequiredArgsConstructor
@Slf4j
class CycleRotationService {

    private final StrategyStore strategyStore;               // 활성 버전·분할 수 조회, 시스템 자동 일시중지(사이클 재등록 실패)
    private final CyclePositionStore cyclePositionStore;     // 다음 시드 계산용 최신 포지션(원장) 조회 (읽기 전용)
    private final CycleSnapshotCreator cycleSnapshotCreator; // StrategyCycle + CyclePosition 원자적 저장
    private final ApplicationEventPublisher eventPublisher;  // 새 사이클 시작 이벤트 발행 (재등록 완료) + 투자금 부족(관리자)·자동 일시정지·전환 실패(사용자) 알림
    private final CycleOrderStrategies cycleStrategies;      // 전략 타입별 최소금액 정책

    // 마감 리포트 청산 경로 — 완료 알림 → 새 사이클(또는 정책 PAUSED) → 결과 알림
    void rotate(Strategy strategy, StrategyCycle currentCycle, TradingAccount account, TradingUserProfile userProfile,
                BigDecimal price, PrivacyTradeBase privacyTradeBase) {
        List<Object> results;
        try {
            // 완료 이벤트는 맨 앞 — NewCycleStartedEvent보다 먼저 나가야 알림 순서가 유지된다
            eventPublisher.publishEvent(completedEvent(userProfile.userId(), strategy, account));
            results = openNext(userProfile.userId(), strategy, currentCycle, account, price, privacyTradeBase);
        } catch (RuntimeException e) {
            // 원래 예외는 그대로 전파해 TradingBatchGuard가 기존대로 관리자 알림·격리한다
            pauseAfterFailure(userProfile.userId(), strategy, account, e).ifPresent(failed -> {
                // 알림 실패가 원래 원인을 가리지 않게 suppressed로만 남긴다
                try {
                    eventPublisher.publishEvent(failed);
                } catch (RuntimeException notifyFailure) {
                    e.addSuppressed(notifyFailure);
                }
            });
            throw e;
        }
        // 결과 알림(1주 미만 정지·최소금액 미달·새 사이클 시작)은 try 밖 — 리스너 예외로 건강한 전략이 PAUSED되거나 정책 정지가 재등록 실패로 알려지지 않도록
        results.forEach(eventPublisher::publishEvent);
    }

    // 사이클 완료 알림 이벤트
    CycleCompletedEvent completedEvent(UUID userId, Strategy strategy, TradingAccount account) {
        return new CycleCompletedEvent(userId, account.id(), account.nickname(),
                strategy.type(), strategy.ticker(), strategy.cycleRestart(), false);
    }

    // 재시작 정책의 DB 단계만 — 새 사이클을 열거나 PAUSED로 바꾸고, 그 뒤 순서대로 발행할 알림을 돌려준다(발행하지 않는다)
    List<Object> openNext(UUID userId, Strategy strategy, StrategyCycle currentCycle, TradingAccount account,
                          BigDecimal price, PrivacyTradeBase privacyTradeBase) {
        if (!strategy.cycleRestart().autoStart()) {
            // 자동 시작 꺼짐 → 전략 PAUSED (연속 없음)
            strategyStore.updateStatusUnlessArchived(strategy.id(), StrategyStatus.PAUSED);
            log.info("[strategyId={}] 사이클 종료 (자동 시작 꺼짐) → PAUSED", strategy.id());
            return List.of();
        }

        // 시드는 전략 자신의 원장(마지막 CyclePosition.deposit)만으로 정한다 — 원장 이상으로 키울 수 없으므로 부족 분기가 없다
        BigDecimal ledger = calcLastPositionDeposit(strategy, currentCycle);
        // 손실 뒤엔 남은 돈 전부, 수익 뒤엔 시작 금액 + 수익 × 재투자 비율(시작 금액 0이면 원장 전액) — 비율 밖 수익은 미배정 현금으로 남는다
        BigDecimal targetSeed = currentCycle.nextSeed(strategy.cycleRestart(), ledger);

        // 1주도 못 사는 시드는 0회차 매수가 원장 상한에 막혀 교착 — 새 사이클 없이 PAUSED (가격 모르면 0 이하만 판정)
        // 관리자에게는 투자금 부족(started=false), 사용자에게는 자동 일시정지 알림
        boolean belowOneShare = price != null ? targetSeed.compareTo(price) < 0 : targetSeed.signum() <= 0;
        if (belowOneShare) {
            strategyStore.updateStatusUnlessArchived(strategy.id(), StrategyStatus.PAUSED);
            log.warn("[strategyId={}] 다음 사이클 투자금 1주 미만({} < {}) — 새 사이클 없이 PAUSED", strategy.id(), targetSeed, price);
            return List.of(
                    new SeedShortageEvent(account.nickname(), strategy.ticker(), targetSeed, false),
                    new StrategyAutoPausedEvent(userId, account.id(), account.nickname(),
                            strategy.type(), strategy.ticker(), targetSeed, price,
                            price != null && ledger.compareTo(price) >= 0)); // 원장으로는 1주를 살 수 있다 = 재투자 비율 때문에 부족하다
        }

        // 최소금액 가드 — 전략 타입별 정책은 전략 객체에 위임. 미달이어도 재등록 자체는 차단하지 않고
        // 정보성 알림만 발행한다(예전엔 여기서 재등록을 취소했으나, 그러면 새 사이클 없이 종료 사이클만 남는
        // "좀비 사이클" 상태가 되어 BatchContextFactory가 매 배치마다 오류 알림을 반복 발행했다) — 재시작 정책대로
        // 그대로 등록해 축소된 시드로라도 매매가 이어지게 하고, 부족 여부는 알림으로만 알린다
        int divisionCount = strategyStore.findActiveInfiniteDetail(strategy.id())
                .map(StrategyInfiniteDetail::divisionCount)
                .orElse(StrategyDefaults.DEFAULT_DIVISION_COUNT);
        BigDecimal minRequired = cycleStrategies.of(strategy.type()).minRequiredDeposit(
                price, privacyTradeBase == null ? null : privacyTradeBase.toPlan(), divisionCount);

        // 새 StrategyCycle + 시작 스냅샷 원자적 생성 (시드 결정 방식 stamp)
        StrategyVersion activeVersion = strategyStore.findActiveVersion(strategy.id())
                .orElseThrow(() -> new NoSuchElementException("활성 전략 버전이 없습니다: " + strategy.id()));
        cycleSnapshotCreator.createCycleAndSnapshot(strategy.id(), activeVersion.id(), targetSeed, price);
        log.info("[strategyId={}] 사이클 재등록 완료: {} → targetSeed={}", strategy.id(), strategy.cycleRestart().label(), targetSeed);

        List<Object> results = new ArrayList<>();
        if (minRequired != null && targetSeed.compareTo(minRequired) < 0) {
            log.warn("[strategyId={}] 최소금액 미달 — 축소된 시드로 재등록 진행: {} < {}", strategy.id(), targetSeed, minRequired);
            results.add(new SeedShortageEvent(account.nickname(), strategy.ticker(), targetSeed, true));
        }
        results.add(new NewCycleStartedEvent(userId, account.id(), account.nickname(),
                strategy.type(), strategy.ticker(), targetSeed)); // 사용자 알림 이벤트
        return results;
    }

    // 새 사이클을 못 열었을 때 — markEnded는 이미 커밋된 상태라 PAUSED로 두지 않으면 전략은 ACTIVE인 채 후속 사이클 없는 좀비로 남는다.
    // PAUSED + 종료 사이클은 StrategyService.reopenCycleIfEnded가 재개 시 처리한다.
    // 반환: 사용자에게 정지 사실과 재개 방법을 알릴 이벤트, PAUSE마저 실패하면 empty(원인은 cause의 suppressed)
    Optional<CycleRotationFailedEvent> pauseAfterFailure(UUID userId, Strategy strategy, TradingAccount account, RuntimeException cause) {
        log.error("[strategyId={}] 사이클 재등록 실패 → PAUSED 시도 (좀비 사이클 방지)", strategy.id(), cause);
        try {
            strategyStore.updateStatusUnlessArchived(strategy.id(), StrategyStatus.PAUSED);
        } catch (RuntimeException pauseFailure) {
            cause.addSuppressed(pauseFailure); // PAUSE마저 실패해도 원래 원인을 잃지 않는다 — 좀비는 BatchContextFactory가 보고
            return Optional.empty();
        }
        return Optional.of(new CycleRotationFailedEvent(userId, account.id(), account.nickname(),
                strategy.type(), strategy.ticker()));
    }

    // 마지막 CyclePosition의 deposit = 다음 시드의 내부 원장 기준
    private BigDecimal calcLastPositionDeposit(Strategy strategy, StrategyCycle currentCycle) {
        return cyclePositionStore.findLatestOneByStrategyId(strategy.id())
                .map(CyclePosition::deposit)
                .orElse(currentCycle.startAmount()); // fallback: 현재 사이클 시드
    }
}
