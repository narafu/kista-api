package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.application.event.TradingProblemEvent;
import com.kista.tradingcore.trading.adapter.out.persistence.StockSplitStore;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.application.event.NewCycleStartedEvent;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.domain.model.Strategy; import com.kista.tradingcore.trading.domain.model.*;
import com.kista.tradingcore.matching.domain.model.*;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.support.TradingFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionOperations;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import java.util.Map;
import com.kista.tradingcore.trading.domain.model.SplitApplication;
import com.kista.tradingcore.trading.domain.model.SplitApplicationStatus;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import com.kista.tradingcore.trading.domain.model.StockSplit;
import com.kista.tradingcore.trading.domain.model.StockSplitSource;
import com.kista.tradingcore.trading.domain.model.StockSplitStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.List;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.kista.shared.kernel.StrategyType;

// VR N주 사이클 롤오버 단위 테스트
// due 판정·V′ 계산·롤오버(종료+새 사이클)·각종 skip 조건 검증
@ExtendWith(MockitoExtension.class)
@DisplayName("VrCycleRolloverService 단위 테스트")
class VrCycleRolloverServiceTest {

    @Mock StrategyCycleStore strategyCycleStore;
    @Mock StrategyStore strategyStore;
    @Mock CycleSnapshotCreator cycleSnapshotCreator;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock MarketCalendarPort marketCalendarPort;
    @Mock MarketDataClient marketData;
    @Mock CyclePositionStore cyclePositionStore;
    @Mock SplitGuard splitGuard; // 주식분할 반영 대기 — 기본은 없음
    @Mock StockSplitStore splitStore; // 반영이 끝난 주식분할 — 기본은 없음

    VrCycleRolloverService service;

    // 고정 UUID 상수
    static final UUID STRATEGY_ID = UUID.randomUUID();
    static final UUID CYCLE_ID = UUID.randomUUID();
    static final UUID STRATEGY_VERSION_ID = UUID.randomUUID();
    static final UUID ACCOUNT_ID = UUID.randomUUID();
    static final UUID USER_ID = UUID.randomUUID();

    static final BigDecimal CLOSING_PRICE = new BigDecimal("50.00");
    static final BigDecimal USD_DEPOSIT = new BigDecimal("1000.00");
    // 10주 보유, 평단가=45.00
    static final AccountBalance POST_BALANCE = new AccountBalance(10, new BigDecimal("45.00"), USD_DEPOSIT);

    static final TradingAccount ACCOUNT = TradingFixtures.tradingAccount(ACCOUNT_ID, USER_ID);
    static final BrokerAccountRef ACCOUNT_REF = ACCOUNT.brokerRef();

    static final TradingUserProfile USER = TradingFixtures.tradingUserProfile(USER_ID);

    // 테스트 기준일: 2026-06-01 (기준, 실제 today는 각 테스트에서 지정)
    static final LocalDate CYCLE_START = LocalDate.of(2026, 6, 1);

    // 현재 사이클: startDate = CYCLE_START
    static final StrategyCycle CYCLE = aStrategyCycle()
            .id(CYCLE_ID)
            .strategyId(STRATEGY_ID)
            .strategyVersionId(STRATEGY_VERSION_ID)
            .startAmount(USD_DEPOSIT)
            .startDate(CYCLE_START)
            .createdAt(Instant.now())
            .build();

    static final Strategy VR_STRATEGY = aStrategy()
            .id(STRATEGY_ID)
            .accountId(ACCOUNT_ID)
            .type(StrategyType.VR)
            .ticker(StrategyTicker.TQQQ)
            .cycleRestart(TradingFixtures.REINVEST_NONE)
            .build();

