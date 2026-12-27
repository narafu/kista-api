package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StockSplitStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.trading.application.event.NewCycleStartedEvent;
import com.kista.tradingcore.trading.domain.model.*;
import com.kista.tradingcore.matching.domain.model.*;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.application.event.TradingProblemEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

// VR 전략: N주 경과 시 V′ 계산 후 사이클 롤오버
// package-private — application/service 패키지 전용
@Service
@RequiredArgsConstructor
@Slf4j
class VrCycleRolloverService {

    private final StrategyCycleStore strategyCycleStore;       // VR 사이클 상세 조회·저장, 첫 사이클 조회(램프 시계 기준)
    private final StrategyStore strategyStore;                 // 전략 버전별 VR 설정 조회
    private final CycleSnapshotCreator cycleSnapshotCreator;   // 새 사이클 + 초기 포지션 원자 저장
    private final ApplicationEventPublisher eventPublisher;    // 새 사이클 시작 이벤트 발행 + 관리자·사용자 오류 알림 이벤트
    private final MarketCalendarPort marketCalendarPort;       // 롤오버일(due일 이전 마지막 거래일) 탐색
    private final MarketDataClient marketData;                 // due일 기준 확정 종가(공용 시세)
    private final CyclePositionStore cyclePositionStore;       // 잠금 뒤 최신 잔고 재조회(리포트 직후 투자금 조정 반영)
    private final SplitGuard splitGuard;                       // 주식분할 반영 전 원장으로 롤오버하지 않게
    private final StockSplitStore splitStore;                  // 평가일 뒤에 반영된 주식분할의 비율
    private final TransactionOperations transactionOperations; // 사이클 잠금·재조회·롤오버를 한 트랜잭션으로

