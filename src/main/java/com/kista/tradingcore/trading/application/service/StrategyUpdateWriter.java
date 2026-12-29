package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.application.service.SessionTradeDates;
import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.tradingcore.trading.domain.model.CycleRestartInput;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.trading.application.event.StrategyCapitalChangedEvent;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.service.support.OwnedStrategy;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.DepositAmounts;
import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyAction;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyDetail;
import com.kista.tradingcore.trading.domain.model.UpdateStrategyCommand;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.NoSuchElementException;
import java.util.UUID;

// StrategyService.update의 DB 쓰기 전용 — 전일종가 HTTP(최소 시드 검사)를 트랜잭션 밖에 두기 위해 분리 (StrategyCreationPersister·StrategyStateWriter와 같은 패턴)
// 메서드는 반드시 public — Spring 기본 proxy 모드는 non-public @Transactional을 무시(no-op)함
@Slf4j
@Service
@RequiredArgsConstructor
class StrategyUpdateWriter {

    private final StrategyStore strategyStore;
    private final AccountPort accountPort;
    private final StrategyCycleStore strategyCycleStore;    // 사이클 + 원장 차액 이력 기록
    private final CyclePositionStore cyclePositionStore;
    private final StrategyDetailAssembler detailAssembler;
    private final ApplicationEventPublisher eventPublisher; // stats 캐시 무효화 이벤트 발행
    private final Clock clock;                              // 이력 발생 시각·마감 리포트 창 판정 기준
    private final TradingBatchRunStore batchRunStore;       // 마감 리포트 마커 조회(리포트 창 거절)
    private final OrderStore orderStore;                    // 오늘 주문 조회(리포트 대상 판정)
    private final MarketCalendarPort marketCalendarPort;    // 실제 마감 리포트 시각
    private final StrategyLedgerBudget ledgerBudget;        // 체결 전 매수 약정 — 인출과 같은 정의
    private final SplitGuard splitGuard;                    // 주식분할 전후 시드 수정 거절

    private static final String ENDED_CYCLE = "종료된 사이클은 예수금을 수정할 수 없습니다. 재개한 뒤 수정해야 합니다.";

    @Transactional
    public StrategyDetail update(UUID strategyId, UUID requesterId, UpdateStrategyCommand cmd, BigDecimal minSeed) {
        OwnedStrategy owned = OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId);
        Strategy strategy = owned.strategy();
        requireUpdatable(strategy, cmd);

        CycleRestartPolicy cycleRestart = resolveCycleRestart(strategy, cmd);
        Strategy updated = strategy.withCycleRestart(cycleRestart);
        // 시드 수정이 먼저 — 잠금 순서를 다른 경로(재개·인출·배치)와 같은 사이클 행 → 전략 행으로 맞춘다(반대면 재개와 교착)
        if (cmd.newSeed() != null) {
            updateSeed(owned, cmd.newSeed(), minSeed);
            eventPublisher.publishEvent(new StrategyCapitalChangedEvent(requesterId));
        }
        // 재시작 정책 컬럼만 조건부 갱신 — save()는 status까지 덮어써 동시 보관(ARCHIVED)을 되돌릴 수 있다
        if (!strategyStore.updateCycleRestartUnlessArchived(strategyId, cycleRestart)) {
            throw new IllegalStateException("종료된 전략은 변경할 수 없습니다."); // 사전 검사 이후 동시 종료된 경합
        }

