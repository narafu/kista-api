package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.shared.kernel.StrategyDefaults;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.trading.domain.model.*;
import com.kista.tradingcore.matching.domain.model.*;
import com.kista.shared.kernel.StrategyCapability;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

// 사이클 포지션 스냅샷 저장 + 리버스모드 판정 + 사이클 종료·rotation 처리 (TradingReporter에서 분리)
@Component
@RequiredArgsConstructor
@Slf4j
class CyclePositionPersistor {

    private final CyclePositionStore cyclePositionStore;         // 포지션 스냅샷·INFINITE 리버스모드 상세 저장소
    private final StrategyStore strategyStore;                   // 전략 버전별 divisionCount 조회
    private final StrategyCycleStore strategyCycleStore;         // 사이클 종료 기록
    private final CycleRotationService cycleRotationService;     // 사이클 종료 후 재시작 정책 실행
    private final VrCycleRolloverService vrCycleRolloverService; // VR N주 롤오버
    private final TradingBatchRunStore batchRunStore;            // 전략별 당일 리포트 완료 마커 (재개 시 중복 리포트 방지)
    private final TransactionOperations transactionOperations;   // 포지션·상세·리포트 마커 원자 커밋
    private final SplitGuard splitGuard;                         // 분할 전 거래일을 환산한 원장에 쓰지 않게 막는다

    // execute() 종료 시 포지션 1건 적재, holdings==0이면 사이클 rotation 정책 처리
    // readPosition: balance를 계산할 때 읽은 최신 원장 행(없었으면 null) — 저장 직전에 그대로인지 본다
    void saveCyclePosition(LocalDate today, AccountBalance balance, BatchContext ctx,
                           BigDecimal price, PrivacyTradeBase privacyBase, @Nullable CyclePosition readPosition) {
        Strategy strategy = ctx.strategy();
        StrategyCycle currentCycle = ctx.currentCycle();
        // INFINITE 전략: cycle_position 최신 행을 기반으로 상태 머신으로 새 모드 결정
        StrategyCapability capability = strategy.type().capability();
        boolean reverseMode = capability.tracksReverseMode()
                && computeNewReverseMode(currentCycle, strategy, balance, price);

        // 저장 전 이전 포지션 확인 — 0회차 매수 실패(holdings=0)와 진짜 청산(이전 holdings>0→현재 0) 구분
        List<CyclePosition> prevPositions = cyclePositionStore.findLatestByCycleId(currentCycle.id(), 1);
        boolean prevHadHoldings = !prevPositions.isEmpty() && prevPositions.getFirst().toBalance().hasHoldings();

        CyclePosition position = CyclePosition.tradeSnapshot(currentCycle.id(), balance, price);
        // holdings==0이면서 이전에 보유 이력이 있을 때만 사이클 종료 처리
        // (0회차 매수 실패 케이스: startSnapshot→tradeSnapshot 모두 holdings=0이므로 여기서 걸림)
        // endsCycleOnLiquidation()=false인 전략(VR·DCA)은 holdings=0에 사이클 종료 미발동
        boolean cycleEnds = !balance.hasHoldings() && prevHadHoldings
                && capability.endsCycleOnLiquidation();
        // 포지션·상세·리포트 마커를 한 트랜잭션으로 — 사이에서 중단되면 재개가 체결을 이중 반영한다
        // 리포트 완료 마커는 rotation이 새 사이클을 만들어도 재개 판정이 유지되도록 전략 키 (저장 직후·rotation 전)
        transactionOperations.executeWithoutResult(status -> {
            // 주식분할 반영(StockSplitService)·투자금 조정과 같은 사이클 행을 잠가 한 줄로 선 뒤, 읽어 둔 잔고로 써도 되는지 본다
            strategyCycleStore.lockForUpdate(currentCycle.id());
            if (batchRunStore.isReported(today, strategy.id())) {
                throw new LedgerClosedException("이미 리포트를 끝낸 거래일이라 원장을 쓰지 않았습니다.");
            }
            // 분할 전 체결을 환산한 원장에 더하지 않는다 — 환산할 때 이 리포트를 몰랐으면(정지한 전략) 마커가 없다
            if (!splitGuard.convertedAfter(List.of(strategy.id()), today).isEmpty()) {
                throw new LedgerClosedException("분할 전 거래일인데 원장이 이미 분할 뒤 기준이라 쓰지 않았습니다.");
            }
            // 잔고를 읽은 뒤 새 행이 생겼거나 같은 행이 바뀌었으면 그 변경을 덮는다 — 던지면 10분 뒤 재시도(그 뒤 매시 보정)가 새 원장으로 다시 계산한다
            if (!Objects.equals(readPosition, cyclePositionStore.findLatestOne(currentCycle.id()).orElse(null))) {
                throw new IllegalStateException("리포트하는 사이 원장이 바뀌어 쓰지 않았습니다. 다시 리포트해야 합니다.");
            }
            CyclePosition savedPosition = cyclePositionStore.save(position);
            if (capability.tracksReverseMode()) {
                cyclePositionStore.saveInfiniteDetail(new CyclePositionInfiniteDetail(savedPosition.id(), reverseMode));
            }
            // 사이클 종료 기록(DB 쓰기만) — 마커와 같은 트랜잭션: 마커만 커밋되고 종료가 빠지면 재개가 건너뛰어 사이클이 영영 안 닫힌다
            // 종료금액=청산 후 통합주문가능금액, 종료일자=KST 매매일
            if (cycleEnds) {
                strategyCycleStore.markEnded(currentCycle.id(), balance.deposit(), today);
            }
            batchRunStore.markReported(today, strategy.id());
        });
        log.info("[strategyId={}] 사이클 포지션 저장 완료 (isReverseMode={})", strategy.id(), reverseMode);

        boolean paused = !strategy.isActive();

        if (cycleEnds) {
            // 정지 전략은 사이클 종료만 기록한다 — 재개 시 StrategyService.reopenCycleIfEnded가 endAmount로 새 사이클을 연다.
            // 정지 중 자동 새 사이클·알림은 하지 않으며, 건너뛰면 재개 후 직전 스냅샷 holdings=0이라 prevHadHoldings=false가 돼 사이클이 영영 안 닫힌다
            if (paused) {
                log.info("[strategyId={}] 정지 전략 청산 — 사이클 종료만 기록 (rotation·알림 건너뜀)", strategy.id());
                return;
            }
            log.info("[strategyId={}] 사이클 종료 — 재시작 정책 실행: {}", strategy.id(), strategy.cycleRestart().label());
            cycleRotationService.rotate(strategy, currentCycle, ctx.account(), ctx.userProfile(), price, privacyBase);
        }

        // 포지션 저장 직후 N주 롤오버 판정 (매일 1회 — due 미도래면 내부에서 no-op). 정지 전략은 건너뛴다 — rollIfDue가 재개 후 따라잡는다
        if (!paused && capability.requiresRolloverCheck()) {
            vrCycleRolloverService.rollIfDue(ctx, price, today);
        }
    }