    // 마감 리포트(saveCyclePosition) 직후 호출 — due 도래 시 V′ 계산 후 사이클 교체. 잔고는 잠금 뒤 최신 포지션에서 다시 읽는다
    void rollIfDue(BatchContext ctx, BigDecimal closingPrice, LocalDate today) {
        StrategyCycle cycle = ctx.currentCycle();
        Strategy strategy = ctx.strategy();

        // VR 사이클 상세 + 전략 버전 VR 설정 조회 — 미존재 시 배치 격리
        // cycleDetail: 이 사이클이 열린 버전 — due일(주기)은 사이클이 시작할 때 정해진 값으로 본다
        // detail: 활성(최신) 버전 — 운영 중 재설정(밴드·주기·적립금·램프)은 새 버전만 발급하고 이 롤오버부터 반영한다(없으면 사이클 버전)
        StrategyCycleVrDetail cycleVr;
        StrategyVrDetail cycleDetail;
        StrategyVrDetail detail;
        try {
            cycleVr = strategyCycleStore.findVrDetail(cycle.id()).orElse(null);
            cycleDetail = strategyStore.findVrDetail(cycle.strategyVersionId()).orElse(null);
            detail = strategyStore.findActiveVrDetail(strategy.id()).orElse(cycleDetail);
        } catch (Exception e) {
            log.error("[strategyId={}] VR 롤오버 — 상세 조회 실패", strategy.id(), e);
            eventPublisher.publishEvent(new TradingErrorEvent(e.getMessage()));
            return;
        }
        if (cycleVr == null || cycleDetail == null || detail == null) {
            log.warn("[strategyId={}] VR 롤오버 — cycleVr 또는 detail 미존재, skip", strategy.id());
            eventPublisher.publishEvent(new TradingErrorEvent(
                    "VR 사이클 상세 누락 strategyId=" + strategy.id() + " cycleId=" + cycle.id()));
            return;
        }

        // due일 = startDate + intervalWeeks (사이클이 열린 버전 주기)
        VrRolloverSchedule schedule = VrRolloverSchedule.next(cycleDetail, detail, cycle.startDate(), today, marketCalendarPort);
        // 시작일 없는 사이클은 due를 정할 수 없다 — NPE로 배치를 깨지 않고 격리
        if (schedule == null) {
            log.warn("[strategyId={}] VR 롤오버 — 사이클 시작일 없음, skip", strategy.id());
            eventPublisher.publishEvent(new TradingErrorEvent(
                    "VR 사이클 시작일 누락 strategyId=" + strategy.id() + " cycleId=" + cycle.id()));
            return;
        }
        // 롤오버일 = due일 이전(당일 포함) 마지막 거래일 — 평가일과 실행일을 같게 해 그 사이 체결이 옛 사이클 평가에 섞이지 않게 한다.
        // due일이 비거래일(일·월 시작, 미국 휴장)이면 다음 거래일까지 기다리지 않고 직전 거래일 마감 리포트에서 미리 롤오버한다.
        // 장기 정지로 롤오버일이 여러 번 지났으면 가장 최근 것 하나로 한 번에 넘기고 적립·인출도 1회만 반영한다(VrRolloverSchedule)
        LocalDate dueDate = schedule.dueDate();
        LocalDate rolloverDate = schedule.rolloverDate();
        if (today.isBefore(rolloverDate)) {
            log.debug("[strategyId={}] VR 롤오버 미도래: dueDate={}, rolloverDate={}, today={}", strategy.id(), dueDate, rolloverDate, today);
            return;
        }

        // closingPrice 없으면 다음 매매일 재시도 — 알림 후 사이클 유지 (당일 시세 파이프라인 자체가 불통이라는 신호)
        if (closingPrice == null) {
            log.warn("[strategyId={}] VR 롤오버 — 종가 없음, 다음 매매일 재시도", strategy.id());
            eventPublisher.publishEvent(new TradingErrorEvent(
                    "VR 롤오버 종가 없음 strategyId=" + strategy.id()));
            return;
        }

        // 평가 기준일 = 롤오버일 — 종가 누락 재시도로 배치가 며칠 밀려 실행돼도
        // "N주 마감 시점" 자체의 확정 종가로 평가해야 스케쥴이 실행일에 흔들리지 않는다
        LocalDate evaluationDate = rolloverDate;
        LocalDate evaluationSession = marketCalendarPort.usSessionDateOf(evaluationDate);
        BigDecimal evaluationClosingPrice; // 평가 세션의 원주가
        try {
            // 주식분할 반영 전이면 보유 수량이 분할 전 기준이다 — 환산 뒤의 마감 리포트가 같은 평가일로 따라잡는다
            if (isSplitPending(strategy)) return;
            // 확정 종가가 없으면 requireConfirmedClose가 예외 — 아래 catch가 알림 후 다음 매매일 재시도
            evaluationClosingPrice = marketData.requireConfirmedClose(strategy.ticker(), evaluationSession);
        } catch (Exception e) {
            log.error("[strategyId={}] VR 롤오버 — due일({}) 분할 대기·확정 종가 조회 실패, 다음 매매일 재시도",
                    strategy.id(), evaluationDate, e);
            eventPublisher.publishEvent(new TradingErrorEvent(
                    "VR 롤오버 준비 실패(분할 대기·due일 확정 종가 조회) strategyId=" + strategy.id() + " evaluationDate=" + evaluationDate + ": " + e.getMessage()));
            return;
        }

        // 램프 주수 = 현재 사이클의 일정상 주수 + 이 사이클이 열린 버전 주기(due일과 같은 주기, 밀린 주기 포함) — 롤오버일(앞당긴 실제 날짜)이 아닌 일정으로 센다.
        // 휴장 앞당김이 여러 번 쌓여도(예: MLK 3일 + 성금요일 1일) 한 주 덜 세지지 않고, 새 사이클에 이 값을 보관해 다음 롤오버가 이어 간다.
        // 다음 롤오버 미리보기(VrStrategyDetailService)와 같은 값이다.
        // 램프 주수가 없는 사이클(컬럼 도입 전 이미지가 만든 행)만 최초 사이클 시작일부터 due일까지 일수 반올림으로 대신한다
        long weeks = cycleVr.rampWeeks() != null
                ? cycleVr.rampWeeks() + schedule.weeks()
                : StrategyVrDetail.rampWeeksAtDue(strategyCycleStore.findFirstByStrategyId(strategy.id())
                        .orElseThrow(() -> new NoSuchElementException("VR 최초 사이클이 없습니다: " + strategy.id()))
                        .startDate(), dueDate);

        // 사이클 행을 잠근 뒤 잔고·V를 다시 읽어 롤오버한다 — 마감 리포트 마커 커밋 뒤 롤오버 전에 커밋된 투자금 추가·인출(CapitalLedgerService도 같은 행을 잠근다)을 반영하고,
        // 롤오버 중 들어온 조정은 잠금을 기다렸다가 새로 열린 사이클에서 처리된다.
        // 잠금 뒤 이 사이클이 아직 열린 최신 사이클인지 다시 본다 — 잠금을 기다리는 동안 다른 실행이 이미 롤오버했거나
        // 사이클이 닫혔으면 건너뛴다(이중 롤오버는 uq_strategy_cycle_open도 막지만 그땐 예외로 트랜잭션이 깨진다)
        Rollover rollover = transactionOperations.execute(status -> {
            strategyCycleStore.lockForUpdate(cycle.id());
            if (isSplitPending(strategy)) return Rollover.HELD; // 종가를 읽는 사이 등록된 분할
            StrategyCycle current = strategyCycleStore.requireLatestByStrategyId(strategy.id());
            if (current.isEnded() || !current.id().equals(cycle.id())) {
                log.warn("[strategyId={}] VR 롤오버 건너뜀 — 잠금 뒤 사이클이 이미 바뀜: 잠근 사이클 {} → 최신 {} (종료 {})",
                        strategy.id(), cycle.id(), current.id(), current.isEnded());
                return Rollover.HELD;
            }
            // 바깥에서 읽은 뒤 재설정이 커밋됐으면 활성 버전이 다르다 — 재설정도 같은 행을 잠그므로 여기서 본 버전은 롤오버가 끝날 때까지 바뀌지 않는다
            UUID activeVersionId = strategyStore.findActiveVrDetail(strategy.id()).orElse(cycleDetail).strategyVersionId();
            if (!activeVersionId.equals(detail.strategyVersionId())) {
                return Rollover.RECONFIGURED;
            }
            AccountBalance balance = cyclePositionStore.findLatestOne(cycle.id())
                    .orElseThrow(() -> new NoSuchElementException("최신 포지션 이력이 없습니다: cycleId=" + cycle.id()))
                    .toBalance();
            BigDecimal value = strategyCycleStore.findVrDetail(cycle.id())
                    .orElseThrow(() -> new NoSuchElementException("VR 사이클 상세가 없습니다: cycleId=" + cycle.id()))
                    .value();
            return rolloverLocked(ctx, detail, balance, value,
                    toLedgerBasis(strategy.id(), evaluationClosingPrice, evaluationSession), evaluationDate, weeks);
        });
        // 새 버전의 주기로 롤오버일이 달라지면 그날 종가가 필요하다 — 시세 조회를 트랜잭션 안에서 하지 않으려고 잠금을 풀고 처음부터 다시 한다
        if (rollover != null && rollover.reconfigured()) {
            log.info("[strategyId={}] VR 롤오버 — 준비하는 사이 재설정됨, 새 버전으로 다시 계산", strategy.id());
            rollIfDue(ctx, closingPrice, today);
            return;
        }
        if (rollover == null || rollover.held()) {
            return;
        }
        BigDecimal adjustedPool = rollover.adjustedPool();

        // 사용자에게 새 사이클 시작 알림 이벤트 발행 (적립/인출 반영된 개장 예수금)
        eventPublisher.publishEvent(new NewCycleStartedEvent(ctx.userProfile().userId(), ctx.account().id(), ctx.account().nickname(),
                strategy.type(), strategy.ticker(), adjustedPool));
    }

