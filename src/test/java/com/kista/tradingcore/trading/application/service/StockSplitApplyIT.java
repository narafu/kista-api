package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.crypto.AesCryptoService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.CorporateSplit;
import com.kista.tradingcore.broker.domain.model.SplitProbe;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.model.ApplySplitCommand;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.ConfirmSplitCommand;
import com.kista.tradingcore.trading.domain.model.InjectCapitalCommand;
import com.kista.tradingcore.trading.domain.model.RegisterSplitCommand;
import com.kista.tradingcore.trading.domain.model.SplitApplicationView;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import com.kista.tradingcore.trading.domain.model.SplitValues;
import com.kista.tradingcore.trading.domain.model.StockSplit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// 분할 환산의 잠금·원자성과 되돌리기 SQL을 실 DB로 본다. 시세는 mock, 계좌는 MOCK이라 외부 호출이 없다
@Tag("integration")
@SpringBootTest(properties = "spring.data.redis.url=redis://localhost:6379")
@Import(com.kista.tradingcore.support.MockErrorReportConfig.class) // 관리자 텔레그램 대체
@com.kista.tradingcore.support.MockTradingBatchScheduler
@DirtiesContext // spy 컨텍스트 — 다른 테스트에 재사용되지 않게 폐기
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB 커밋
class StockSplitApplyIT {

    private static final UUID ADMIN = UUID.randomUUID();
    private static final SplitRatio ONE_TO_TWO = new SplitRatio(BigDecimal.ONE, BigDecimal.TWO);
    private static final SplitValues BEFORE = values("117", "100.01", "110.00");
    private static final SplitValues AFTER = values("234", "50.01", "55.00");
    private static final Path UNDO_SQL = Path.of("src/test/resources/sql/stock-split-undo.sql");

    @Autowired StockSplitService service;
    @Autowired StockSplitDetector detector;
    @Autowired CapitalLedgerService capitalLedgerService;
    @Autowired VrCycleRolloverService vrCycleRolloverService;
    @Autowired CyclePositionPersistor positionPersistor;
    @Autowired SplitGuard splitGuard;
    @Autowired StrategyStore strategyStore;
    @Autowired StrategyCycleStore strategyCycleStore;
    @Autowired CyclePositionStore cyclePositionStore;
    @Autowired TradingBatchRunStore batchRunStore;
    @Autowired AccountPort accountPort;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired JdbcTemplate jdbc;
    @Autowired AesCryptoService crypto;
    @MockitoBean MarketDataClient marketData;            // 공용 시세
    @MockitoBean TradingUserProfilePort userProfilePort; // api.user 사용자 조회 대체
    @MockitoSpyBean MarketCalendarPort calendar;         // 새 DB에는 시장 세션이 없다 — 평일마다 연다

    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final UUID strategyId = UUID.randomUUID();
    private final UUID versionId = UUID.randomUUID();
    private final UUID cycleId = UUID.randomUUID();
    private final UUID positionId = UUID.randomUUID();
    private final UUID splitId = UUID.randomUUID();
    // 3~4주 전 수요일
    private final LocalDate exDate = LocalDate.now(TimeZones.NY).minusWeeks(3).with(TemporalAdjusters.previousOrSame(DayOfWeek.WEDNESDAY));