    // 4주 주기, bandWidth=15, recurringAmount=0 → gradient=10, poolLimitRate=0.50
    // 램프 미개입(gMax=initialGradient, poolLimitFloor=initialPoolLimitRate) — 기존 "고정값" 테스트 전제 유지
    static final StrategyVrDetail DETAIL = new StrategyVrDetail(STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), 0,
            10, 52, 26, 10, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));

    // 사이클 VR 상세: value=55.00, gradient=10, poolLimit=500
    static final StrategyCycleVrDetail CYCLE_VR = new StrategyCycleVrDetail(
            CYCLE_ID, new BigDecimal("55.00"), 10, new BigDecimal("500.00"), 0L);

    BatchContext ctx;

    @BeforeEach
    void setUp() {
        service = new VrCycleRolloverService(
                strategyCycleStore, strategyStore,
                cycleSnapshotCreator, eventPublisher,
                marketCalendarPort, marketData,
                cyclePositionStore, splitGuard, splitStore, TransactionOperations.withoutTransaction());
        ctx = new BatchContext(VR_STRATEGY, CYCLE, ACCOUNT, USER);
        // 램프 재계산 기준 — 최초 사이클 시작일 조회 기본 stub (CYCLE 자신이 최초 사이클인 케이스)
        // due 미도래·cycleVr 미존재 등 조기 return 테스트는 호출 자체가 없어 unnecessary stub 문제 없음(lenient)
        lenient().when(strategyCycleStore.findFirstByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(CYCLE));
        // due일 확정 종가 조회 — 기본은 항상 거래일(휴장 역탐색 불필요) + CLOSING_PRICE 반환
        lenient().when(marketCalendarPort.isMarketOpen(any())).thenReturn(true);
        lenient().when(marketCalendarPort.usSessionDateOf(any())).thenAnswer(inv -> ((LocalDate) inv.getArgument(0)).minusDays(1)); // KST 거래일 → 미국 세션일
        lenient().when(marketData.requireConfirmedClose(any(), any())).thenReturn(CLOSING_PRICE);
        // 롤오버는 잠금 뒤 최신 포지션을 다시 읽는다 — 기본은 마감 리포트가 저장한 POST_BALANCE 그대로
        lenient().when(cyclePositionStore.findLatestOne(CYCLE_ID)).thenReturn(Optional.of(position(POST_BALANCE)));
        // 보류 사유 저장 — 실제 어댑터처럼 직전 사유를 기억하고 바뀌었을 때만 true
        AtomicReference<VrRolloverHoldReason> savedHold = new AtomicReference<>();
        lenient().when(strategyCycleStore.markRolloverHold(eq(CYCLE_ID), any()))
                .thenAnswer(inv -> savedHold.getAndSet(inv.getArgument(1)) != inv.getArgument(1));
        // 잠금 뒤 재확인 — 기본은 이 사이클이 여전히 열린 최신 사이클
        lenient().when(strategyCycleStore.requireLatestByStrategyId(STRATEGY_ID)).thenReturn(CYCLE);
    }

    @Test
    @DisplayName("due 미도래 — 조용히 return, 롤오버 미호출")
    void notDue_returnsQuietly() {
        // dueDate = 2026-06-01 + 4주 = 2026-06-29. today = 2026-06-28 → 미도래
        LocalDate today = CYCLE_START.plusWeeks(4).minusDays(1);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));

        service.rollIfDue(ctx, CLOSING_PRICE, today);

        verify(cycleSnapshotCreator, never()).rolloverVrCycle(any(), any(), any(), any());
    }

    @Test
    @DisplayName("due 당일 도래 — 기존 자산 그대로 종료하고 새 사이클로 이월")
    void due_onDueDate_rollsOver() {
        // dueDate = CYCLE_START + 4주 = 당일
        LocalDate today = CYCLE_START.plusWeeks(4);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));
        when(cycleSnapshotCreator.rolloverVrCycle(any(), any(), any(), any(CycleSnapshotCreator.VrCycleStart.class)))
                .thenReturn(aStrategyCycle()
                        .strategyId(STRATEGY_ID)
                        .strategyVersionId(STRATEGY_VERSION_ID)
                        .startAmount(USD_DEPOSIT)
                        .startDate(today)
                        .createdAt(Instant.now())
                        .build());

        service.rollIfDue(ctx, CLOSING_PRICE, today);

        // 기존 자산 = 예수금 1000 + 보유 10주 x 종가 50 = 1500
        verify(cycleSnapshotCreator).rolloverVrCycle(eq(CYCLE_ID), eq(new BigDecimal("1500.00")), eq(today), any());
        CycleSnapshotCreator.VrCycleStart start = created();
        assertThat(start.strategyId()).isEqualTo(STRATEGY_ID);
        assertThat(start.strategyVersionId()).isEqualTo(STRATEGY_VERSION_ID);
        assertThat(start.postBalance()).isEqualTo(POST_BALANCE);
        assertThat(start.closingPrice()).isEqualTo(CLOSING_PRICE);
        assertThat(start.gradient()).isEqualTo(10);
        assertThat(start.startDate()).isEqualTo(today);
    }

    @Test
    @DisplayName("준비하는 사이 재설정됨 — 새 버전 주기로 롤오버일과 종가를 다시 정해 한 번만 롤오버한다")
    void reconfiguredBeforeLock_recalculatesWithNewVersion() {
        // 4주 주기, 시작 6-01, today = 11주 뒤 → 옛 버전이면 8주차(7-27), 1주로 재설정하면 4주 + 1주씩 = 11주차
        UUID newVersionId = UUID.randomUUID();
        StrategyVrDetail reconfigured = new StrategyVrDetail(newVersionId, 1, new BigDecimal("20.00"), 0,
                12, 52, 26, 12, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        LocalDate today = CYCLE_START.plusWeeks(11);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));
        when(strategyStore.findActiveVrDetail(STRATEGY_ID)).thenReturn(Optional.of(DETAIL), Optional.of(reconfigured));

        service.rollIfDue(ctx, CLOSING_PRICE, today);

        verify(marketData).requireConfirmedClose(StrategyTicker.TQQQ, today.minusDays(1));
        verify(cycleSnapshotCreator, times(1)).rolloverVrCycle(eq(CYCLE_ID), any(), eq(today), any());
        CycleSnapshotCreator.VrCycleStart start = created();
        assertThat(start.strategyVersionId()).isEqualTo(newVersionId);
        assertThat(start.gradient()).isEqualTo(12);
        assertThat(start.rampWeeks()).isEqualTo(11);
    }

    @Test
    @DisplayName("due 지난 후 도래 — 롤오버(종료+새 사이클)는 due일 기준(배치 실행일 아님, 지연 이월)")
    void due_afterDueDate_rollsOver() {
        // 휴장일로 밀린 케이스: today = dueDate + 1일
        LocalDate dueDate = CYCLE_START.plusWeeks(4);
        LocalDate today = dueDate.plusDays(1);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));
        when(cycleSnapshotCreator.rolloverVrCycle(any(), any(), any(), any(CycleSnapshotCreator.VrCycleStart.class)))
                .thenReturn(aStrategyCycle()
                        .strategyId(STRATEGY_ID)
                        .strategyVersionId(STRATEGY_VERSION_ID)
                        .startAmount(USD_DEPOSIT)
                        .startDate(dueDate)
                        .createdAt(Instant.now())
                        .build());

        service.rollIfDue(ctx, CLOSING_PRICE, today);

        // 종료일/신규 시작일 모두 due일 그대로 — 배치가 밀려 실행된 today가 아님 (스케쥴 앵커 고정)
        verify(cycleSnapshotCreator).rolloverVrCycle(eq(CYCLE_ID), eq(new BigDecimal("1500.00")), eq(dueDate), any());
        assertThat(created().startDate()).isEqualTo(dueDate);
    }

    @Test
    @DisplayName("오래 정지했다 재개 — 밀린 주기는 가장 최근에 지난 롤오버일로 한 번에 넘기고 적립은 1회만, 램프는 일정대로 센다")
    void resumedAfterSeveralIntervals_rollsOnceToLatestDue() {
        // 4주 주기, 2주부터 2주마다 G+1. 시작 6-01 → due 6-29·7-27·8-24, today 9-01이면 8-24로 한 번에
        StrategyVrDetail detail = new StrategyVrDetail(STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), 100,
                10, 2, 2, 30, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        LocalDate latestDue = CYCLE_START.plusWeeks(12);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(detail));

        service.rollIfDue(ctx, CLOSING_PRICE, latestDue.plusDays(8));

        verify(cycleSnapshotCreator).rolloverVrCycle(eq(CYCLE_ID), any(), eq(latestDue), any());
        verify(marketData).requireConfirmedClose(StrategyTicker.TQQQ, latestDue.minusDays(1));
        CycleSnapshotCreator.VrCycleStart start = created();
        assertThat(start.startDate()).isEqualTo(latestDue);
        assertThat(start.postBalance().deposit()).isEqualByComparingTo("1100.00"); // 1000 + 적립 100 한 번
        assertThat(start.gradient()).isEqualTo(detail.gradientAt(12));
        assertThat(start.rampWeeks()).isEqualTo(12L);
    }

    // 4주 주기가 도래한 상태
    private void givenDue() {
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));
    }

    // 이 전략에 반영이 끝난 분할
    private static Map.Entry<StockSplit, SplitApplication> applied(LocalDate exDate, int from, int to) {
        StockSplit split = new StockSplit(UUID.randomUUID(), StrategyTicker.TQQQ, exDate,
                new SplitRatio(BigDecimal.valueOf(from), BigDecimal.valueOf(to)), StockSplitSource.ADMIN, null, StockSplitStatus.DETECTED);
        return Map.entry(split, new SplitApplication(UUID.randomUUID(), STRATEGY_ID, split.id(), CYCLE_ID, null, null,
                SplitApplicationStatus.APPLIED, null, null, null, Instant.now()));
    }

    // 평가일 원주가 100, 환산된 200주
    private void givenConvertedLedger() {
        givenDue();
        when(marketData.requireConfirmedClose(any(), any())).thenReturn(new BigDecimal("100.00"));
        when(cyclePositionStore.findLatestOne(CYCLE_ID)).thenReturn(Optional.of(position(new AccountBalance(200, new BigDecimal("45.00"), USD_DEPOSIT))));
    }

    // 평가일 뒤의 분할만 나눈다 — 분할일이 평가 세션 당일이면 그날 원주가는 이미 분할 뒤 값이다. 실행일이 평가일과 같아도 식은 같다
    @ParameterizedTest
    @CsvSource({"1,1,11000.00", "1,0,11000.00", "0,1,21000.00"}) // 분할일 − 평가 세션, 실행일 − 평가일, 종료 금액(예수금 1,000 + 평가금)
    void VR_갱신은_평가일_원주가를_그_뒤에_반영한_분할_비율로_나눈다(int exDateOffset, int daysLate, String endAmount) {
        LocalDate dueDate = CYCLE_START.plusWeeks(4);
        LocalDate session = dueDate.minusDays(1);
        givenConvertedLedger();
        when(splitStore.findAppliedByStrategyId(STRATEGY_ID)).thenReturn(Map.ofEntries(applied(session.plusDays(exDateOffset), 1, 2)));

        service.rollIfDue(ctx, CLOSING_PRICE, dueDate.plusDays(daysLate));

        verify(marketData).requireConfirmedClose(StrategyTicker.TQQQ, session);
        verify(cycleSnapshotCreator).rolloverVrCycle(eq(CYCLE_ID), eq(new BigDecimal(endAmount)), eq(dueDate), any());
        // 종가를 읽는 사이 반영된 분할도 보도록 잠근 뒤에 읽는다
        InOrder order = inOrder(strategyCycleStore, splitStore);
        order.verify(strategyCycleStore).lockForUpdate(CYCLE_ID);
        order.verify(splitStore).findAppliedByStrategyId(STRATEGY_ID);
    }

    @Test
    void VR_갱신은_분할이_여러_번이면_이어서_나눈다() {
        LocalDate dueDate = CYCLE_START.plusWeeks(4);
        givenConvertedLedger();
        when(splitStore.findAppliedByStrategyId(STRATEGY_ID)).thenReturn(Map.ofEntries(applied(dueDate, 1, 2), applied(dueDate.plusDays(3), 5, 1)));

        service.rollIfDue(ctx, CLOSING_PRICE, dueDate.plusDays(7));

        // 100 ÷ 2 × 5 = 250 → 200주 50,000
        verify(cycleSnapshotCreator).rolloverVrCycle(eq(CYCLE_ID), eq(new BigDecimal("51000.00")), eq(dueDate), any());
    }

    // 등록되지 않은 분할은 알 수 없다 — 분할이 없을 때와 같이 원주가 그대로 쓴다
    @Test
    void 반영된_분할이_없으면_원주가를_그대로_쓴다() {
        LocalDate dueDate = CYCLE_START.plusWeeks(4);
        givenConvertedLedger();

        service.rollIfDue(ctx, CLOSING_PRICE, dueDate.plusDays(1));

        verify(cycleSnapshotCreator).rolloverVrCycle(eq(CYCLE_ID), eq(new BigDecimal("21000.00")), eq(dueDate), any());
        assertThat(created().closingPrice()).isEqualTo(new BigDecimal("100.00"));
    }

    // 리포트 마커가 이미 남은 뒤라 예외를 던지면 뒤 단계(주문 상태 기록)까지 끊긴다 — 종가 조회 실패처럼 알리고 다음 매매일에 다시 한다
    @Test
    void 분할_대기를_읽지_못하면_알리고_갱신을_미룬다() {
        givenDue();
        when(splitGuard.pendingIds(any(), any())).thenThrow(new IllegalStateException("DB 오류"));

        service.rollIfDue(ctx, CLOSING_PRICE, CYCLE_START.plusWeeks(4));

        verify(cycleSnapshotCreator, never()).rolloverVrCycle(any(), any(), any(), any());
        verify(eventPublisher, times(1)).publishEvent(any(TradingErrorEvent.class));
    }

    @Test
    void 분할_반영_대기면_종가를_읽지_않고_갱신을_미룬다() {
        givenDue();
        when(splitGuard.pendingIds(StrategyTicker.TQQQ, List.of(STRATEGY_ID))).thenReturn(Set.of(STRATEGY_ID));

        service.rollIfDue(ctx, CLOSING_PRICE, CYCLE_START.plusWeeks(4));

        verify(cycleSnapshotCreator, never()).rolloverVrCycle(any(), any(), any(), any());
        verifyNoInteractions(marketData, eventPublisher);
    }

    // 종가를 읽은 뒤 등록된 분할 — 잠근 다음에 다시 본다
    @Test
    void 종가를_읽는_사이_분할이_등록되면_잠금_안에서_미룬다() {
        givenDue();
        when(splitGuard.pendingIds(StrategyTicker.TQQQ, List.of(STRATEGY_ID))).thenReturn(Set.of(), Set.of(STRATEGY_ID));

        service.rollIfDue(ctx, CLOSING_PRICE, CYCLE_START.plusWeeks(4));

        InOrder order = inOrder(marketData, strategyCycleStore, splitGuard);
        order.verify(marketData).requireConfirmedClose(any(), any());
        order.verify(strategyCycleStore).lockForUpdate(CYCLE_ID);
        order.verify(splitGuard).pendingIds(StrategyTicker.TQQQ, List.of(STRATEGY_ID));
        verify(cycleSnapshotCreator, never()).rolloverVrCycle(any(), any(), any(), any());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    @DisplayName("다음 롤오버일 하루 전까지는 밀린 롤오버를 원래 롤오버일 기준으로 한다")
    void oneDayBeforeSecondDue_rollsToFirstDue() {
        LocalDate firstDue = CYCLE_START.plusWeeks(4);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));

        service.rollIfDue(ctx, CLOSING_PRICE, CYCLE_START.plusWeeks(8).minusDays(1));

        assertThat(created().startDate()).isEqualTo(firstDue);
    }

    @Test
    @DisplayName("밀린 상태에서 다음 due일이 휴장이라 롤오버일이 오늘로 당겨졌으면 그 주기까지 넘긴다")
    void overdueWithEarlyRolloverToday_rollsToEarlyDate() {
        LocalDate secondDue = CYCLE_START.plusWeeks(8);
        LocalDate today = secondDue.minusDays(2);
        lenient().when(marketCalendarPort.isMarketOpen(secondDue)).thenReturn(false);
        lenient().when(marketCalendarPort.isMarketOpen(secondDue.minusDays(1))).thenReturn(false);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));

        service.rollIfDue(ctx, CLOSING_PRICE, today);

        assertThat(created().startDate()).isEqualTo(today);
        assertThat(created().rampWeeks()).isEqualTo(8L);
    }

    @Test
    @DisplayName("due일이 휴장(주말)이면 종료일/시작일/평가종가 모두 그 직전 거래일 기준 — due일 자체가 아님")
    void dueDateOnHoliday_anchorsToLastTradingDay() {
        // CYCLE_START(2026-06-01)는 월요일 — +2주(due=06-15, 월요일)로 만들고, due일 자체를 휴장으로 만들어
        // 직전 거래일(06-12, 금요일)로 역탐색되는지 검증한다
        StrategyVrDetail twoWeekDetail = new StrategyVrDetail(STRATEGY_VERSION_ID, 2, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        LocalDate dueDate = CYCLE_START.plusWeeks(2); // 2026-06-15
        LocalDate lastTradingDay = dueDate.minusDays(3); // 2026-06-12 (금)
        LocalDate today = dueDate; // 배치는 due일 당일에 정상 실행됐다고 가정 — due일 자체가 휴장인 케이스

        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(twoWeekDetail));
        // due일과 그 사이 이틀은 휴장, 그 이전(lastTradingDay)부터는 거래일
        when(marketCalendarPort.isMarketOpen(dueDate)).thenReturn(false);
        when(marketCalendarPort.isMarketOpen(dueDate.minusDays(1))).thenReturn(false);
        when(marketCalendarPort.isMarketOpen(dueDate.minusDays(2))).thenReturn(false);
        when(marketCalendarPort.isMarketOpen(lastTradingDay)).thenReturn(true);
        BigDecimal holidayEvalPrice = new BigDecimal("60.00");
        when(marketData.requireConfirmedClose(StrategyTicker.TQQQ, lastTradingDay.minusDays(1))).thenReturn(holidayEvalPrice); // 세션일로 변환해 조회
        when(cycleSnapshotCreator.rolloverVrCycle(any(), any(), any(), any(CycleSnapshotCreator.VrCycleStart.class)))
                .thenReturn(aStrategyCycle()
                        .strategyId(STRATEGY_ID)
                        .strategyVersionId(STRATEGY_VERSION_ID)
                        .startAmount(USD_DEPOSIT)
                        .startDate(lastTradingDay)
                        .createdAt(Instant.now())
                        .build());

        service.rollIfDue(ctx, CLOSING_PRICE, today);

        // 평가금 = holdings(10) × 직전 거래일 종가(60.00) = 600.00 — due일 자체가 아닌 직전 거래일 종가로 계산됨
        verify(marketData).requireConfirmedClose(StrategyTicker.TQQQ, lastTradingDay.minusDays(1));
        verify(cycleSnapshotCreator).rolloverVrCycle(eq(CYCLE_ID), eq(new BigDecimal("1600.00")), eq(lastTradingDay), any());
        CycleSnapshotCreator.VrCycleStart holidayStart = created();
        assertThat(holidayStart.closingPrice()).isEqualTo(holidayEvalPrice);
        assertThat(holidayStart.startDate()).isEqualTo(lastTradingDay);
    }

    @Test
    @DisplayName("운영 중 재설정으로 새 버전이 있으면 — due일은 사이클 버전 주기, 새 사이클·V′는 활성 버전 값")
    void activeVersionDiffers_dueFromCycleVersion_newCycleUsesActiveVersion() {
        UUID activeVersionId = UUID.randomUUID();
        // 활성 버전: 2주 주기, 적립금 +100
        StrategyVrDetail active = new StrategyVrDetail(activeVersionId, 2, new BigDecimal("20.00"), 100,
                10, 52, 26, 10, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));
        when(strategyStore.findActiveVrDetail(STRATEGY_ID)).thenReturn(Optional.of(active));

        // 2주 차: 활성 버전 주기로는 due지만 사이클 버전(4주) 기준 미도래 → 롤오버 없음
        service.rollIfDue(ctx, CLOSING_PRICE, CYCLE_START.plusWeeks(2));
        verify(cycleSnapshotCreator, never()).rolloverVrCycle(any(), any(), any(), any());

        LocalDate today = CYCLE_START.plusWeeks(4);
        when(cycleSnapshotCreator.rolloverVrCycle(any(), any(), any(), any(CycleSnapshotCreator.VrCycleStart.class)))
                .thenReturn(aStrategyCycle().strategyId(STRATEGY_ID).strategyVersionId(activeVersionId)
                        .startAmount(USD_DEPOSIT).startDate(today).createdAt(Instant.now()).build());
        service.rollIfDue(ctx, CLOSING_PRICE, today);

        CycleSnapshotCreator.VrCycleStart start = created();
        assertThat(start.strategyVersionId()).isEqualTo(activeVersionId);
        BigDecimal expected = VrPosition.nextValue(
                CYCLE_VR.value(), USD_DEPOSIT, CYCLE_VR.gradient(), 100,
                BigDecimal.valueOf(POST_BALANCE.wholeShares()).multiply(CLOSING_PRICE));
        assertThat(start.newValue()).isEqualByComparingTo(expected);
    }

    @Test
    @DisplayName("due일이 비거래일(KST 월요일)이면 직전 거래일(토) 마감 리포트에서 그날 종가로 미리 롤오버한다 — 화요일까지 기다리지 않는다")
    void dueDateOnNonTradingDay_rollsEarlyOnLastTradingDay() {
        // CYCLE_START(2026-06-01, 월요일) + 2주 = due 06-15(월). KST 일·월은 비거래일, 토요일 06-13이 직전 거래일
        LocalDate dueDate = CYCLE_START.plusWeeks(2);
        LocalDate saturday = dueDate.minusDays(2);
        // 램프: initialGradient 11, 2주 유예 후 G+1 — 실행일(06-13)로 세면 경과 1주(11), due일(06-15)로 세면 2주(12)
        StrategyVrDetail twoWeekRamp = new StrategyVrDetail(STRATEGY_VERSION_ID, 2, new BigDecimal("15.00"), 0,
                11, 2, 52, 20, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(twoWeekRamp));
        when(marketCalendarPort.isMarketOpen(dueDate)).thenReturn(false);
        when(marketCalendarPort.isMarketOpen(dueDate.minusDays(1))).thenReturn(false);
        BigDecimal saturdayClose = new BigDecimal("60.00");
        when(marketData.requireConfirmedClose(StrategyTicker.TQQQ, saturday.minusDays(1))).thenReturn(saturdayClose);

        service.rollIfDue(ctx, saturdayClose, saturday);

        // 평가일 = 실행일 = 토요일 — 1000 + 10 × 60 = 1600
        verify(cycleSnapshotCreator).rolloverVrCycle(eq(CYCLE_ID), eq(new BigDecimal("1600.00")), eq(saturday), any());
        CycleSnapshotCreator.VrCycleStart start = created();
        assertThat(start.startDate()).isEqualTo(saturday);
        assertThat(start.closingPrice()).isEqualByComparingTo(saturdayClose);
        assertThat(start.gradient()).isEqualTo(12); // 램프 주수는 due일 기준
    }

    @Test
    @DisplayName("월요일 시작이 토요일로 당겨진 뒤 두 번째 롤오버도 램프 주수를 일정대로(4주) 센다 — 26일을 3주로 내림하지 않는다")
    void secondRolloverAfterEarlyRoll_countsScheduledWeeks() {
        // 최초 사이클 06-01(월) 시작, 2주 주기 → 첫 롤오버는 06-15(월, 비거래)를 06-13(토)에 미리 해 두 번째 사이클이 06-13 시작
        // 두 번째 due = 06-27(토) — 최초 시작부터 26일이지만 일정상 4주째 롤오버
        // 램프: initialGradient 11, 4주 유예 후 G+1 — 4주로 세면 12, 3주로 내림하면 11(한 사이클 늦게 오름)
        LocalDate secondStart = CYCLE_START.plusDays(12);
        StrategyCycle secondCycle = aStrategyCycle()
                .id(CYCLE_ID)
                .strategyId(STRATEGY_ID)
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(USD_DEPOSIT)
                .startDate(secondStart)
                .createdAt(Instant.now())
                .build();
        BatchContext secondCtx = new BatchContext(VR_STRATEGY, secondCycle, ACCOUNT, USER);
        StrategyVrDetail rampAtFourWeeks = new StrategyVrDetail(STRATEGY_VERSION_ID, 2, new BigDecimal("15.00"), 0,
                11, 4, 52, 20, new BigDecimal("0.50"), 4, 0, new BigDecimal("0.50"));
        LocalDate dueDate = secondStart.plusWeeks(2); // 06-27(토)
        StrategyCycleVrDetail secondCycleVr = new StrategyCycleVrDetail(
                CYCLE_ID, new BigDecimal("55.00"), 11, new BigDecimal("500.00"), 2L); // 첫 롤오버가 보관한 일정상 2주
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(secondCycleVr));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(rampAtFourWeeks));

        service.rollIfDue(secondCtx, CLOSING_PRICE, dueDate);

        CycleSnapshotCreator.VrCycleStart start = created();
        assertThat(start.gradient()).isEqualTo(12);
        assertThat(start.rampWeeks()).isEqualTo(4L);
    }

    @Test
    @DisplayName("휴장 앞당김이 4일 쌓인 사이클(KST 12-22 화 시작 → MLK 3일 + 성금요일 1일)도 램프 주수를 사이클 값 + 주기로 세어 16주째에 G가 오른다")
    void rolloverAfterFourDaysOfEarlyRolls_countsScheduledWeeks() {
        // 2026-12-22(화) 시작 2주 주기: due 2027-01-19(화) = 미국 MLK 다음 날이라 비거래 → 01-16(토)로 3일 당김, 이후 토요일 사이클
        // due 03-27(토) = 미국 성금요일(03-26) 다음 날이라 비거래 → 03-26(금)으로 1일 더 당김(누적 4일)
        // 03-26 사이클 = 일정상 14주, 다음 due 04-09(금) = 16주 — 최초 시작부터 108일이라 일수 반올림이면 15주
        // 램프: initialGradient 10, 16주 유예 후 +1 → 11이어야 한다
        LocalDate thirdStart = LocalDate.of(2027, 3, 26);
        StrategyCycle pulledCycle = aStrategyCycle()
                .id(CYCLE_ID)
                .strategyId(STRATEGY_ID)
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(USD_DEPOSIT)
                .startDate(thirdStart)
                .createdAt(Instant.now())
                .build();
        BatchContext pulledCtx = new BatchContext(VR_STRATEGY, pulledCycle, ACCOUNT, USER);
        StrategyVrDetail rampAtSixteenWeeks = new StrategyVrDetail(STRATEGY_VERSION_ID, 2, new BigDecimal("15.00"), 0,
                10, 16, 52, 20, new BigDecimal("0.50"), 52, 0, new BigDecimal("0.50"));
        StrategyCycleVrDetail pulledCycleVr = new StrategyCycleVrDetail(
                CYCLE_ID, new BigDecimal("55.00"), 10, new BigDecimal("500.00"), 14L);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(pulledCycleVr));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(rampAtSixteenWeeks));

        service.rollIfDue(pulledCtx, CLOSING_PRICE, LocalDate.of(2027, 4, 9));

        CycleSnapshotCreator.VrCycleStart start = created();
        assertThat(start.gradient()).isEqualTo(11);
        assertThat(start.rampWeeks()).isEqualTo(16L); // 새 사이클에 보관 — 다음 롤오버는 18주
        verify(strategyCycleStore, never()).findFirstByStrategyId(any()); // 최초 시작일로 다시 세지 않는다
    }

    @Test
    @DisplayName("비거래 due일의 직전 거래일 전날(금)에는 롤오버하지 않는다")
    void dueDateOnNonTradingDay_dayBeforeRolloverDate_doesNotRoll() {
        StrategyVrDetail twoWeekDetail = new StrategyVrDetail(STRATEGY_VERSION_ID, 2, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        LocalDate dueDate = CYCLE_START.plusWeeks(2); // 06-15(월)
        LocalDate friday = dueDate.minusDays(3);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(twoWeekDetail));
        when(marketCalendarPort.isMarketOpen(dueDate)).thenReturn(false);
        when(marketCalendarPort.isMarketOpen(dueDate.minusDays(1))).thenReturn(false);

        service.rollIfDue(ctx, CLOSING_PRICE, friday);

        verify(cycleSnapshotCreator, never()).rolloverVrCycle(any(), any(), any(), any());
    }

    @Test
    @DisplayName("캘린더 미적재(탐색 범위에 개장일 없음)면 앞당기지 않고 due일 그대로 판정한다")
    void calendarMissing_fallsBackToDueDate() {
        LocalDate dueDate = CYCLE_START.plusWeeks(4);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));
        when(marketCalendarPort.isMarketOpen(any())).thenReturn(false);

        service.rollIfDue(ctx, CLOSING_PRICE, dueDate.minusDays(1));

        verify(cycleSnapshotCreator, never()).rolloverVrCycle(any(), any(), any(), any());
    }

    @Test
    @DisplayName("V′ 계산값 검증 — gradient=10, recurringAmount=0, evaluation=holdings×closingPrice")
    void newValue_calculatedCorrectly() {
        // V′ = V + pool/G + recurring + (evaluation − V)/(2√G)
        // = 55 + 1000/10 + 0 + (10×50 − 55)/(2×√10)
        // = 55 + 100 + 0 + (500 − 55)/(2×3.16227...)
        // = 55 + 100 + 445/6.32455... ≈ 55 + 100 + 70.39... ≈ 225.39...
        LocalDate today = CYCLE_START.plusWeeks(4);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));
        when(cycleSnapshotCreator.rolloverVrCycle(any(), any(), any(), any(CycleSnapshotCreator.VrCycleStart.class)))
                .thenReturn(aStrategyCycle()
                        .strategyId(STRATEGY_ID)
                        .strategyVersionId(STRATEGY_VERSION_ID)
                        .startAmount(USD_DEPOSIT)
                        .startDate(today)
                        .createdAt(Instant.now())
                        .build());

        service.rollIfDue(ctx, CLOSING_PRICE, today);

        // newValue 캡처 후 범위 검증 (소수점 반올림 허용 ±0.01)
        CycleSnapshotCreator.VrCycleStart start = created();
        BigDecimal expectedNewValue = VrPosition.nextValue(
                CYCLE_VR.value(), USD_DEPOSIT, CYCLE_VR.gradient(), DETAIL.recurringAmount(),
                BigDecimal.valueOf(POST_BALANCE.wholeShares()).multiply(CLOSING_PRICE));
        assertThat(start.newValue()).isEqualByComparingTo(expectedNewValue);
    }

    @Test
    @DisplayName("gradient 이월 — cycleVr.gradient() 값이 새 사이클에 그대로 전달")
    void gradient_passedThrough() {
        LocalDate today = CYCLE_START.plusWeeks(4);
        // gradient=10 (cycleVr 고정값)
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));
        when(cycleSnapshotCreator.rolloverVrCycle(any(), any(), any(), any(CycleSnapshotCreator.VrCycleStart.class)))
                .thenReturn(aStrategyCycle()
                        .strategyId(STRATEGY_ID)
                        .strategyVersionId(STRATEGY_VERSION_ID)
                        .startAmount(USD_DEPOSIT)
                        .startDate(today)
                        .createdAt(Instant.now())
                        .build());

        service.rollIfDue(ctx, CLOSING_PRICE, today);
        CycleSnapshotCreator.VrCycleStart start = created();
        assertThat(start.gradient()).isEqualTo(CYCLE_VR.gradient()); // 10 이월
    }

    @Test
    @DisplayName("poolLimitRate 전달 — 새 사이클에 detail.poolLimitRateAt(weeks) 값이 그대로 전달된다 (달러 파생은 조회 시점으로 이동)")
    void poolLimitRate_passedThroughToNewCycle() {
        // DETAIL.recurringAmount=0 → poolLimitRate=0.50, 램프 미개입(gMax=initial, floor=initial)이라 weeks=4에도 그대로 0.50
        // poolLimit(달러) 파생은 더 이상 이 서비스가 계산하지 않음 — CycleOrderComputer/buildSummary가 개장 pool×poolLimitRate로 조회 시점에 파생
        LocalDate today = CYCLE_START.plusWeeks(4);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));
        when(cycleSnapshotCreator.rolloverVrCycle(any(), any(), any(), any(CycleSnapshotCreator.VrCycleStart.class)))
                .thenReturn(aStrategyCycle()
                        .strategyId(STRATEGY_ID)
                        .strategyVersionId(STRATEGY_VERSION_ID)
                        .startAmount(USD_DEPOSIT)
                        .startDate(today)
                        .createdAt(Instant.now())
                        .build());

        service.rollIfDue(ctx, CLOSING_PRICE, today);
        CycleSnapshotCreator.VrCycleStart start = created();
        assertThat(start.poolLimitRate()).isEqualByComparingTo(new BigDecimal("0.50"));
    }

    @Test
    @DisplayName("V′ ≤ 0 — 롤오버 보류, 롤오버 미호출, 관리자+사용자 알림")
    void negativeNewValue_abortsRollover() {
        // evaluation=0 (holdings=0), pool=1, gradient=10, recurring=-9999 → V′ 음수 유도
        AccountBalance zeroHoldingsBalance = new AccountBalance(0, null, new BigDecimal("1.00"));
        // V=55, pool=1, G=10, recurring=-9999, evaluation=0
        // V′ = 55 + 1/10 + (-9999) + (0-55)/(2×√10) ≈ 55 + 0.1 - 9999 + ... 음수
        StrategyCycleVrDetail negVrDetail = new StrategyCycleVrDetail(
                CYCLE_ID, new BigDecimal("55.00"), 10, new BigDecimal("500.00"), 0L);
        // recurringAmount=-9999 → gradient=20, poolLimitRate=0.25 (램프 미개입 고정값)
        StrategyVrDetail negDetail = new StrategyVrDetail(STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), -9999,
                20, 52, 26, 20, new BigDecimal("0.25"), 52, 26, new BigDecimal("0.25"));

        LocalDate today = CYCLE_START.plusWeeks(4);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(negVrDetail));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(negDetail));

        when(cyclePositionStore.findLatestOne(CYCLE_ID)).thenReturn(Optional.of(position(zeroHoldingsBalance)));
        service.rollIfDue(ctx, CLOSING_PRICE, today);

        verify(cycleSnapshotCreator, never()).rolloverVrCycle(any(), any(), any(), any());
        verify(eventPublisher).publishEvent(any(TradingErrorEvent.class)); // 관리자 알림
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent tee
                && USER.userId().equals(tee.userId()))); // 사용자 알림
    }

    @Test
    @DisplayName("V=0, holdings>0(현금 시작 bootstrap 뒤 첫 롤오버): 평가금을 기준 V로 써서 V′ = 평가금 + pool/G + 적립금")
    void rollIfDue_valueZeroWithHoldings_usesEvaluationAsBase() {
        StrategyCycleVrDetail zeroCycleVr = new StrategyCycleVrDetail(
                CYCLE_ID, BigDecimal.ZERO, 10, new BigDecimal("0.75"), 0L);
        StrategyVrDetail depositDetail = new StrategyVrDetail(
                STRATEGY_VERSION_ID, 2, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75"));
        AccountBalance postBalance = new AccountBalance(89, new BigDecimal("80.00"), new BigDecimal("2880.00"));
        LocalDate today = CYCLE_START.plusWeeks(2);

        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(zeroCycleVr));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(depositDetail));

        when(cyclePositionStore.findLatestOne(CYCLE_ID)).thenReturn(Optional.of(position(postBalance)));
        service.rollIfDue(ctx, CLOSING_PRICE, today);

        // 평가금 = 89 × 확정 종가, V′ = 평가금 + 2880/10 (괴리항 0)
        BigDecimal evaluation = BigDecimal.valueOf(89).multiply(CLOSING_PRICE);
        BigDecimal expected = evaluation.add(new BigDecimal("288")).setScale(2, java.math.RoundingMode.HALF_UP);
        ArgumentCaptor<CycleSnapshotCreator.VrCycleStart> captor = ArgumentCaptor.forClass(CycleSnapshotCreator.VrCycleStart.class);
        verify(cycleSnapshotCreator).rolloverVrCycle(eq(CYCLE_ID), any(), eq(today), captor.capture());
        assertThat(captor.getValue().newValue()).isEqualByComparingTo(expected);
    }

    @Test
    @DisplayName("V=0, holdings=0인 채로 due 도래해도 nextValue 공식대로 V가 자연 성장한다 (강제 0 가드 제거)")
    void rollIfDue_valueZeroHoldingsZero_newValueGrowsNaturally() {
        StrategyCycleVrDetail zeroCycleVr = new StrategyCycleVrDetail(
                CYCLE_ID, BigDecimal.ZERO, 10, BigDecimal.ZERO, 0L);
        StrategyVrDetail depositDetail = new StrategyVrDetail(
                STRATEGY_VERSION_ID, 2, new BigDecimal("15.00"), 200,
                10, 52, 26, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75"));
        AccountBalance postBalance = new AccountBalance(0, null, BigDecimal.ZERO);
        LocalDate today = CYCLE_START.plusWeeks(2);

        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(zeroCycleVr));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(depositDetail));

        when(cyclePositionStore.findLatestOne(CYCLE_ID)).thenReturn(Optional.of(position(postBalance)));
        service.rollIfDue(ctx, CLOSING_PRICE, today);

        // 종료금액은 적립 반영 전(pre-injection) 총자산 기준 — evaluation=0, pool=0 → 0.00
        // V′ 공식은 원래 pool(0, 적립 반영 전) 사용 — recurringAmount는 별도 항으로만 더해짐
        // nextValue(0, pool=0, G=10, recurring=200, eval=0) = 0 + 0/10 + 200 + (0-0)/(2√10) = 200.00
        // 다음 사이클 실 현금(pool)만 adjustedPool = pool(0) + recurringAmount(200) = 200으로 승계
        AccountBalance expectedNewCycleBalance = new AccountBalance(0, null, new BigDecimal("200.00"));
        // poolLimitRate는 달러 파생 없이 그대로 전달 — depositDetail은 램프 미개입(gMax/floor=initial)이라 initialPoolLimitRate(0.75) 그대로
        verify(cycleSnapshotCreator).rolloverVrCycle(eq(CYCLE_ID), eq(new BigDecimal("0.00")), eq(today),
                eq(new CycleSnapshotCreator.VrCycleStart(
                STRATEGY_ID, STRATEGY_VERSION_ID, expectedNewCycleBalance, CLOSING_PRICE,
                new BigDecimal("200.00"), 10, new BigDecimal("0.75"), 2L, today))); // 램프 주수 0 + 주기 2
        verify(eventPublisher, never()).publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent tee
                && USER.userId().equals(tee.userId())));
    }

    @Test
    @DisplayName("인출식 롤오버 — 예수금에서 recurringAmount(음수)만큼 실제 차감된 pool로 새 사이클 개장")
    void rollIfDue_withdrawal_deductsFromPool() {
        // pool=1000, recurringAmount=-100 → adjustedPool=900
        StrategyVrDetail withdrawDetail = new StrategyVrDetail(
                STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), -100,
                10, 52, 26, 10, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        LocalDate today = CYCLE_START.plusWeeks(4);

        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(withdrawDetail));
        when(cycleSnapshotCreator.rolloverVrCycle(any(), any(), any(), any(CycleSnapshotCreator.VrCycleStart.class)))
                .thenReturn(aStrategyCycle()
                        .strategyId(STRATEGY_ID)
                        .strategyVersionId(STRATEGY_VERSION_ID)
                        .startAmount(USD_DEPOSIT)
                        .startDate(today)
                        .createdAt(Instant.now())
                        .build());

        service.rollIfDue(ctx, CLOSING_PRICE, today);

        // 종료금액은 인출 반영 전 pool(1000) 기준 총자산 그대로
        verify(cycleSnapshotCreator).rolloverVrCycle(eq(CYCLE_ID), eq(new BigDecimal("1500.00")), eq(today), any());
        CycleSnapshotCreator.VrCycleStart start = created();
        assertThat(start.postBalance().deposit()).isEqualByComparingTo(new BigDecimal("900.00"));
    }

    @Test
    @DisplayName("인출식이 예수금을 초과 — pool 음수 전환 시 롤오버 보류, 관리자+사용자 알림")
    void rollIfDue_withdrawalExceedsPool_abortsRollover() {
        // pool=1000, recurringAmount=-2000 → adjustedPool=-1000 (음수) → 롤오버 보류
        StrategyVrDetail overWithdrawDetail = new StrategyVrDetail(
                STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), -2000,
                20, 52, 26, 20, new BigDecimal("0.25"), 52, 26, new BigDecimal("0.25"));
        LocalDate today = CYCLE_START.plusWeeks(4);

        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(overWithdrawDetail));

        service.rollIfDue(ctx, CLOSING_PRICE, today);

        verify(cycleSnapshotCreator, never()).rolloverVrCycle(any(), any(), any(), any());
        verify(eventPublisher).publishEvent(any(TradingErrorEvent.class));
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent tee
                && USER.userId().equals(tee.userId())));
    }

    @Test
    @DisplayName("같은 사유로 보류가 이어지면 첫날만 알린다 — 매 거래일 재판정은 그대로")
    void heldForSameReason_notifiesOnlyOnFirstDay() {
        stubHold(detailWithRecurring(-2000), POST_BALANCE); // 예수금 1000 − 인출 2000 → 음수

        LocalDate due = CYCLE_START.plusWeeks(4);
        for (int day = 0; day < 3; day++) service.rollIfDue(ctx, CLOSING_PRICE, due.plusDays(day));

        verify(cyclePositionStore, times(3)).findLatestOne(CYCLE_ID); // 매일 재판정
        assertThat(adminMessages()).hasSize(1);
        assertThat(userProblems()).hasSize(1);
    }

    @Test
    @DisplayName("종가 누락으로 밀린 뒤 시작된 보류도 알린다")
    void holdStartingAfterRolloverDate_notifies() {
        stubHold(detailWithRecurring(-2000), POST_BALANCE);

        service.rollIfDue(ctx, CLOSING_PRICE, CYCLE_START.plusWeeks(4).plusDays(2));

        assertThat(userProblems()).hasSize(1);
    }

    @Test
    @DisplayName("보류 사유가 바뀌면 다시 알린다")
    void holdReasonChanged_notifiesAgain() {
        LocalDate due = CYCLE_START.plusWeeks(4);
        // 1일차: 예수금 1000 − 인출 2000 → 음수
        stubHold(detailWithRecurring(-2000), POST_BALANCE);
        service.rollIfDue(ctx, CLOSING_PRICE, due);
        // 2일차: 예수금이 2000으로 늘어 인출은 되지만 V′ = 55 + 200 − 2000 + … < 0
        when(cyclePositionStore.findLatestOne(CYCLE_ID)).thenReturn(Optional.of(position(
                new AccountBalance(10, new BigDecimal("45.00"), new BigDecimal("2000.00")))));
        service.rollIfDue(ctx, CLOSING_PRICE, due.plusDays(1));

        verify(cycleSnapshotCreator, never()).rolloverVrCycle(any(), any(), any(), any());
        assertThat(adminMessages()).hasSize(2).allMatch(m -> m.contains(STRATEGY_ID.toString())); // 관리자 문구는 strategyId 유지
        // 사용자 문구는 계좌 별칭·종목으로 알아보게 하고 UUID를 내보내지 않는다
        String target = "[" + ACCOUNT.nickname() + " TQQQ 밸류리밸런싱] ";
        assertThat(userProblems()).containsExactly(
                new TradingProblemEvent(USER_ID, "사이클 전환 보류",
                        target + "인출 금액이 예수금보다 커서 다음 주기로 넘어가지 못했습니다. 인출 금액을 조정해 주세요."),
                new TradingProblemEvent(USER_ID, "사이클 전환 보류",
                        target + "다음 주기 목표 평가금(V)이 0 이하로 계산돼 다음 주기로 넘어가지 못했습니다. 설정을 조정해 주세요."));
    }

    // 4주 주기, 램프 미개입 — recurringAmount만 다르다
    private static StrategyVrDetail detailWithRecurring(int recurringAmount) {
        return new StrategyVrDetail(STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), recurringAmount,
                10, 52, 26, 10, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
    }

    private void stubHold(StrategyVrDetail detail, AccountBalance balance) {
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(detail));
        when(cyclePositionStore.findLatestOne(CYCLE_ID)).thenReturn(Optional.of(position(balance)));
    }

    private List<String> adminMessages() {
        return published(TradingErrorEvent.class).stream().map(TradingErrorEvent::message).toList();
    }

    private List<TradingProblemEvent> userProblems() {
        return published(TradingProblemEvent.class);
    }

    private <T> List<T> published(Class<T> type) {
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, atLeast(0)).publishEvent(events.capture());
        return events.getAllValues().stream().filter(type::isInstance).map(type::cast).toList();
    }

    @Test
    @DisplayName("closingPrice null — 롤오버 skip, 롤오버 미호출, 관리자 알림")
    void nullClosingPrice_skipWithNotify() {
        LocalDate today = CYCLE_START.plusWeeks(4);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));

        service.rollIfDue(ctx, null, today);

        verify(cycleSnapshotCreator, never()).rolloverVrCycle(any(), any(), any(), any());
        verify(eventPublisher).publishEvent(any(TradingErrorEvent.class));
    }

    @Test
    @DisplayName("due일 확정 종가 없음(requireConfirmedClose ISE) — 롤오버 없음, 관리자 알림 1건")
    void missingConfirmedClose_skipWithOneNotify() {
        LocalDate today = CYCLE_START.plusWeeks(4);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));
        when(marketData.requireConfirmedClose(any(), any())).thenThrow(new IllegalStateException("TQQQ 종가를 조회하지 못했습니다."));

        service.rollIfDue(ctx, CLOSING_PRICE, today);

        verify(cycleSnapshotCreator, never()).rolloverVrCycle(any(), any(), any(), any());
        verify(eventPublisher, times(1)).publishEvent(any(TradingErrorEvent.class));
    }

    @Test
    @DisplayName("cycleVr 미존재 — notifyError 후 return, 롤오버 미호출")
    void cycleVrNotFound_notifiesAndReturns() {
        LocalDate today = CYCLE_START.plusWeeks(4);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.empty());
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));

        service.rollIfDue(ctx, CLOSING_PRICE, today);

        verify(cycleSnapshotCreator, never()).rolloverVrCycle(any(), any(), any(), any());
        verify(eventPublisher).publishEvent(any(TradingErrorEvent.class));
    }

    @Test
    @DisplayName("holdings 승계 — 새 사이클에 postBalance(holdings=10, avgPrice=45) 그대로 전달")
    void holdingsInherited_inNewCycle() {
        LocalDate today = CYCLE_START.plusWeeks(4);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));
        when(cycleSnapshotCreator.rolloverVrCycle(any(), any(), any(), any(CycleSnapshotCreator.VrCycleStart.class)))
                .thenReturn(aStrategyCycle()
                        .strategyId(STRATEGY_ID)
                        .strategyVersionId(STRATEGY_VERSION_ID)
                        .startAmount(USD_DEPOSIT)
                        .startDate(today)
                        .createdAt(Instant.now())
                        .build());

        service.rollIfDue(ctx, CLOSING_PRICE, today);

        // postBalance가 새 사이클 스냅샷에 그대로 전달됨 확인
        CycleSnapshotCreator.VrCycleStart start = created();
        AccountBalance captured = start.postBalance();
        assertThat(captured.wholeShares()).isEqualTo(10);
        assertThat(captured.avgPrice()).isEqualByComparingTo(new BigDecimal("45.00"));
        assertThat(captured.deposit()).isEqualByComparingTo(USD_DEPOSIT);
    }

    @Test
    @DisplayName("롤오버 완료 후 사용자 새 사이클 알림 발송")
    void afterRollover_notifiesUser() {
        LocalDate today = CYCLE_START.plusWeeks(4);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));
        when(cycleSnapshotCreator.rolloverVrCycle(any(), any(), any(), any(CycleSnapshotCreator.VrCycleStart.class)))
                .thenReturn(aStrategyCycle()
                        .strategyId(STRATEGY_ID)
                        .strategyVersionId(STRATEGY_VERSION_ID)
                        .startAmount(USD_DEPOSIT)
                        .startDate(today)
                        .createdAt(Instant.now())
                        .build());

        service.rollIfDue(ctx, CLOSING_PRICE, today);

        verify(eventPublisher).publishEvent(new NewCycleStartedEvent(USER.userId(), ACCOUNT.id(), ACCOUNT.nickname(),
                VR_STRATEGY.type(), VR_STRATEGY.ticker(), USD_DEPOSIT));
    }

    // ── 경과주수 기반 램프 재계산 검증 (신규 기능 핵심 회귀) ──────────────────────────

    @Test
    @DisplayName("gradient 램프 재계산 — 유예기간을 넘긴 경과주수면 스냅샷(cycleVr.gradient())이 아닌 detail.gradientAt(weeks) 사용")
    void gradient_recalculatedFromRamp_notSnapshot() {
        // 사이클 램프 주수를 크게 둬 유예기간(52주)을 넘긴 경과주수를 만든다 (스냅샷 이월이면 gradient=10 그대로일 것)
        StrategyCycleVrDetail lateCycleVr = new StrategyCycleVrDetail(
                CYCLE_ID, new BigDecimal("55.00"), 10, new BigDecimal("500.00"), 150L); // 일정상 150주째 사이클
        // 램프 활성 detail: initialGradient=10, 52주 유예 후 26주마다 +1, 상한 20
        StrategyVrDetail rampingDetail = new StrategyVrDetail(STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 20, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        LocalDate today = CYCLE_START.plusWeeks(4); // 현재 사이클(CYCLE)의 due는 그대로 충족

        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(lateCycleVr)); // 스냅샷 gradient=10
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(rampingDetail));
        when(cycleSnapshotCreator.rolloverVrCycle(any(), any(), any(), any(CycleSnapshotCreator.VrCycleStart.class)))
                .thenReturn(aStrategyCycle()
                        .strategyId(STRATEGY_ID)
                        .strategyVersionId(STRATEGY_VERSION_ID)
                        .startAmount(USD_DEPOSIT)
                        .startDate(today)
                        .createdAt(Instant.now())
                        .build());

        long expectedWeeks = 150 + 4; // 사이클 램프 주수 + 주기
        int expectedGradient = rampingDetail.gradientAt(expectedWeeks);
        // 테스트 픽스처 유효성 자체 검증 — 실제로 유예기간을 넘겨 상승했는지 확인
        assertThat(expectedGradient).isGreaterThan(CYCLE_VR.gradient());

        service.rollIfDue(ctx, CLOSING_PRICE, today);
        CycleSnapshotCreator.VrCycleStart start = created();
        // 스냅샷(cycleVr.gradient()=10)이 아니라 램프 재계산값이 사용돼야 함
        assertThat(start.gradient()).isEqualTo(expectedGradient);
        assertThat(start.gradient()).isNotEqualTo(CYCLE_VR.gradient());
    }

    @Test
    @DisplayName("poolLimitRate 램프 재계산 — 새 사이클에 detail.poolLimitRateAt(weeks) 저장 (하강 확인)")
    void poolLimitRate_recalculatedFromRamp() {
        StrategyCycleVrDetail lateCycleVr = new StrategyCycleVrDetail(
                CYCLE_ID, new BigDecimal("55.00"), 10, new BigDecimal("500.00"), 150L); // 일정상 150주째 사이클
        // poolLimitRate 램프만 활성 — gradient는 no-op(gMax=initialGradient)로 고정
        StrategyVrDetail rampingDetail = new StrategyVrDetail(STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.50"));
        LocalDate today = CYCLE_START.plusWeeks(4);

        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(lateCycleVr));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(rampingDetail));
        when(cycleSnapshotCreator.rolloverVrCycle(any(), any(), any(), any(CycleSnapshotCreator.VrCycleStart.class)))
                .thenReturn(aStrategyCycle()
                        .strategyId(STRATEGY_ID)
                        .strategyVersionId(STRATEGY_VERSION_ID)
                        .startAmount(USD_DEPOSIT)
                        .startDate(today)
                        .createdAt(Instant.now())
                        .build());

        long expectedWeeks = 150 + 4; // 사이클 램프 주수 + 주기
        BigDecimal expectedRate = rampingDetail.poolLimitRateAt(expectedWeeks);
        assertThat(expectedRate).isLessThan(rampingDetail.initialPoolLimitRate()); // 실제로 하강했는지 픽스처 유효성 확인

        service.rollIfDue(ctx, CLOSING_PRICE, today);
        CycleSnapshotCreator.VrCycleStart start = created();
        assertThat(start.poolLimitRate()).isEqualByComparingTo(expectedRate);
    }

    @Test
    @DisplayName("램프 주수 기록이 없는 사이클(컬럼 도입 전 행)은 최초 시작일부터 due일까지 반올림으로 대신한다 — 최초 시작일 = due일이면 0주라 초기값")
    void legacyCycleWithoutRampWeeks_fallsBackToFirstStart() {
        // 최초 사이클 시작일 = today(= due일) → 경과 0주
        LocalDate today = CYCLE_START.plusWeeks(4);
        StrategyCycle firstCycle = aStrategyCycle()
                .strategyId(STRATEGY_ID)
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("500.00"))
                .startDate(today)
                .createdAt(Instant.now())
                .build();
        StrategyVrDetail rampingDetail = new StrategyVrDetail(STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 20, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.50"));

        StrategyCycleVrDetail legacyCycleVr = new StrategyCycleVrDetail(
                CYCLE_ID, new BigDecimal("55.00"), 10, new BigDecimal("500.00"), null);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(legacyCycleVr));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(rampingDetail));
        when(strategyCycleStore.findFirstByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(firstCycle));
        when(cycleSnapshotCreator.rolloverVrCycle(any(), any(), any(), any(CycleSnapshotCreator.VrCycleStart.class)))
                .thenReturn(aStrategyCycle()
                        .strategyId(STRATEGY_ID)
                        .strategyVersionId(STRATEGY_VERSION_ID)
                        .startAmount(USD_DEPOSIT)
                        .startDate(today)
                        .createdAt(Instant.now())
                        .build());

        service.rollIfDue(ctx, CLOSING_PRICE, today);
        CycleSnapshotCreator.VrCycleStart start = created();
        assertThat(start.gradient()).isEqualTo(10); // initialGradient
        assertThat(start.poolLimitRate()).isEqualByComparingTo(new BigDecimal("0.75")); // initialPoolLimitRate
        assertThat(start.rampWeeks()).isZero(); // 다음 롤오버부터는 보관된 주수 + 주기로 센다
    }

    @Test
    @DisplayName("리포트 직후 커밋된 투자금 조정 — 사이클을 잠근 뒤 다시 읽은 잔고·V로 롤오버한다")
    void adjustmentCommittedAfterReport_rolloverUsesBalanceAndValueReadUnderLock() {
        // 마감 리포트(마커 커밋) 뒤, 롤오버가 사이클을 잠그기 전에 주식 4주 인출이 커밋된 상황:
        // 잠금 전에는 인출 전 값(10주·V 55)이 보이고, 잠금 뒤에는 인출 후 값(6주·V 33)이 보인다
        LocalDate today = CYCLE_START.plusWeeks(4);
        boolean[] locked = {false};
        doAnswer(inv -> { locked[0] = true; return null; }).when(strategyCycleStore).lockForUpdate(CYCLE_ID);
        StrategyCycleVrDetail afterWithdrawalVr = new StrategyCycleVrDetail(
                CYCLE_ID, new BigDecimal("33.00"), 10, new BigDecimal("500.00"), 0L);
        AccountBalance afterWithdrawal = new AccountBalance(6, new BigDecimal("45.00"), USD_DEPOSIT);
        when(strategyCycleStore.findVrDetail(CYCLE_ID))
                .thenAnswer(inv -> Optional.of(locked[0] ? afterWithdrawalVr : CYCLE_VR));
        doAnswer(inv -> Optional.of(position(locked[0] ? afterWithdrawal : POST_BALANCE)))
                .when(cyclePositionStore).findLatestOne(CYCLE_ID);
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));

        service.rollIfDue(ctx, CLOSING_PRICE, today);

        // 종료금액 = 1000 + 6×50 = 1300, 새 사이클은 6주 승계
        verify(cycleSnapshotCreator).rolloverVrCycle(eq(CYCLE_ID), eq(new BigDecimal("1300.00")), eq(today), any());
        CycleSnapshotCreator.VrCycleStart start = created();
        assertThat(start.postBalance().wholeShares()).isEqualTo(6);
        // V′ = 33 + 1000/10 + (300 − 33)/(2√10) = 33 + 100 + 42.216… = 175.22
        assertThat(start.newValue()).isEqualByComparingTo("175.22");
    }

    @Test
    @DisplayName("잠금을 기다리는 동안 다른 실행이 이미 롤오버했으면 건너뛴다(새 사이클·알림 없음)")
    void rolledOverByAnotherRunWhileWaitingForLock_skips() {
        LocalDate today = CYCLE_START.plusWeeks(4);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));
        StrategyCycle alreadyRolled = aStrategyCycle()
                .id(UUID.randomUUID())
                .strategyId(STRATEGY_ID)
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(USD_DEPOSIT)
                .startDate(today)
                .createdAt(Instant.now())
                .build();
        when(strategyCycleStore.requireLatestByStrategyId(STRATEGY_ID)).thenReturn(alreadyRolled);

        service.rollIfDue(ctx, CLOSING_PRICE, today);

        InOrder order = inOrder(strategyCycleStore);
        order.verify(strategyCycleStore).lockForUpdate(CYCLE_ID);
        order.verify(strategyCycleStore).requireLatestByStrategyId(STRATEGY_ID);
        verify(cycleSnapshotCreator, never()).rolloverVrCycle(any(), any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("잠금을 기다리는 동안 사이클이 종료됐으면 건너뛴다")
    void cycleEndedWhileWaitingForLock_skips() {
        LocalDate today = CYCLE_START.plusWeeks(4);
        when(strategyCycleStore.findVrDetail(CYCLE_ID)).thenReturn(Optional.of(CYCLE_VR));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(DETAIL));
        StrategyCycle ended = aStrategyCycle()
                .id(CYCLE_ID)
                .strategyId(STRATEGY_ID)
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(USD_DEPOSIT)
                .startDate(CYCLE_START)
                .endDate(today)
                .createdAt(Instant.now())
                .build();
        when(strategyCycleStore.requireLatestByStrategyId(STRATEGY_ID)).thenReturn(ended);

        service.rollIfDue(ctx, CLOSING_PRICE, today);

        verify(cycleSnapshotCreator, never()).rolloverVrCycle(any(), any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    private static CyclePosition position(AccountBalance balance) {
        return TradingFixtures.aCyclePosition().strategyCycleId(CYCLE_ID)
                .holdings(balance.holdings()).avgPrice(balance.avgPrice()).deposit(balance.deposit()).build();
    }

    // rolloverVrCycle에 넘긴 입력 캡처 (정확히 1회 호출 검증 포함)
    private CycleSnapshotCreator.VrCycleStart created() {
        ArgumentCaptor<CycleSnapshotCreator.VrCycleStart> captor =
                ArgumentCaptor.forClass(CycleSnapshotCreator.VrCycleStart.class);
        verify(cycleSnapshotCreator).rolloverVrCycle(any(), any(), any(), captor.capture());
        return captor.getValue();
    }
}
