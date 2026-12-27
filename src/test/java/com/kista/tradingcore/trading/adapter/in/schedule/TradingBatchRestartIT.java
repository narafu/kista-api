package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.crypto.AesCryptoService;
import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.application.port.output.BrokerOrderCorrectionPort;
import com.kista.tradingcore.broker.application.port.output.BrokerPricePort;
import com.kista.tradingcore.broker.application.port.output.ExecutionPort;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.broker.domain.model.BrokerCandle;
import com.kista.tradingcore.broker.domain.model.CancelOutcome;
import com.kista.tradingcore.broker.domain.model.Execution;
import com.kista.tradingcore.broker.domain.model.OrderInstruction;
import com.kista.tradingcore.broker.domain.model.OrderResult;
import com.kista.tradingcore.broker.domain.model.SplitProbe;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import com.kista.tradingcore.support.MockTradingBatchScheduler;
import com.kista.tradingcore.trading.adapter.out.heartbeat.HeartbeatAdapter;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.application.service.support.TradingErrorReporter;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.application.service.TradingService;
import com.kista.tradingcore.trading.domain.model.TradingBatchJob;
import com.kista.tradingcore.trading.domain.model.TradingBatchPhase;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.function.Function;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// 마감 접수 뒤 ~ 리포트 전 재기동 — 운영에서 실험하지 않는 대신 실 DB로 확인한다(06 T4 설계 결정 6).
// "프로세스"마다 스케줄러·락 서비스를 새로 만들어 메모리 예약이 사라지고 락 소유자가 바뀐 상태를 만든다. 체크포인트·주문·원장·락은 실제 DB를 쓴다
@Tag("integration")
@SpringBootTest(properties = "spring.data.redis.url=redis://localhost:6379")
@DirtiesContext // 브로커·시세·캘린더 대체 컨텍스트 — 다른 테스트에 재사용되지 않게 폐기
@ActiveProfiles("test")
@org.junit.jupiter.api.parallel.Execution(ExecutionMode.SAME_THREAD) // 실 DB 커밋
@MockTradingBatchScheduler // 컨텍스트의 스케줄러는 끄고 테스트가 만든 것만 돌린다
class TradingBatchRestartIT {

    private static final String LOCK_TABLE = "trading.scheduler_locks";
    private static final String REPORT_LOCK = "trading-close-report";
    private static final BigDecimal PREV_CLOSE = new BigDecimal("20.00");
    private static final BigDecimal CURRENT = new BigDecimal("20.40"); // 계좌 현재가(계획·접수)
    private static final BigDecimal CLOSE = new BigDecimal("20.20");   // 확정 종가(리포트)

    @Autowired TradingService tradingService;
    @Autowired StrategyStore strategyStore;
    @Autowired BatchContextFactory contextFactory;
    @Autowired SchedulerJobRunner jobRunner;
    @Autowired TradingBatchRunStore batchRunStore;
    @Autowired JdbcTemplate jdbc;
    @Autowired AesCryptoService crypto;
    @Autowired Clock clock;
    @Autowired Environment environment;

    // BrokerRouter(@Primary, 6개 포트 구현) 하나를 spy — 접수·취소·체결·현재가만 stub하고 나머지는 실제 라우팅
    @MockitoSpyBean(name = "brokerRouter") ExecutionPort broker;
    @MockitoBean MarketDataClient marketData;
    @MockitoSpyBean MarketCalendarPort calendar; // 어댑터가 휴장일 저장 포트도 구현해 mock 대체 불가
    @MockitoBean TradingUserProfilePort userProfilePort;
    @MockitoBean TradingErrorReporter errors;
    @MockitoBean HeartbeatAdapter heartbeat;

    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final UUID strategyId = UUID.randomUUID();
    private final UUID cycleId = UUID.randomUUID();
    private LocalDate today;