    // 체결 후 포지션 기반 리버스모드 상태 머신
    // 직전 행 is_reverse_mode → 진입/유지/종료 판정
    private boolean computeNewReverseMode(StrategyCycle currentCycle, Strategy strategy,
                                          AccountBalance balance, BigDecimal closingPrice) {
        List<CyclePositionInfiniteDetail> recent = cyclePositionStore.findLatestInfiniteDetails(currentCycle.id(), 1);
        boolean prevReverseMode = !recent.isEmpty() && recent.getFirst().isReverseMode();
        int divisionCount = strategyStore.findInfiniteDetail(currentCycle.strategyVersionId())
                .map(StrategyInfiniteDetail::divisionCount)
                .orElse(StrategyDefaults.DEFAULT_DIVISION_COUNT);

        // closingPrice를 prevClosePrice로 사용 (holdings>0이면 averagePrice로 자동 대체됨)
        InfinitePosition ip = new InfinitePosition(balance, strategy.ticker(), closingPrice, divisionCount);
        boolean nextReverseMode = ip.nextReverseMode(prevReverseMode);

        if (!prevReverseMode && nextReverseMode) {
            log.info("[strategyId={}] 소진 발동 → 리버스모드 진입 (unitAmount={}, deposit={})",
                    strategy.id(), ip.unitAmount(), balance.deposit());
        } else if (prevReverseMode && !nextReverseMode) {
            log.info("[strategyId={}] 리버스모드 종료 → 일반모드 복귀 (closingPrice={}, avgPrice={})",
                    strategy.id(), closingPrice, balance.avgPrice());
        }
        return nextReverseMode;
    }
}