    // 평가 세션의 원주가를 원장과 같은 기준으로 — 그 세션 뒤에 이 전략에 반영한 분할마다 비율로 나눈다(분할이 없으면 그대로)
    // 공용 시세의 조정 시점이나 비율 보정과 무관하게 원장에 실제로 반영한 것만 따른다
    private BigDecimal toLedgerBasis(UUID strategyId, BigDecimal rawClose, LocalDate session) {
        BigDecimal close = rawClose;
        for (StockSplit split : splitStore.findAppliedByStrategyId(strategyId).keySet()) {
            if (split.exDate().isAfter(session)) close = split.ratio().divide(close);
        }
        return close;
    }

    // 주식분할 반영을 기다리는 전략인지 — 차단 알림은 배치와 리포트가 이미 보내므로 로그만 남긴다
    private boolean isSplitPending(Strategy strategy) {
        boolean pending = splitGuard.pendingIds(strategy.ticker(), List.of(strategy.id())).contains(strategy.id());
        if (pending) log.info("[strategyId={}] VR 롤오버 보류 — 주식분할 반영 대기", strategy.id());
        return pending;
    }

    // 잠금 안에서 다시 읽은 잔고(balance)·V(value)로 V′ 계산 후 사이클 교체 — 보류 사유가 있으면 HELD
    // 보류·V′·적립 반영·램프 재계산 규칙은 VrRollover.decide(백테스트와 공용)가 정하고, 여기서는 로그·알림·저장만 한다
    private Rollover rolloverLocked(BatchContext ctx, StrategyVrDetail detail,
                                    AccountBalance balance, BigDecimal value, BigDecimal evaluationClosingPrice, LocalDate evaluationDate, long weeks) {
        StrategyCycle cycle = ctx.currentCycle();
        Strategy strategy = ctx.strategy();
        VrRollover decision = VrRollover.decide(value, balance.deposit(), balance.holdings(), evaluationClosingPrice, weeks, detail);
        if (decision instanceof VrRollover.Held held) {
            return switch (held.reason()) {
                case NEGATIVE_DEPOSIT -> {
                    BigDecimal adjustedPool = held.adjustedDeposit().setScale(Currency.USD.amountScale(), RoundingMode.HALF_UP);
                    log.warn("[strategyId={}] VR 롤오버 보류 — 인출 반영 후 예수금 음수 (pool={}, recurringAmount={})",
                            strategy.id(), balance.deposit(), detail.recurringAmount());
                    yield hold(ctx, held.reason(),
                            "VR 인출 반영 후 예수금 음수 — 롤오버 보류: strategyId=" + strategy.id() + " adjustedPool=" + adjustedPool,
                            "인출 금액이 예수금보다 커서 다음 주기로 넘어가지 못했습니다. 인출 금액을 조정해 주세요.");
                }
                case NON_POSITIVE_VALUE -> {
                    log.warn("[strategyId={}] VR 롤오버 보류 — V′≤0 (value={}, newValue={})", strategy.id(), value, held.newValue());
                    yield hold(ctx, held.reason(),
                            "VR V′≤0 — 롤오버 보류: strategyId=" + strategy.id() + " newValue=" + held.newValue(),
                            "다음 주기 목표 평가금(V)이 0 이하로 계산돼 다음 주기로 넘어가지 못했습니다. 설정을 조정해 주세요.");
                }
            };
        }
        VrRollover.Proceed proceed = (VrRollover.Proceed) decision;
        BigDecimal newValue = proceed.newValue();
        log.info("[strategyId={}] VR 롤오버 V′ 계산: value={} → newValue={}", strategy.id(), value, newValue);

        // 사이클 종료 — 종료금액=마감 후 예수금+보유분 종가 평가액, 종료일자=evaluationDate(due일 기준 실제 거래일 — 배치 실행일 아님)
        // ponytail: 평가일 종가 × 실행일 매매 후 잔고 — 평소엔 평가일 = 실행일이지만, 종가 누락 재시도로 롤오버가 밀리면 그 사이 체결이 옛 사이클 평가에 섞인다.
        // 정확히 하려면 평가일 이후 체결을 역산해 평가일 잔고를 재구성
        BigDecimal endAmount = balance.deposit().add(proceed.evaluation())
                .setScale(Currency.USD.amountScale(), RoundingMode.HALF_UP);
        // 적립/인출 반영 pool — 새 사이클의 실 현금으로 승계(원장 금액 스케일로 맞춘다)
        BigDecimal adjustedPool = proceed.adjustedDeposit().setScale(Currency.USD.amountScale(), RoundingMode.HALF_UP);

        // 옛 사이클 종료 + 새 사이클 + holdings 승계 스냅샷 단일 트랜잭션 — pool은 적립/인출 반영된 실 현금(adjustedPool)으로 개장
        // 시작일은 evaluationDate(롤오버일, 캘린더가 있으면 실제 거래일)로 고정 — dueDate(휴장일일 수 있음) 그대로 쓰면 시작일이 비거래일이 되고,
        // 배치 실행일(today)을 쓰면 실행이 며칠 밀릴 때마다 다음 due일도 함께 밀려 N주 스케줄이 누적 drift된다
        AccountBalance newCycleBalance = balance.withDeposit(adjustedPool);
        cycleSnapshotCreator.rolloverVrCycle(cycle.id(), endAmount, evaluationDate, new CycleSnapshotCreator.VrCycleStart(
                strategy.id(),
                detail.strategyVersionId(), // 새 사이클은 활성 버전으로 연다 — 다음 주문 밴드·다음 due 주기가 재설정값을 따른다
                newCycleBalance,
                evaluationClosingPrice,
                newValue,
                proceed.gradient(),        // 램프 재계산 G (스냅샷 이월 폐기)
                proceed.poolLimitRate(),   // 램프 재계산 poolLimitRate (달러 파생은 조회 시점에 개장 pool×rate로 수행)
                weeks,                     // 새 사이클 램프 주수 — 다음 롤오버가 여기에 주기를 더한다
                evaluationDate
        ));
        log.info("[strategyId={}] VR 사이클 종료·롤오버 완료: cycleId={}, newValue={}, newPoolLimitRate={}", strategy.id(), cycle.id(), newValue, proceed.poolLimitRate());
        return new Rollover(adjustedPool, false);
    }