    @BeforeEach
    void setUp() {
        today = LocalDate.now(clock);
        doReturn(true).when(calendar).isMarketOpen(any());
        doReturn(true).when(calendar).isUsSessionOpen(any());
        doAnswer(inv -> inv.<LocalDate>getArgument(0).minusDays(1)).when(calendar).usSessionDateOf(any());
        doAnswer(inv -> inv.<LocalDate>getArgument(0).plusDays(1)).when(calendar).kstTradeDateOf(any());

        when(marketData.closesBefore(anyCollection(), any())).thenAnswer(inv -> each(inv.getArgument(0), _ -> PREV_CLOSE));
        when(marketData.closesOn(anyCollection(), any())).thenAnswer(inv -> each(inv.getArgument(0), _ -> PREV_CLOSE));
        when(marketData.latestCloses(anyCollection())).thenAnswer(inv -> each(inv.getArgument(0), _ -> PREV_CLOSE));
        when(marketData.requireConfirmedClose(any(), any())).thenReturn(CLOSE);
        // 분할 검사 — 어제 세션의 원주가와 조정가가 같다(분할 없음)
        when(marketData.probeSplits(anyCollection(), any())).thenAnswer(inv -> {
            TreeMap<LocalDate, BigDecimal> closes = new TreeMap<>(Map.of(inv.<LocalDate>getArgument(1).minusDays(1), PREV_CLOSE));
            return inv.<Collection<StrategyTicker>>getArgument(0).stream().collect(Collectors.toMap(t -> t, _ -> new SplitProbe(closes, closes)));
        });
        when(marketData.confirmedBars(anyCollection(), any())).thenAnswer(inv ->
                each(inv.getArgument(0), _ -> new BrokerCandle(today, CLOSE, CLOSE, CLOSE, CLOSE, 1000)));

        doAnswer(inv -> each(inv.getArgument(1), _ -> CURRENT)).when((BrokerPricePort) broker).currentPrices(any(), anyCollection());
        doAnswer(inv -> new OrderResult("EXT-" + inv.<OrderInstruction>getArgument(0).clientOrderId()))
                .when((BrokerOrderCorrectionPort) broker).place(any(), any());
        doReturn(CancelOutcome.ALREADY_CANCELED).when((BrokerOrderCorrectionPort) broker).cancel(any(), any());
        doAnswer(inv -> fullFills(inv.getArgument(0), inv.getArgument(2), inv.getArgument(3))).when(broker).getExecutions(any(), any(), any(), any());

        TradingUserProfile profile = new TradingUserProfile(userId, Map.of());
        when(userProfilePort.findActiveUserIds()).thenReturn(List.of(userId));
        when(userProfilePort.findAllActive()).thenReturn(List.of(profile));
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));
        when(userProfilePort.findAllByUserIds(any())).thenReturn(Map.of(userId, profile));

        clearSharedRows();
        batchRunStore.recordPhase(TradingBatchJob.OPEN, today, TradingBatchPhase.DONE); // 개장은 끝난 날 — 마감만 본다
        seedInfinite();
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM trading.trading_batch_report WHERE strategy_id = ?", strategyId);
        jdbc.update("DELETE FROM public.event_publication WHERE serialized_event LIKE ? OR serialized_event LIKE ?", "%" + accountId + "%", "%" + userId + "%");
        jdbc.update("DELETE FROM trading.accounts WHERE id = ?", accountId); // 전략·버전·사이클·포지션·주문은 FK CASCADE
        clearSharedRows();
    }

    // 오늘·내일 체크포인트와 매매 락은 전략과 무관한 공용 행이다
    private void clearSharedRows() {
        jdbc.update("DELETE FROM trading.trading_batch_run WHERE trade_date IN (?, ?)", today, today.plusDays(1));
        jdbc.update("DELETE FROM " + LOCK_TABLE + " WHERE name IN ('trading-open', 'trading-close', ?)", REPORT_LOCK);
    }

    @Test
    void 리포트_시각_전_재기동이면_예약만_다시_걸고_발화하면_한_번만_반영한다() throws Exception {
        placeInFirstProcess();
        Process second = new Process();

        second.scheduler.recover();

        assertThat(phase()).isEqualTo(TradingBatchPhase.PLACED);
        assertThat(positionCount()).isEqualTo(1); // 시드만
        assertThat(alerts()).isEmpty();           // 끊긴 것이 없다
        Runnable report = second.bookedAt(closeAt().plus(Duration.ofMinutes(20)));

        marketClosedAgo(Duration.ofMinutes(20)); // 리포트 시각이 됐다
        report.run();
        assertReportedOnce();
        report.run(); // 다시 발화해도 반영은 한 번이다

        assertReportedOnce();
        assertThat(alerts()).isEmpty();
    }

    // 성공한 개장도 락을 바로 풀어 곧바로 다시 돌 수 있다 — 같은 거래일을 다시 접수해도 증권사에는 새 주문이 가지 않는다
    @Test
    void 개장_접수가_끝난_뒤_바로_다시_돌려도_주문을_다시_내지_않는다() throws Exception {
        LocalDate tomorrow = today.plusDays(1); // 개장 창은 거래일 04:30 KST에 닫혀, 언제 돌려도 열려 있는 내일 거래일을 쓴다
        Instant closeAt = clock.instant().plus(Duration.ofHours(5));
        sessionOn(tomorrow, closeAt);
        TradingBatchScheduler scheduler = new Process().scheduler;

        scheduler.runOpenNow();
        int orders = orderCount("PLACED");
        assertThat(orders).isPositive();
        batchRunStore.recordPhase(TradingBatchJob.OPEN, tomorrow, TradingBatchPhase.PLACING); // 다시 돌았는지 보이게 되돌린다
        scheduler.runOpenNow();

        assertThat(batchRunStore.findPhase(TradingBatchJob.OPEN, tomorrow)).contains(TradingBatchPhase.DONE); // 락에 막히지 않고 끝까지 돌았다
        assertThat(orderCount(null)).isEqualTo(orders);
        verify((BrokerOrderCorrectionPort) broker, times(orders)).place(any(), any());
    }

    @Test
    void 리포트_시각_뒤_재기동이면_죽은_프로세스의_락을_인수해_바로_리포트한다() throws Exception {
        placeInFirstProcess();
        // 이전 프로세스가 리포트 도중 죽어 리포트 락이 남은 상태
        new SchedulerLockService(jdbc).tryRun(REPORT_LOCK, Duration.ofMinutes(30), () -> {});
        marketClosedAgo(Duration.ofMinutes(25));

        new Process().scheduler.recover();

        assertReportedOnce();
        assertThat(alerts()).containsExactly("[재개] trading-close 접수 완료 이후 중단 — 리포트 재개 (거래일 " + today + ")");

        new Process().scheduler.recover(); // 다시 재기동해도 할 일이 없다
        assertReportedOnce();
        assertThat(alerts()).hasSize(1);
    }

    // 접수까지 끝낸 첫 프로세스 — 접수 락은 끝나면 바로 풀린다
    private void placeInFirstProcess() throws InterruptedException {
        marketClosedAgo(Duration.ofMinutes(-15)); // 마감 15분 전 = 수동·자동 접수 창 안

        new Process().scheduler.runCloseNow();

        assertThat(phase()).isEqualTo(TradingBatchPhase.PLACED);
        assertThat(orderCount("PLACED")).isPositive().isEqualTo(orderCount(null));
        assertThat(jdbc.queryForObject("SELECT lock_until <= now() FROM " + LOCK_TABLE + " WHERE name = 'trading-close'", Boolean.class)).isTrue();
        verify((BrokerOrderCorrectionPort) broker, times(orderCount(null))).place(any(), any());
    }

    // 주문은 첫 프로세스가 낸 것뿐이고, 체결은 원장에 한 번만 반영된다
    private void assertReportedOnce() {
        assertThat(phase()).isEqualTo(TradingBatchPhase.DONE);
        assertThat(positionCount()).isEqualTo(2); // 시드 + 리포트 스냅샷
        assertThat(batchRunStore.isReported(today, strategyId)).isTrue();
        assertThat(orderCount("FILLED")).isEqualTo(orderCount(null));
        verify((BrokerOrderCorrectionPort) broker, times(orderCount(null))).place(any(), any());
        assertThat(jdbc.queryForObject("SELECT lock_until <= now() FROM " + LOCK_TABLE + " WHERE name = ?", Boolean.class, REPORT_LOCK)).isTrue();
    }

    // 프로세스 하나 — 메모리 예약과 락 소유자 id가 프로세스마다 다르다. 예약은 실행하지 않고 잡아 둔다
    private final class Process {
        final TaskScheduler taskScheduler = mock(TaskScheduler.class);
        final TradingBatchScheduler scheduler = new TradingBatchScheduler(tradingService, strategyStore, userProfilePort,
                new SchedulerLockService(jdbc), contextFactory, jobRunner, heartbeat, errors, clock, calendar, batchRunStore,
                taskScheduler, new TradingBatchSerialExecutor(), environment);

        Process() {
            doReturn(mock(ScheduledFuture.class)).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        }

        Runnable bookedAt(Instant at) {
            ArgumentCaptor<Runnable> task = ArgumentCaptor.forClass(Runnable.class);
            verify(taskScheduler).schedule(task.capture(), eq(at));
            return task.getValue();
        }
    }

    // 실제 시계를 그대로 두고 오늘 세션의 마감 시각을 옮긴다(음수면 아직 마감 전). 다른 날은 휴장
    private void marketClosedAgo(Duration ago) {
        sessionOn(today, clock.instant().minus(ago));
    }

    private void sessionOn(LocalDate tradeDate, Instant closeAt) {
        // 지난 날은 모두 개장일이다 — 분할 검사가 최근 세션을 센다
        doAnswer(inv -> tradeDate.equals(inv.getArgument(0)) || inv.<LocalDate>getArgument(0).isBefore(today)
                ? Optional.of(new MarketSessionTimes(closeAt.minus(Duration.ofMinutes(390)), closeAt))
                : Optional.empty()).when(calendar).findSession(any());
    }

    private Instant closeAt() {
        return calendar.findSession(today).orElseThrow().closeAt();
    }

    private TradingBatchPhase phase() {
        return batchRunStore.findPhase(TradingBatchJob.CLOSE, today).orElse(null);
    }

    private int positionCount() {
        return jdbc.queryForObject("SELECT count(*) FROM trading.cycle_position WHERE strategy_cycle_id = ?", Integer.class, cycleId);
    }

    private int orderCount(String status) {
        return jdbc.queryForObject("SELECT count(*) FROM trading.orders WHERE strategy_cycle_id = ? AND (?::varchar IS NULL OR status = ?)",
                Integer.class, cycleId, status, status);
    }

    private List<String> alerts() {
        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(errors, atLeast(0)).reportError(captor.capture());
        return captor.getAllValues().stream().map(Throwable::getMessage).toList();
    }

    private static <T> Map<StrategyTicker, T> each(Collection<StrategyTicker> tickers, Function<StrategyTicker, T> value) {
        return tickers.stream().distinct().collect(Collectors.toMap(Function.identity(), value));
    }

    // 당일 접수 주문 전량을 주문가에 체결시킨다
    private List<Execution> fullFills(LocalDate date, StrategyTicker ticker, BrokerAccountRef ref) {
        return jdbc.query("SELECT external_order_id, direction, price, quantity FROM trading.orders "
                        + "WHERE account_id = ? AND ticker = ? AND trade_date = ? AND external_order_id IS NOT NULL",
                (rs, _) -> {
                    int quantity = rs.getBigDecimal(4).intValueExact();
                    return new Execution(date, ticker, OrderDirection.valueOf(rs.getString(2)), quantity, rs.getBigDecimal(3),
                            rs.getBigDecimal(3).multiply(BigDecimal.valueOf(quantity)), rs.getString(1));
                }, ref.id(), ticker.name(), date);
    }

    // 무한매수 SOXL — 보유 100주 @19.50, 예수금 8,000 → 매수·매도 LOC가 함께 나온다
    private void seedInfinite() {
        UUID versionId = UUID.randomUUID();
        UUID positionId = UUID.randomUUID();
        Timestamp created = Timestamp.from(clock.instant().minus(Duration.ofDays(30)));
        BigDecimal startAmount = new BigDecimal("10000");
        jdbc.update("INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key) "
                        + "VALUES (?, ?, '재기동IT', 'TOSS', ?, '01', ?, ?)",
                accountId, userId, crypto.encrypt("74420614-01"), crypto.encrypt("key"), crypto.encrypt("secret"));
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_auto_start, cycle_reinvest_percent, created_at) "
                + "VALUES (?, ?, 'INFINITE', 'SOXL', 'ACTIVE', true, 0, ?)", strategyId, accountId, created);
        jdbc.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, 1, ?)", versionId, strategyId, created);
        jdbc.update("UPDATE trading.strategy_version SET division_count = 20 WHERE id = ?", versionId);
        jdbc.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                cycleId, strategyId, versionId, startAmount, startAmount, today.minusDays(30), created);
        jdbc.update("INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, closing_price, avg_price, holdings, created_at) VALUES (?, ?, 8000, ?, 19.50, 100, ?)",
                positionId, cycleId, PREV_CLOSE, Timestamp.from(clock.instant().minus(Duration.ofHours(1))));
        jdbc.update("UPDATE trading.cycle_position SET reverse_mode = false WHERE id = ?", positionId);
    }
}
