package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.crypto.AesCryptoService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.application.service.support.TradingOrderPlanner;
import com.kista.tradingcore.trading.domain.creation.VrRampInput;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.InjectCapitalCommand;
import com.kista.tradingcore.trading.domain.model.ReconfigureVrCommand;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionOperations;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.when;

// VR 재설정이 투자금 조정·롤오버·개장 배치 저장·다른 재설정과 겹친 실 DB 검증 — 어느 쪽이 먼저든 서로의 V·버전을 옛 값으로 되돌리지 않고, 주문과 사이클이 같은 버전을 써야 한다
@Tag("integration")
@SpringBootTest(properties = "spring.data.redis.url=redis://localhost:6379")
@Import(com.kista.tradingcore.support.MockErrorReportConfig.class) // 관리자 텔레그램 대체
@DirtiesContext // spy 컨텍스트 — 다른 테스트에 재사용되지 않게 폐기
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB 커밋
class VrReconfigureDuringCapitalChangeIT {

    private static final BigDecimal CLOSE = new BigDecimal("100.00");

    @Autowired VrReconfigureService vrReconfigureService;
    @Autowired CapitalLedgerService capitalLedgerService;
    @Autowired TransactionOperations transactions;
    @Autowired EntityManager entityManager;
    @Autowired JdbcTemplate jdbc;
    @Autowired AesCryptoService crypto;
    @MockitoBean TradingUserProfilePort userProfilePort; // api.user 사용자 조회 대체
    @MockitoSpyBean StrategyCycleStore strategyCycleStore; // 재설정의 V 조회 직후에 투자금 추가를 끼워 넣는다
    @MockitoSpyBean MarketCalendarPort marketCalendarPort; // 새 DB에는 시장 세션이 없다 — 휴장으로 답해 거래일을 날짜 경계로 정한다

    @MockitoSpyBean TradingOrderPlanner orderPlanner; // 주문 저장 직후 커밋 전에 재설정을 끼워 넣는다
    @MockitoBean MarketDataClient marketData; // 확정 종가 조회 대체 — 롤오버의 바깥 읽기와 잠금 사이
    @Autowired VrCycleRolloverService rolloverService;
    @Autowired TradingCandidatePlanner candidatePlanner;
    @Autowired StrategyStore strategyStore;

    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final UUID strategyId = UUID.randomUUID();
    private final UUID cycleId = UUID.randomUUID();

    private OverlappedRequests overlapped;
    private LocalDate today;