    @BeforeEach
    void setUp() {
        MarketCalendarPort weekdays = SplitTimesTest.calendar(Set.of(), Map.of());
        doAnswer(inv -> weekdays.findSession(inv.getArgument(0))).when(calendar).findSession(any());
        doAnswer(inv -> weekdays.isMarketOpen(inv.getArgument(0))).when(calendar).isMarketOpen(any());
        doAnswer(inv -> inv.<LocalDate>getArgument(0).minusDays(1)).when(calendar).usSessionDateOf(any());
        doAnswer(inv -> inv.<LocalDate>getArgument(0).plusDays(1)).when(calendar).kstTradeDateOf(any());
        doAnswer(_ -> false).when(calendar).isCalendarMissing(any());

        // 60일 전에 만든 PRIVACY 전략 — 예수금 500, 117주
        jdbc.update("INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key) VALUES (?, ?, '분할반영IT', 'MOCK', ?, '01', ?, ?)",
                accountId, userId, crypto.encrypt("12345678-01"), crypto.encrypt("key"), crypto.encrypt("secret"));
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_auto_start, created_at) VALUES (?, ?, 'PRIVACY', 'TQQQ', 'ACTIVE', false, now() - interval '60 days')",
                strategyId, accountId);
        jdbc.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, 1, now() - interval '60 days')", versionId, strategyId);
        jdbc.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) VALUES (?, ?, ?, 10000.00, 10000.00, ?, now() - interval '60 days')",
                cycleId, strategyId, versionId, LocalDate.now(TimeZones.KST).minusDays(60));
        jdbc.update("INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, closing_price, avg_price, holdings, created_at) VALUES (?, ?, 500.00, 110.00, 100.01, 117, now() - interval '59 days')",
                positionId, cycleId);
        jdbc.update("INSERT INTO trading_ref.stock_split (id, ticker, ex_date, from_quantity, to_quantity, source, status) VALUES (?, 'TQQQ', ?, 1, 2, 'ADMIN', 'DETECTED')",
                splitId, exDate);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM trading.trading_batch_report WHERE strategy_id = ?", strategyId);
        jdbc.update("DELETE FROM trading.accounts WHERE id = ?", accountId); // 전략·사이클·포지션·주문·반영 기록은 ON DELETE CASCADE
        jdbc.update("DELETE FROM trading_ref.stock_split WHERE ticker IN ('TQQQ', 'UPRO')");
        jdbc.update("DELETE FROM public.event_publication WHERE serialized_event LIKE ?", "%" + userId + "%");
    }

    private static SplitValues values(String holdings, String avgPrice, String closingPrice) {
        return new SplitValues(new BigDecimal(holdings), new BigDecimal(avgPrice), new BigDecimal(closingPrice));
    }

    // closing: 화면이 본, 리포트 없이 닫을 거래일
    private SplitApplicationView apply(String cash, String reason, LocalDate... closing) {
        return service.apply(ADMIN, splitId, new ApplySplitCommand(strategyId, BEFORE, List.of(closing), AFTER.holdings(), AFTER.avgPrice(), AFTER.closingPrice(),
                cash == null ? null : new BigDecimal(cash), reason));
    }

    private void inject() {
        capitalLedgerService.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("100.00"), null, null), null);
    }

    private int positions() {
        return jdbc.queryForObject("SELECT count(*) FROM trading.cycle_position p JOIN trading.strategy_cycle c ON c.id = p.strategy_cycle_id WHERE c.strategy_id = ?",
                Integer.class, strategyId);
    }

    // 최신 원장 — "예수금 보유 평단 종가"
    private String latest() {
        return jdbc.queryForObject("SELECT concat_ws(' ', p.deposit, trim_scale(p.holdings), p.avg_price, p.closing_price) FROM trading.cycle_position p "
                + "JOIN trading.strategy_cycle c ON c.id = p.strategy_cycle_id WHERE c.strategy_id = ? ORDER BY p.created_at DESC, p.id DESC LIMIT 1", String.class, strategyId);
    }

    private Map<String, Object> application() {
        return jdbc.queryForMap("SELECT * FROM trading.strategy_split_application WHERE strategy_id = ? AND stock_split_id = ?", strategyId, splitId);
    }

    private void awaitRowWaiters(ExecutorService pool, int expected) throws Exception {
        Instant deadline = Instant.now().plusSeconds(10);
        int waiting = 0;
        while (waiting != expected && Instant.now().isBefore(deadline)) {
            // pg_stat_activity는 트랜잭션 안에서 고정되므로 다른 스레드에서 읽는다
            waiting = pool.submit(() -> jdbc.queryForObject(
                    "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'", Integer.class)).get();
            Thread.sleep(50);
        }
        assertThat(waiting).isEqualTo(expected);
    }

    // 끝나면 null, 예외면 그 메시지
    private static String outcome(Future<?> future) throws Exception {
        try {
            future.get(20, TimeUnit.SECONDS);
            return null;
        } catch (ExecutionException e) {
            assertThat(e.getCause()).isInstanceOf(IllegalStateException.class);
            return e.getCause().getMessage();
        }
    }

    @Test
    void 동시에_두_번_반영해도_원장_행은_하나다() throws Exception {
        service.applications(splitId);
        List<Future<?>> running = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(3)) {
            transactionTemplate.executeWithoutResult(_ -> {
                strategyCycleStore.lockForUpdate(cycleId); // 앞선 반영은 사이클에서, 뒤 반영은 분할 행에서 기다린다
                running.add(pool.submit(() -> apply(null, null)));
                running.add(pool.submit(() -> apply(null, null)));
                try {
                    awaitRowWaiters(pool, 2);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            List<String> outcomes = new ArrayList<>();
            for (Future<?> f : running) outcomes.add(outcome(f));
            assertThat(outcomes).containsExactlyInAnyOrder(null, "이미 반영한 전략입니다.");
        }
        assertThat(positions()).isEqualTo(2);
        assertThat(latest()).isEqualTo("500.00 234 50.01 55.00");
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void 반영과_투자금_추가가_겹쳐도_둘_중_하나만_먼저_끝난다(boolean applyFirst) throws Exception {
        service.applications(splitId);
        List<Future<?>> running = new ArrayList<>();
        Runnable apply = () -> apply(null, null);
        Runnable inject = this::inject;
        try (ExecutorService pool = Executors.newFixedThreadPool(3)) {
            transactionTemplate.executeWithoutResult(_ -> {
                strategyCycleStore.lockForUpdate(cycleId);
                try {
                    running.add(pool.submit(applyFirst ? apply : inject));
                    awaitRowWaiters(pool, 1);
                    running.add(pool.submit(applyFirst ? inject : apply));
                    awaitRowWaiters(pool, 2);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            assertThat(outcome(running.get(applyFirst ? 0 : 1))).isNull();
            String injected = outcome(running.get(applyFirst ? 1 : 0));
            // 먼저 들어온 투자금 추가는 대기 중이라 거절되고, 나중이면 환산한 행에 더해진다
            assertThat(injected).isIn(null, "주식분할 반영이 끝나지 않아 처리할 수 없습니다.");
            assertThat(latest()).isEqualTo((injected == null ? "600.00" : "500.00") + " 234 50.01 55.00");
        }
        assertThat(positions()).isEqualTo(2);
    }

    // 판정에 쓰는 값은 잠금을 기다린 뒤에 읽는다 — 기다리는 동안 커밋된 변경을 옛 값으로 덮지 않는다
    @ParameterizedTest
    @ValueSource(strings = {"원장 변경", "분할 해제"})
    void 잠금을_기다리는_동안_바뀐_값으로_다시_판정한다(String change) throws Exception {
        service.applications(splitId);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> applying = transactionTemplate.execute(_ -> {
                if (change.equals("원장 변경")) strategyCycleStore.lockForUpdate(cycleId);
                else service.dismiss(ADMIN, splitId);
                Future<?> f = pool.submit(() -> apply(null, "확인함"));
                try {
                    awaitRowWaiters(pool, 1);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                if (change.equals("원장 변경")) jdbc.update("UPDATE trading.cycle_position SET holdings = 120 WHERE id = ?", positionId);
                return f;
            });
            assertThat(outcome(applying)).isEqualTo(change.equals("원장 변경") ? "그 사이 원장이 바뀌어 반영하지 않았습니다."
                    : "해제한 분할입니다. 실제 분할이면 다시 확정해야 합니다.");
        }
        assertThat(positions()).isEqualTo(1);
        assertThat(application()).containsEntry("status", "PENDING");
    }

    // 공시 점검이 옛 행을 읽은 뒤 관리자가 먼저 확정하거나 반영한 경우 — 잠금을 기다린 뒤 다시 읽어 덮어쓰지 않는다
    @ParameterizedTest
    @ValueSource(strings = {"확정", "반영"})
    void 공시_점검은_먼저_커밋된_확정과_반영을_덮어쓰지_않는다(String admin) throws Exception {
        jdbc.update("UPDATE trading_ref.stock_split SET source = 'CORPORATE_ACTION', external_id = 'ca-1' WHERE id = ?", splitId);
        LocalDate announced = exDate.minusDays(1); // 등록 값과 날짜도 비율도 다르다
        when(marketData.corporateSplits(anyCollection(), any(), any()))
                .thenReturn(List.of(new CorporateSplit("ca-1", StrategyTicker.TQQQ, announced, BigDecimal.ONE, new BigDecimal("3"))));
        service.applications(splitId);
        LocalDate today = LocalDate.now(TimeZones.KST);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> detecting = transactionTemplate.execute(_ -> {
                if (admin.equals("확정")) service.confirm(ADMIN, splitId, new ConfirmSplitCommand(exDate, ONE_TO_TWO));
                else apply(null, null);
                Future<?> f = pool.submit(() -> detector.detect(today));
                try {
                    awaitRowWaiters(pool, 1);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                return f;
            });
            assertThat(outcome(detecting)).isNull();
        }
        assertThat(jdbc.queryForMap("SELECT ex_date, trim_scale(to_quantity)::text AS ratio_to, source FROM trading_ref.stock_split WHERE ticker = 'TQQQ'"))
                .containsEntry("ex_date", java.sql.Date.valueOf(exDate)).containsEntry("ratio_to", "2")
                .containsEntry("source", admin.equals("확정") ? "ADMIN" : "CORPORATE_ACTION");
        assertThat(application()).containsEntry("status", admin.equals("확정") ? "PENDING" : "APPLIED");
    }

    // 발효해 막고 있는 가격 감지 분할을 미래 공시로 옮기면 대기 기록이 사라진다
    @Test
    void 발효한_가격_감지_분할은_미래_공시가_나와도_대기_기록이_남는다() {
        jdbc.update("UPDATE trading_ref.stock_split SET source = 'PRICE_CHECK', from_quantity = NULL, to_quantity = NULL, ex_date = ? WHERE id = ?",
                weekday(LocalDate.now(TimeZones.NY).minusDays(2)), splitId);
        service.applications(splitId);
        when(marketData.corporateSplits(anyCollection(), any(), any())).thenReturn(List.of(new CorporateSplit("ca-1", StrategyTicker.TQQQ,
                weekday(LocalDate.now(TimeZones.NY).plusDays(5)), BigDecimal.ONE, BigDecimal.TWO)));

        detector.detect(LocalDate.now(TimeZones.KST));

        assertThat(jdbc.queryForList("SELECT source FROM trading_ref.stock_split WHERE ticker = 'TQQQ'", String.class)).containsExactly("PRICE_CHECK");
        assertThat(application()).containsEntry("status", "PENDING");
    }

    // 주말이면 앞 금요일
    private static LocalDate weekday(LocalDate date) {
        return switch (date.getDayOfWeek()) {
            case SATURDAY -> date.minusDays(1);
            case SUNDAY -> date.minusDays(2);
            default -> date;
        };
    }

    // 원장 편집은 사이클을 쥔 채 대기 기록을 INSERT해 분할 행에 FK 공유 잠금을 건다 — 분할을 쥐고 사이클을 기다리는 반영과 교착하면 안 된다
    @Test
    void 편집_경로가_대기_기록을_만드는_동안_반영과_교착하지_않는다() throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> applying = transactionTemplate.execute(_ -> {
                strategyCycleStore.lockForUpdate(cycleId);
                Future<?> f = pool.submit(() -> apply(null, null));
                try {
                    awaitRowWaiters(pool, 1); // 반영이 분할 행을 쥐고 사이클을 기다린다
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                jdbc.execute("SET LOCAL lock_timeout = '3s'");
                assertThat(splitGuard.pendingIds(StrategyTicker.TQQQ, List.of(strategyId))).containsExactly(strategyId);
                return f;
            });
            assertThat(outcome(applying)).isNull(); // 잠근 뒤에 읽으므로 방금 커밋한 기록도 본다
        }
        assertThat(latest()).isEqualTo("500.00 234 50.01 55.00");
    }

    // 잔고를 읽어 둔 분할 전날 리포트가 그날을 닫은 환산보다 늦게 저장되는 경우
    @Test
    void 환산이_닫은_날의_리포트는_원장을_쓰지_못한다() throws Exception {
        LocalDate oldDay = exDate;
        BatchContext ctx = context();
        CyclePosition read = cyclePositionStore.findLatestOne(cycleId).orElseThrow();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> report = transactionTemplate.execute(_ -> {
                strategyCycleStore.lockForUpdate(cycleId);
                Future<?> f = pool.submit(() -> positionPersistor.saveCyclePosition(oldDay, new AccountBalance(120, new BigDecimal("100.00"), BigDecimal.TEN), ctx, BigDecimal.TEN, null, read));
                try {
                    awaitRowWaiters(pool, 1);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                batchRunStore.markClosedBySplit(oldDay, strategyId, Instant.now());
                return f;
            });
            assertThat(outcome(report)).isEqualTo("이미 리포트를 끝낸 거래일이라 원장을 쓰지 않았습니다.");
        }
        assertThat(positions()).isEqualTo(1);
    }

    // 잔고를 읽은 뒤 환산이 끼어들었는데 그날 마커가 없는 경우 — 분할을 늦게 등록한 분할일 이후 거래일, 주문이 없어 닫을 날에 들지 않는 정지한 VR의 분할 전 거래일
    @ParameterizedTest
    @ValueSource(strings = {"분할일 이후", "정지한 VR의 분할 전"})
    void 잔고를_읽은_뒤_환산했으면_마커가_없어도_리포트가_원장을_덮지_못한다(String when) throws Exception {
        boolean afterSplit = when.equals("분할일 이후");
        LocalDate day = afterSplit ? exDate.plusDays(2) : exDate;
        if (!afterSplit) givenVr();
        BatchContext ctx = context(); // 정지하기 전에 시작한 리포트
        CyclePosition read = cyclePositionStore.findLatestOne(cycleId).orElseThrow();
        if (!afterSplit) jdbc.update("UPDATE trading.strategy SET status = 'PAUSED' WHERE id = ?", strategyId);
        service.applications(splitId);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> report = transactionTemplate.execute(_ -> {
                assertThat(apply(null, null).closedTradeDates()).isEmpty();
                Future<?> f = pool.submit(() -> positionPersistor.saveCyclePosition(day, new AccountBalance(120, new BigDecimal("100.00"), BigDecimal.TEN), ctx, BigDecimal.TEN, null, read));
                try {
                    awaitRowWaiters(pool, 1);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
                return f;
            });
            assertThat(outcome(report)).isEqualTo(afterSplit ? "리포트하는 사이 원장이 바뀌어 쓰지 않았습니다. 다시 리포트해야 합니다."
                    : "분할 전 거래일인데 원장이 이미 분할 뒤 기준이라 쓰지 않았습니다.");
        }
        assertThat(positions()).isEqualTo(2);
        assertThat(latest()).isEqualTo("500.00 234 50.01 55.00");
        assertThat(batchRunStore.isReported(day, strategyId)).isFalse();

        // 재시도는 환산한 행을 읽어 다시 계산한다 — 분할 전 거래일은 그 행을 읽었어도 쓰지 못한다
        CyclePosition reread = cyclePositionStore.findLatestOne(cycleId).orElseThrow();
        Runnable retry = () -> positionPersistor.saveCyclePosition(day, reread.toBalance(), ctx, new BigDecimal("56.00"), null, reread);
        if (afterSplit) {
            retry.run();
            assertThat(latest()).isEqualTo("500.00 234 50.01 56.00");
        } else {
            assertThatThrownBy(retry::run).hasMessage("분할 전 거래일인데 원장이 이미 분할 뒤 기준이라 쓰지 않았습니다.");
            assertThat(positions()).isEqualTo(2);
        }
    }

    // 추가·인출은 행을 제자리에서 고친다 — 평소에는 리포트 창이 막고, 그 검사를 먼저 지난 변경도 리포트가 덮지 않는다
    @Test
    void 잔고를_읽은_뒤_같은_행이_바뀌었으면_리포트가_덮지_않는다() {
        BatchContext ctx = context();
        CyclePosition read = cyclePositionStore.findLatestOne(cycleId).orElseThrow();
        jdbc.update("UPDATE trading.cycle_position SET deposit = 600 WHERE id = ?", positionId);

        assertThatThrownBy(() -> positionPersistor.saveCyclePosition(LocalDate.now(TimeZones.KST), read.toBalance(), ctx, BigDecimal.TEN, null, read))
                .hasMessage("리포트하는 사이 원장이 바뀌어 쓰지 않았습니다. 다시 리포트해야 합니다.");

        assertThat(latest()).isEqualTo("600.00 117 100.01 110.00");
    }

    // 분할을 늦게 등록한 동안 제자리에서 바꾼 수량은 행 시각에 남지 않는다
    @Test
    void 발효_뒤_주식을_추가했으면_계산값을_주지_않는다() {
        jdbc.update("DELETE FROM trading_ref.stock_split WHERE id = ?", splitId);
        capitalLedgerService.inject(strategyId, userId, new InjectCapitalCommand(null, 10, new BigDecimal("55.00")), null);
        jdbc.update("INSERT INTO trading_ref.stock_split (id, ticker, ex_date, from_quantity, to_quantity, source, status) VALUES (?, 'TQQQ', ?, 1, 2, 'ADMIN', 'DETECTED')",
                splitId, exDate);

        SplitApplicationView view = service.applications(splitId).getFirst();

        assertThat(view.before().holdings()).isEqualByComparingTo("127");
        assertThat(view.computed()).isNull();
        assertThat(view.reasonRequiredMessage()).contains("분할 발효 뒤에 주식을 추가하거나 인출");
    }

    // 2주 주기가 지난 VR
    private void givenVr() {
        jdbc.update("UPDATE trading.strategy SET type = 'VR' WHERE id = ?", strategyId);
        jdbc.update("UPDATE trading.strategy_version SET interval_weeks = 2, band_width = 15.00, recurring_amount = 0, initial_gradient = 10, g_grace_weeks = 0, "
                + "g_step_weeks = 0, g_max = 10, initial_pool_limit_rate = 0.50, p_grace_weeks = 0, p_step_weeks = 0, pool_limit_floor = 0.10 WHERE id = ?", versionId);
        jdbc.update("UPDATE trading.strategy_cycle SET vr_value = 12000, vr_gradient = 10, vr_pool_limit_rate = 0.50 WHERE id = ?", cycleId);
    }

    private BatchContext context() {
        return new BatchContext(strategyStore.findByIdOrThrow(strategyId), strategyCycleStore.requireLatestByStrategyId(strategyId),
                TradingFixtures.tradingAccount(accountId, userId), TradingFixtures.tradingUserProfile(userId));
    }

    @Test
    void 환산_뒤_VR_주기_갱신을_해도_PENDING이_다시_생기지_않는다() {
        givenVr();
        when(marketData.requireConfirmedClose(any(), any())).thenReturn(new BigDecimal("55.00"));
        service.applications(splitId);
        apply(null, null);

        vrCycleRolloverService.rollIfDue(context(), new BigDecimal("55.00"), LocalDate.now(TimeZones.KST));

        assertThat(strategyCycleStore.requireLatestByStrategyId(strategyId).id()).isNotEqualTo(cycleId); // 새 사이클이 열렸다
        assertThat(splitGuard.pendingIds(StrategyTicker.TQQQ, List.of(strategyId))).isEmpty();
        assertThat(application()).containsEntry("status", "APPLIED");
        assertThat(latest()).isEqualTo("500.00 234 50.01 55.00");
    }

    // ── 되돌리기 SQL ──

    private void undo() {
        try {
            jdbc.execute(Files.readString(UNDO_SQL, StandardCharsets.UTF_8)
                    .replace("<STRATEGY_ID>'", strategyId + "'").replace("<SPLIT_ID>'", splitId + "'"));
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"없음", "반영할 때 함께", "나중에 따로"})
    void 문서의_되돌리기_절차를_실행하면_환산_전으로_돌아간다(String cash) {
        // 분할 전 거래일의 결과 불명 주문 — 반영하면서 그날을 닫는다. 앞선 마커는 그대로 남아야 한다
        LocalDate oldDay = exDate.minusDays(1);
        batchRunStore.markReported(oldDay.minusDays(5), strategyId);
        jdbc.update("INSERT INTO trading.orders (account_id, strategy_cycle_id, trade_date, ticker, order_type, timing, direction, order_leg, price, quantity, status) "
                + "VALUES (?, ?, ?, 'TQQQ', 'LOC', 'AT_CLOSE', 'BUY', 'PRIVACY_BUY_01', 100.00, 1, 'SUBMITTING')", accountId, cycleId, oldDay);
        service.applications(splitId);
        assertThatThrownBy(() -> apply(null, null, oldDay)).isInstanceOf(IllegalStateException.class).hasMessageContaining(oldDay.toString());

        SplitApplicationView view = apply(cash.equals("반영할 때 함께") ? "12.34" : null, "증권사 화면에서 확인함", oldDay);
        if (cash.equals("나중에 따로")) service.recordCashInLieu(ADMIN, splitId, strategyId, new BigDecimal("12.34"));
        assertThat(view.closedTradeDates()).containsExactly(oldDay);
        assertThat(batchRunStore.isReported(oldDay, strategyId)).isTrue();
        assertThat(latest()).isEqualTo((cash.equals("없음") ? "500.00" : "512.34") + " 234 50.01 55.00");
        assertThat(splitGuard.pendingIds(StrategyTicker.TQQQ, List.of(strategyId))).isEmpty();

        undo();

        assertThat(jdbc.queryForList("SELECT id FROM trading.cycle_position WHERE strategy_cycle_id = ?", UUID.class, cycleId)).containsExactly(positionId);
        assertThat(application()).containsEntry("status", "PENDING").extractingByKeys("cycle_position_id", "cash_in_lieu", "before_holdings", "before_avg_price",
                "before_closing_price", "applied_holdings", "applied_avg_price", "applied_closing_price", "applied_by", "applied_at").containsOnlyNulls();
        assertThat(batchRunStore.isReported(oldDay, strategyId)).isFalse();
        assertThat(batchRunStore.isReported(oldDay.minusDays(5), strategyId)).isTrue();
        assertThat(splitGuard.pendingIds(StrategyTicker.TQQQ, List.of(strategyId))).containsExactly(strategyId);

        apply(null, "다시 확인함", oldDay);
        assertThat(latest()).isEqualTo("500.00 234 50.01 55.00");
    }

    @Test
    void 행_없이_반영한_기록도_되돌린다() {
        jdbc.update("UPDATE trading.cycle_position SET holdings = 0, avg_price = NULL, closing_price = NULL WHERE id = ?", positionId);
        SplitValues empty = new SplitValues(BigDecimal.ZERO, null, null);
        service.applications(splitId);
        service.apply(ADMIN, splitId, new ApplySplitCommand(strategyId, empty, List.of(), BigDecimal.ZERO, null, null, null, null));
        assertThat(positions()).isEqualTo(1);

        undo();

        assertThat(application()).containsEntry("status", "PENDING");
        assertThat(positions()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"투자금 추가", "원장 행", "행 직접 수정", "새 사이클", "접수 전 주문", "결과 모르는 주문", "접수한 주문", "체결 없이 끝난 접수 주문"})
    void 환산_뒤_다른_원장_행이_있으면_되돌리기가_아무것도_바꾸지_않는다(String change) {
        service.applications(splitId);
        apply("12.34", null);
        switch (change) {
            case "투자금 추가" -> inject();
            case "원장 행" -> jdbc.update("INSERT INTO trading.cycle_position (strategy_cycle_id, deposit, closing_price, avg_price, holdings, created_at) VALUES (?, 512.34, 55.00, 50.01, 234, clock_timestamp())", cycleId);
            case "행 직접 수정" -> jdbc.update("UPDATE trading.cycle_position SET deposit = 700 WHERE id = ?", application().get("cycle_position_id"));
            case "접수 전 주문" -> order("PLANNED", null, AFTER_APPLY);
            case "결과 모르는 주문" -> order("SUBMITTING", null, AFTER_APPLY);
            case "접수한 주문" -> order("PLACED", "EXT-1", AFTER_APPLY);
            case "체결 없이 끝난 접수 주문" -> order("CANCELLED", "EXT-1", AFTER_APPLY);
            default -> {
                jdbc.update("UPDATE trading.strategy_cycle SET end_date = current_date, end_amount = 0 WHERE id = ?", cycleId);
                jdbc.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) VALUES (?, ?, ?, 1, 1, current_date, clock_timestamp())",
                        UUID.randomUUID(), strategyId, versionId);
            }
        }
        Map<String, Object> application = application();
        List<Map<String, Object>> rows = ledgerRows();

        assertThatThrownBy(this::undo).hasMessageContaining("되돌리지 않습니다.");

        assertThat(application()).isEqualTo(application);
        assertThat(ledgerRows()).isEqualTo(rows);
    }

    // 접수하지 않고 취소한 주문과 반영 전 주문은 되돌리기를 막지 않는다
    @Test
    void 환산한_수량으로_증권사에_나가지_않은_주문은_되돌리기를_막지_않는다() {
        order("PLACED", "EXT-0", "now() - interval '40 days'");
        service.applications(splitId);
        apply(null, null);
        order("CANCELLED", null, "clock_timestamp()");

        undo();

        assertThat(application()).containsEntry("status", "PENDING");
    }

    // 환산 시각은 JVM 시계, 주문 시각은 DB 시계라 바로 이어 적으면 몇 ms 차이로 앞뒤가 뒤집힐 수 있다
    private static final String AFTER_APPLY = "clock_timestamp() + interval '1 second'";

    private void order(String status, String externalOrderId, String createdAt) {
        jdbc.update("INSERT INTO trading.orders (account_id, strategy_cycle_id, trade_date, ticker, order_type, timing, direction, order_leg, price, quantity, status, external_order_id, created_at) "
                + "VALUES (?, ?, ?, 'TQQQ', 'LOC', 'AT_CLOSE', 'SELL', 'PRIVACY_SELL_01', 60.00, 1, ?, ?, " + createdAt + ")",
                accountId, cycleId, LocalDate.now(TimeZones.KST).minusDays(40), status, externalOrderId);
    }

    private List<Map<String, Object>> ledgerRows() {
        return jdbc.queryForList("SELECT * FROM trading.cycle_position WHERE strategy_cycle_id = ? ORDER BY id", cycleId);
    }

    // ── 등록·확정 ──

    @Test
    void 확정으로_분할일이_바뀌면_대상_전략을_새_날짜로_다시_정한다() {
        service.applications(splitId);
        assertThat(application()).containsEntry("status", "PENDING");
        // 옛 분할일과 새 분할일 사이에 만든 전략으로 바꾼다
        jdbc.update("UPDATE trading.strategy SET created_at = ? WHERE id = ?", java.sql.Timestamp.from(exDate.minusDays(1).atStartOfDay(TimeZones.NY).toInstant()), strategyId);

        service.confirm(ADMIN, splitId, new ConfirmSplitCommand(exDate.minusDays(1), ONE_TO_TWO));

        assertThat(service.applications(splitId)).isEmpty();
        assertThat(splitGuard.pendingIds(StrategyTicker.TQQQ, List.of(strategyId))).isEmpty();
        assertThat(jdbc.queryForObject("SELECT decided_by FROM trading_ref.stock_split WHERE id = ?", UUID.class, splitId)).isEqualTo(ADMIN);

        service.confirm(ADMIN, splitId, new ConfirmSplitCommand(exDate, ONE_TO_TWO));
        assertThat(service.applications(splitId)).hasSize(1);
    }

    // 호출자가 감사 기록과 한 트랜잭션으로 묶어도 시세 조회는 커밋 뒤에 돌고, 그때 새로 감지한 분할이 저장된다
    @Test
    void 바깥_트랜잭션으로_감싸도_시세_보정은_커밋_뒤에_한다() {
        // 원주가가 조정가의 3배 — 등록한 옛 분할로 설명되지 않는다
        when(marketData.probeSplits(anyCollection(), any())).thenAnswer(inv -> {
            LocalDate session = inv.getArgument(1);
            TreeMap<LocalDate, BigDecimal> raw = new TreeMap<>();
            TreeMap<LocalDate, BigDecimal> adjusted = new TreeMap<>();
            for (int i = 1; i <= 20; i++) {
                if (session.minusDays(i).getDayOfWeek().getValue() > 5) continue;
                raw.put(session.minusDays(i), new BigDecimal("300"));
                adjusted.put(session.minusDays(i), new BigDecimal("100"));
            }
            return inv.<Collection<StrategyTicker>>getArgument(0).stream().collect(Collectors.toMap(t -> t, _ -> new SplitProbe(raw, adjusted)));
        });
        clearInvocations(marketData);
        RegisterSplitCommand command = new RegisterSplitCommand(StrategyTicker.UPRO, exDate, ONE_TO_TWO);

        assertThatThrownBy(() -> transactionTemplate.executeWithoutResult(_ -> {
            service.register(ADMIN, command);
            throw new IllegalStateException("감사 기록 실패");
        })).hasMessage("감사 기록 실패");
        verifyNoInteractions(marketData);
        assertThat(uproSources()).isEmpty();

        StockSplit created = transactionTemplate.execute(_ -> {
            StockSplit split = service.register(ADMIN, command);
            verify(marketData, never()).probeSplits(any(), any());
            return split;
        });

        assertThat(created.exDate()).isEqualTo(exDate);
        verify(marketData).probeSplits(anyCollection(), any());
        assertThat(uproSources()).containsExactlyInAnyOrder("ADMIN", "PRICE_CHECK");
    }

    private List<String> uproSources() {
        return jdbc.queryForList("SELECT source FROM trading_ref.stock_split WHERE ticker = 'UPRO'", String.class);
    }
}