        log.info("[strategyId={}] 전략 수정: cycleAutoStart={}, cycleReinvestPercent={}", strategyId, cycleRestart.autoStart(), cycleRestart.reinvestPercent());
        return detailAssembler.toDetail(updated, owned.account().broker().getCurrency());
    }

    // 수정 검증 전용 — update와 같은 검사를 같은 순서로 태우고 쓰기(조건부 갱신·행 잠금·이력·이벤트)는 하지 않는다
    @Transactional(readOnly = true)
    public void validate(UUID strategyId, UUID requesterId, UpdateStrategyCommand cmd, BigDecimal minSeed) {
        OwnedStrategy owned = OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId);
        requireUpdatable(owned.strategy(), cmd);
        resolveCycleRestart(owned.strategy(), cmd);
        if (cmd.newSeed() != null) {
            FieldRejectedException.attribute("initialDeposit", () -> requireValidSeed(cmd.newSeed(), owned.currency()));
            StrategyCycle cycle = strategyCycleStore.requireLatestByStrategyId(strategyId);
            if (cycle.isEnded()) {
                throw new IllegalStateException(ENDED_CYCLE);
            }
            splitGuard.validateLedgerEditable(owned.strategy());
            requireSeedEditable(owned, cycle, cmd.newSeed(), minSeed);
        }
    }

    // 요청 단위 검사 — 보관 전략, 시드 수정 미지원 종류, 사이클 재시작 정책 미지원 종류 순
    private static void requireUpdatable(Strategy strategy, UpdateStrategyCommand cmd) {
        strategy.requireNotArchived();
        // 시드 수정 미지원 종류(VR·DCA) — 지원 종류는 StrategyAction.supports가 SSOT, 문구는 종류별 대체 경로 안내
        if (cmd.newSeed() != null && !StrategyAction.EDIT_SEED.supports(strategy.type())) {
            throw new FieldRejectedException("initialDeposit", strategy.isVr()
                    ? "VR 전략의 시작 예수금은 일반 수정으로 변경할 수 없습니다. VR 재설정을 이용해야 합니다."
                    : "DCA 전략의 예수금은 일반 수정으로 변경할 수 없습니다. 투자금 추가·인출을 이용해야 합니다.");
        }
        // 재시작 정책 미지원 전략(VR·DCA)은 STOP으로 고정된다 — 자동 시작 끄기(false)만 허용, 비율 지정은 거부
        CycleRestartInput input = cmd.cycleRestart();
        if (!strategy.supportsCycleSeed() && input != null
                && (Boolean.TRUE.equals(input.autoStart()) || input.reinvestPercent() != null)) {
            String field = Boolean.TRUE.equals(input.autoStart()) ? "cycleAutoStart" : "cycleReinvestPercent";
            throw new FieldRejectedException(field, strategy.type().getDescription() + " 전략의 사이클 재시작 정책은 변경할 수 없습니다.");
        }
    }

    // 요청 값을 현재 정책 위에 덮어쓴다 — 비율 범위(0~100) 위반은 cycleReinvestPercent 필드 오류
    private static CycleRestartPolicy resolveCycleRestart(Strategy strategy, UpdateStrategyCommand cmd) {
        if (cmd.cycleRestart() == null || cmd.cycleRestart().isEmpty()) return strategy.cycleRestart();
        return FieldRejectedException.attribute("cycleReinvestPercent", () -> cmd.cycleRestart().applyTo(strategy.cycleRestart()));
    }

    // 시드 입력 검증 — 0 초과, 계좌 통화 자릿수 이하 (HTTP 전 선검증에도 쓴다)
    static void requireValidSeed(BigDecimal newSeed, Currency currency) {
        if (newSeed.signum() <= 0) {
            throw new IllegalArgumentException("예수금은 0보다 커야 합니다.");
        }
        DepositAmounts.requireScale(newSeed, currency);
    }

    // 시드 수정: holdings=0 시작점에서만 허용 — 개장 평가(openAmount)는 그대로 두고 startAmount·최신 포지션 예수금을 in-place 보정하며 차액을 RESET 이력으로 남긴다
    private void updateSeed(OwnedStrategy owned, BigDecimal newSeed, BigDecimal minSeed) {
        UUID strategyId = owned.strategy().id();
        FieldRejectedException.attribute("initialDeposit", () -> requireValidSeed(newSeed, owned.currency()));
        StrategyCycle first = strategyCycleStore.requireLatestByStrategyId(strategyId);
        if (first.isEnded()) {
            throw new IllegalStateException(ENDED_CYCLE); // 투자금 추가·인출의 종료 사이클 거절과 같은 예외
        }
        // 사이클 행 잠금 — 마감 리포트의 markEnded·수동 체결 보정과 직렬화, 잠금 후 재조회
        strategyCycleStore.lockForUpdate(first.id());
        StrategyCycle cycle = strategyCycleStore.requireLatestByStrategyId(strategyId);
        if (cycle.isEnded() || !cycle.id().equals(first.id())) {
            throw new IllegalStateException("진행 중인 사이클이 바뀌어 예수금을 수정할 수 없습니다.");
        }
        splitGuard.requireLedgerEditable(owned.strategy());
        CyclePosition latest = requireSeedEditable(owned, cycle, newSeed, minSeed);

        // openAmount(개장 평가)는 개장 시 1회만 기록 — 이후 변경은 RESET 이력으로 남겨 원금 = openAmount + Σ principalDelta를 유지
        strategyCycleStore.updateStartAmount(cycle.id(), newSeed);
        cyclePositionStore.updateBalance(latest.id(), latest.toBalance().withDeposit(newSeed));
        // 보유 0이라 예수금 차액 = 원금 차액
        BigDecimal delta = newSeed.subtract(latest.deposit());
        if (delta.signum() != 0) {
            strategyCycleStore.saveCapitalEvent(new CycleCapitalEvent(null, cycle.id(), latest.id(), CycleCapitalEvent.Kind.RESET,
                    delta, BigDecimal.ZERO, delta, Instant.now(clock)));
        }
        log.info("[strategyId={}] 시드 수정: newSeed={}, delta={}", strategyId, newSeed, delta);
    }

    // 사이클 확정 뒤 시드 수정 검사 — 마감 리포트 창, 보유 수량, INFINITE 최소 시드, 체결 전 매수 약정 순. 최신 포지션을 돌려준다
    private CyclePosition requireSeedEditable(OwnedStrategy owned, StrategyCycle cycle, BigDecimal newSeed, BigDecimal minSeed) {
        // 마감 리포트 창(마감 10분 뒤 = 리포트 10분 전 ~ 마커)의 in-place 예수금 변경은 리포트 저장을 실패시킨다(CyclePositionPersistor)
        if (CloseReportScope.inReportWindow(owned.strategy(), clock, batchRunStore, orderStore, marketCalendarPort)) {
            throw new IllegalStateException("마감 리포트가 끝나기 전에는 예수금을 수정할 수 없습니다.");
        }
        CyclePosition latest = cyclePositionStore.findLatestOne(cycle.id())
                .orElseThrow(() -> new NoSuchElementException("포지션 이력 없음: " + owned.strategy().id()));

        if (latest.holdings().signum() != 0) {
            throw new IllegalArgumentException("보유 수량이 있는 사이클은 예수금을 수정할 수 없습니다.");
        }
        // INFINITE는 등록과 같은 최소 시드 미만 거부(기존 거절 사유 뒤)
        FieldRejectedException.attribute("initialDeposit", () -> InfiniteMinSeedGuard.requireAtLeast(minSeed, newSeed));
        requireCoversCommittedBuys(owned, cycle, latest, newSeed);
        return latest;
    }

    // 예수금을 줄일 때 체결 전 매수 주문(취소 전 체결분 포함)보다 적으면 거절 — 체결되면 원장이 음수가 된다. 유지·증액은 검사하지 않는다
    private void requireCoversCommittedBuys(OwnedStrategy owned, StrategyCycle cycle, CyclePosition latest, BigDecimal newSeed) {
        if (newSeed.compareTo(latest.deposit()) >= 0) return;
        BigDecimal committed = latest.deposit().subtract(ledgerBudget.remaining(cycle, latest,
                SessionTradeDates.tradeDateCandidates(ZonedDateTime.now(clock))));
        if (newSeed.compareTo(committed) >= 0) return;
        // 표시액을 그대로 요청해도 통과하도록 올림
        String minimum = owned.currency().display(committed.setScale(owned.currency().amountScale(), RoundingMode.CEILING));
        throw new FieldRejectedException("initialDeposit",
                "예수금을 체결 전 매수 주문 금액 %s보다 적게 수정할 수 없습니다. 매수 주문을 취소하거나 마감 후에 수정해야 합니다.".formatted(minimum));
    }
}