    // 롤오버 보류 — 매 거래일 다시 판정하므로 보류가 시작되거나 사유가 바뀔 때만 관리자·사용자에게 알린다(백테스트 warnHold와 같은 규칙)
    private Rollover hold(BatchContext ctx, VrRolloverHoldReason reason, String adminMessage, String userReason) {
        if (strategyCycleStore.markRolloverHold(ctx.currentCycle().id(), reason)) {
            eventPublisher.publishEvent(new TradingErrorEvent(adminMessage));
            eventPublisher.publishEvent(new TradingProblemEvent(ctx.userProfile().userId(), "사이클 전환 보류",
                    "[%s %s %s] %s".formatted(ctx.account().nickname(), ctx.strategy().ticker(), ctx.strategy().type().getDescription(), userReason)));
        }
        return Rollover.HELD;
    }

    // 롤오버 결과 — adjustedPool: 새 사이클 개장 예수금(알림용), null이면 보류. reconfigured: 준비하는 사이 재설정돼 다시 계산해야 하는지
    private record Rollover(@Nullable BigDecimal adjustedPool, boolean reconfigured) {
        static final Rollover HELD = new Rollover(null, false);
        static final Rollover RECONFIGURED = new Rollover(null, true);

        boolean held() {
            return adjustedPool == null;
        }
    }
}