    @BeforeEach
    void setUp() {
        overlapped = new OverlappedRequests(transactions, entityManager, jdbc);
        today = LocalDate.now(TimeZones.KST);
        doReturn(Optional.empty()).when(marketCalendarPort).findSession(any());
        // 시작 전(시작일이 열흘 뒤) VR 사이클 — V 100, 보유 1주
        UUID versionId = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key) VALUES (?, ?, 'VR재설정IT', 'MOCK', ?, '01', ?, ?)",
                accountId, userId, crypto.encrypt("12345678-01"), crypto.encrypt("key"), crypto.encrypt("secret"));
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, created_at) VALUES (?, ?, 'VR', 'TQQQ', 'PAUSED', now())", strategyId, accountId);
        jdbc.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, interval_weeks, band_width, recurring_amount, initial_gradient, g_grace_weeks, g_step_weeks, g_max, "
                + "initial_pool_limit_rate, p_grace_weeks, p_step_weeks, pool_limit_floor, created_at) VALUES (?, ?, 1, 2, 15.00, 0, 10, 52, 26, 20, 0.75, 52, 26, 0.50, now())", versionId, strategyId);
        jdbc.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, vr_value, vr_gradient, vr_pool_limit_rate, vr_ramp_weeks, created_at) "
                + "VALUES (?, ?, ?, 1100.00, 1100.00, ?, 100.00, 10, 0.75, 0, now())", cycleId, strategyId, versionId, today.plusDays(10));
        jdbc.update("INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, closing_price, avg_price, holdings, created_at) VALUES (?, ?, 1000.00, 100.00, 100.00, 1, now())",
                UUID.randomUUID(), cycleId);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM trading.orders WHERE account_id = ?", accountId);
        jdbc.update("DELETE FROM trading.strategy WHERE id = ?", strategyId); // 버전·사이클·포지션은 ON DELETE CASCADE
        jdbc.update("DELETE FROM trading.accounts WHERE id = ?", accountId);
        jdbc.update("DELETE FROM public.event_publication WHERE serialized_event LIKE ?", "%" + userId + "%");
    }

    @Test
    void 재설정이_V를_읽은_직후_들어온_투자금_추가를_되돌리지_않는다() throws Exception {
        AtomicBoolean firstRead = new AtomicBoolean(true);
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            AtomicReference<Future<?>> inject = new AtomicReference<>();
            doAnswer(invocation -> {
                Object read = invocation.callRealMethod();
                if (firstRead.compareAndSet(true, false)) {
                    // 추가가 끝나거나(재설정이 잠그지 않았을 때) 재설정의 잠금을 기다릴 때까지 세운다
                    inject.set(pool.submit(this::injectOneShare));
                    overlapped.awaitDoneOrBlocked(inject.get());
                }
                return read;
            }).when(strategyCycleStore).findVrDetail(cycleId);

            vrReconfigureService.reconfigure(strategyId, userId, bandAndGradient());
            inject.get().get(20, TimeUnit.SECONDS);
        }

        assertInjectionAndReconfigurationBothApplied();
    }

    @Test
    void 투자금_추가가_커밋되기_전에_시작한_재설정은_추가된_V를_되돌리지_않는다() throws Exception {
        overlapped.runSecondWhileFirstUncommitted(this::injectOneShare, () -> vrReconfigureService.reconfigure(strategyId, userId, bandAndGradient()));

        assertInjectionAndReconfigurationBothApplied();
    }

    @Test
    void 재설정이_커밋되기_전에_시작한_투자금_추가는_새_버전을_되돌리지_않는다() throws Exception {
        overlapped.runSecondWhileFirstUncommitted(() -> vrReconfigureService.reconfigure(strategyId, userId, bandAndGradient()), this::injectOneShare);

        assertInjectionAndReconfigurationBothApplied();
    }

    @Test
    void 겹친_재설정은_앞선_재설정의_변경값을_이어받는다() throws Exception {
        overlapped.runSecondWhileFirstUncommitted(() -> vrReconfigureService.reconfigure(strategyId, userId, bandAndGradient()),
                () -> vrReconfigureService.reconfigure(strategyId, userId, new ReconfigureVrCommand(null, 4, null, null)));

        assertThat(cycleVersionValue("band_width")).isEqualByComparingTo("20.00");
        assertThat(cycleVersionValue("interval_weeks")).isEqualByComparingTo("4");
        assertThat(jdbc.queryForList("SELECT version_no FROM trading.strategy_version WHERE strategy_id = ? ORDER BY version_no", Integer.class, strategyId)).containsExactly(1, 2, 3);
    }

    @Test
    void 롤오버를_준비하는_사이_끝난_재설정은_그_롤오버부터_반영된다() {
        BatchContext ctx = dueYesterday();
        AtomicBoolean firstCall = new AtomicBoolean(true);
        when(marketData.requireConfirmedClose(any(), any())).thenAnswer(_ -> {
            // 롤오버가 활성 버전을 읽은 뒤, 사이클을 잠그기 전
            if (firstCall.compareAndSet(true, false)) vrReconfigureService.reconfigure(strategyId, userId, bandAndGradient());
            return CLOSE;
        });

        rolloverService.rollIfDue(ctx, CLOSE, today);

        assertThat(openCycleBand()).isEqualByComparingTo("20.00");
        assertThat(jdbc.queryForObject("SELECT vr_gradient FROM trading.strategy_cycle WHERE strategy_id = ? AND end_date IS NULL", Integer.class, strategyId)).isEqualTo(15);
        assertThat(cycleCount()).isEqualTo(2);
    }

    @Test
    void 롤오버가_커밋되기_전에_시작한_재설정은_새_사이클을_보고_다음_롤오버용_버전만_낸다() throws Exception {
        BatchContext ctx = dueYesterday();
        when(marketData.requireConfirmedClose(any(), any())).thenReturn(CLOSE);

        overlapped.runSecondWhileFirstUncommitted(() -> rolloverService.rollIfDue(ctx, CLOSE, today),
                () -> vrReconfigureService.reconfigure(strategyId, userId, bandAndGradient()));

        assertThat(cycleCount()).isEqualTo(2);
        assertThat(openCycleBand()).isEqualByComparingTo("15.00");
        assertThat(activeBand()).isEqualByComparingTo("20.00");
    }

    @Test
    void 개장_배치가_계산한_뒤_시작_전_재설정이_끝나면_옛_설정의_주문을_저장하지_않는다() throws Exception {
        BatchContext ctx = activeContext();

        overlapped.runSecondWhileFirstUncommitted(() -> vrReconfigureService.reconfigure(strategyId, userId, bandAndGradient()),
                () -> saveOpenOrder(ctx));

        assertThat(cycleVersionValue("band_width")).isEqualByComparingTo("20.00");
        assertThat(orderCount()).isZero();
    }

    @Test
    void 개장_전에_시작한_재설정이_개장_배치_저장을_기다렸으면_시작_후로_판정해_사이클을_그대로_둔다() throws Exception {
        BatchContext ctx = activeContext();
        AtomicBoolean opened = new AtomicBoolean(false); // 첫 매매 세션이 열렸는지
        doAnswer(_ -> {
            Instant openAt = Instant.now().plus(Duration.ofHours(opened.get() ? -1 : 1));
            return Optional.of(new MarketSessionTimes(openAt, openAt.plus(Duration.ofHours(6))));
        }).when(marketCalendarPort).findSession(any());
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            AtomicReference<Future<?>> reconfigure = new AtomicReference<>();
            doAnswer(invocation -> {
                Object saved = invocation.callRealMethod();
                reconfigure.set(pool.submit(() -> vrReconfigureService.reconfigure(strategyId, userId, bandAndGradient())));
                overlapped.awaitDoneOrBlocked(reconfigure.get());
                opened.set(true);
                return saved;
            }).when(orderPlanner).savePlannedOrders(any(), any(), eq(cycleId));

            saveOpenOrder(ctx);
            reconfigure.get().get(20, TimeUnit.SECONDS);
        }

        assertThat(orderCount()).isEqualTo(1);
        assertThat(cycleVersionValue("band_width")).isEqualByComparingTo("15.00"); // 주문을 계산한 버전 그대로
        assertThat(activeBand()).isEqualByComparingTo("20.00");
    }

    // 배치가 시작 때 읽어 둔 스냅샷 — 시작일을 15일 전으로 옮겨 롤오버일(2주 뒤)이 어제가 되게 한다
    private BatchContext dueYesterday() {
        jdbc.update("UPDATE trading.strategy_cycle SET start_date = ? WHERE id = ?", today.minusDays(15), cycleId);
        return activeContext();
    }

    private BatchContext activeContext() {
        jdbc.update("UPDATE trading.strategy SET status = 'ACTIVE' WHERE id = ?", strategyId);
        return new BatchContext(strategyStore.findByIdOrThrow(strategyId), strategyCycleStore.requireLatestByStrategyId(strategyId),
                TradingFixtures.tradingAccount(accountId, userId), TradingFixtures.tradingUserProfile(userId));
    }

    // 개장 배치의 저장 단계 — 계산은 ctx를 읽을 때 끝났다고 본다
    private void saveOpenOrder(BatchContext ctx) {
        PlannedOrder buy = PlannedOrder.of(today, StrategyTicker.TQQQ, OrderType.LIMIT, OrderDirection.BUY, 1, new BigDecimal("80.00"), OrderTiming.AT_OPEN, "VR_BUY_01");
        try {
            candidatePlanner.saveAllocatedOrders(List.of(new TradingCandidatePlanner.CyclePlanCandidate(
                    new TradingCandidatePlanner.CycleState(ctx, new AccountBalance(1, new BigDecimal("100.00"), new BigDecimal("1000.00")), null, null, null),
                    List.of(buy), false)), today);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private long orderCount() {
        return jdbc.queryForObject("SELECT count(*) FROM trading.orders WHERE strategy_cycle_id = ?", Long.class, cycleId);
    }

    private long cycleCount() {
        return jdbc.queryForObject("SELECT count(*) FROM trading.strategy_cycle WHERE strategy_id = ?", Long.class, strategyId);
    }

    // 진행 중인 사이클이 가리키는 버전의 밴드
    private BigDecimal openCycleBand() {
        return jdbc.queryForObject("SELECT v.band_width FROM trading.strategy_cycle c JOIN trading.strategy_version v ON v.id = c.strategy_version_id WHERE c.strategy_id = ? AND c.end_date IS NULL",
                BigDecimal.class, strategyId);
    }

    // 활성(최신) 버전의 밴드
    private BigDecimal activeBand() {
        return jdbc.queryForObject("SELECT band_width FROM trading.strategy_version WHERE strategy_id = ? ORDER BY version_no DESC LIMIT 1", BigDecimal.class, strategyId);
    }

    // 주식 1주를 현재가 100으로 추가 — V가 100 늘어난다
    private void injectOneShare() {
        capitalLedgerService.inject(strategyId, userId, new InjectCapitalCommand(null, 1, new BigDecimal("100.00")), new BigDecimal("100.00"));
    }

    // 밴드 20, 초기 G 15 — G가 바뀌어야 사이클 VR 상세 행이 실제로 다시 저장된다
    private static ReconfigureVrCommand bandAndGradient() {
        return new ReconfigureVrCommand(new BigDecimal("20.00"), null, null, new VrRampInput(15, null, null, null, null, null, null, null));
    }

    private void assertInjectionAndReconfigurationBothApplied() {
        assertThat(jdbc.queryForObject("SELECT vr_value FROM trading.strategy_cycle WHERE id = ?", BigDecimal.class, cycleId)).isEqualByComparingTo("200.00");
        assertThat(jdbc.queryForObject("SELECT vr_gradient FROM trading.strategy_cycle WHERE id = ?", Integer.class, cycleId)).isEqualTo(15);
        assertThat(cycleVersionValue("band_width")).isEqualByComparingTo("20.00"); // 사이클이 새 버전을 가리킨다
    }

    // 사이클이 가리키는 버전의 VR 상세 값
    private BigDecimal cycleVersionValue(String column) {
        return jdbc.queryForObject("SELECT v." + column + " FROM trading.strategy_cycle c JOIN trading.strategy_version v ON v.id = c.strategy_version_id WHERE c.id = ?",
                BigDecimal.class, cycleId);
    }
}
