package com.kista.tradingcore.trading.application.service;

import com.kista.shared.platform.crypto.AesCryptoService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCycleVrPort;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.creation.VrRampInput;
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
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;

// 시작 전 VR 재설정과 투자금 조정이 겹친 실 DB 검증 — 어느 쪽이 먼저든 서로의 V·새 버전을 옛 값으로 되돌리지 않아야 한다
@Tag("integration")
@SpringBootTest(properties = "spring.data.redis.url=redis://localhost:6379")
@Import(com.kista.tradingcore.support.MockErrorReportConfig.class) // 관리자 텔레그램 대체
@DirtiesContext // spy 컨텍스트 — 다른 테스트에 재사용되지 않게 폐기
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB 커밋
class VrReconfigureDuringCapitalChangeIT {

    @Autowired VrReconfigureService vrReconfigureService;
    @Autowired CapitalLedgerService capitalLedgerService;
    @Autowired TransactionOperations transactions;
    @Autowired EntityManager entityManager;
    @Autowired JdbcTemplate jdbc;
    @Autowired AesCryptoService crypto;
    @MockitoBean TradingUserProfilePort userProfilePort; // api.user 사용자 조회 대체
    @MockitoSpyBean StrategyCycleVrPort strategyCycleVrPort; // 재설정의 V 조회 직후에 투자금 추가를 끼워 넣는다
    @MockitoSpyBean MarketCalendarPort marketCalendarPort; // 새 DB에는 시장 세션이 없다 — 휴장으로 답해 거래일을 날짜 경계로 정한다

    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final UUID strategyId = UUID.randomUUID();
    private final UUID cycleId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        doReturn(Optional.empty()).when(marketCalendarPort).findSession(any());
        // 시작 전(시작일이 열흘 뒤) VR 사이클 — V 100, 보유 1주
        UUID versionId = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key) VALUES (?, ?, 'VR재설정IT', 'MOCK', ?, '01', ?, ?)",
                accountId, userId, crypto.encrypt("12345678-01"), crypto.encrypt("key"), crypto.encrypt("secret"));
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, created_at) VALUES (?, ?, 'VR', 'TQQQ', 'PAUSED', now())", strategyId, accountId);
        jdbc.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, 1, now())", versionId, strategyId);
        jdbc.update("INSERT INTO trading.strategy_vr_version (strategy_version_id, interval_weeks, band_width, recurring_amount, initial_gradient, g_grace_weeks, g_step_weeks, g_max, "
                + "initial_pool_limit_rate, p_grace_weeks, p_step_weeks, pool_limit_floor) VALUES (?, 2, 15.00, 0, 10, 52, 26, 20, 0.75, 52, 26, 0.50)", versionId);
        jdbc.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) VALUES (?, ?, ?, 1100.00, 1100.00, ?, now())",
                cycleId, strategyId, versionId, LocalDate.now(TimeZones.KST).plusDays(10));
        jdbc.update("INSERT INTO trading.strategy_cycle_vr (strategy_cycle_id, value, gradient, pool_limit_rate, ramp_weeks) VALUES (?, 100.00, 10, 0.75, 0)", cycleId);
        jdbc.update("INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, closing_price, avg_price, holdings, created_at) VALUES (?, ?, 1000.00, 100.00, 100.00, 1, now())",
                UUID.randomUUID(), cycleId);
    }

    @AfterEach
    void tearDown() {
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
                    awaitDoneOrBlocked(inject.get());
                }
                return read;
            }).when(strategyCycleVrPort).findByCycleId(cycleId);

            vrReconfigureService.reconfigure(strategyId, userId, bandAndGradient());
            inject.get().get(20, TimeUnit.SECONDS);
        }

        assertInjectionAndReconfigurationBothApplied();
    }

    @Test
    void 투자금_추가가_커밋되기_전에_시작한_재설정은_추가된_V를_되돌리지_않는다() throws Exception {
        runSecondWhileFirstUncommitted(this::injectOneShare, () -> vrReconfigureService.reconfigure(strategyId, userId, bandAndGradient()));

        assertInjectionAndReconfigurationBothApplied();
    }

    @Test
    void 재설정이_커밋되기_전에_시작한_투자금_추가는_새_버전을_되돌리지_않는다() throws Exception {
        runSecondWhileFirstUncommitted(() -> vrReconfigureService.reconfigure(strategyId, userId, bandAndGradient()), this::injectOneShare);

        assertInjectionAndReconfigurationBothApplied();
    }

    @Test
    void 겹친_재설정은_앞선_재설정의_변경값을_이어받는다() throws Exception {
        runSecondWhileFirstUncommitted(() -> vrReconfigureService.reconfigure(strategyId, userId, bandAndGradient()),
                () -> vrReconfigureService.reconfigure(strategyId, userId, new ReconfigureVrCommand(null, 4, null, null)));

        assertThat(cycleVersionValue("band_width")).isEqualByComparingTo("20.00");
        assertThat(cycleVersionValue("interval_weeks")).isEqualByComparingTo("4");
    }

    // first를 커밋하지 않고 세워 둔 채 second를 시작하고, second가 잠금을 기다리면 first를 커밋한다
    private void runSecondWhileFirstUncommitted(Runnable first, Runnable second) throws Exception {
        CountDownLatch firstDone = new CountDownLatch(1);
        CountDownLatch commitAllowed = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> firstResult = pool.submit(() -> transactions.executeWithoutResult(_ -> {
                first.run();
                entityManager.flush(); // 실제 요청처럼 변경 행이 잠긴 상태로 세운다
                firstDone.countDown();
                await(commitAllowed);
            }));
            Future<?> secondResult;
            try {
                if (!firstDone.await(10, TimeUnit.SECONDS)) firstResult.get(1, TimeUnit.SECONDS); // 앞 요청이 실패했으면 그 예외를 드러낸다
                secondResult = pool.submit(second);
                awaitDoneOrBlocked(secondResult);
            } finally {
                commitAllowed.countDown();
            }
            firstResult.get(20, TimeUnit.SECONDS);
            secondResult.get(20, TimeUnit.SECONDS);
        }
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
        assertThat(jdbc.queryForObject("SELECT value FROM trading.strategy_cycle_vr WHERE strategy_cycle_id = ?", BigDecimal.class, cycleId)).isEqualByComparingTo("200.00");
        assertThat(jdbc.queryForObject("SELECT gradient FROM trading.strategy_cycle_vr WHERE strategy_cycle_id = ?", Integer.class, cycleId)).isEqualTo(15);
        assertThat(cycleVersionValue("band_width")).isEqualByComparingTo("20.00"); // 사이클이 새 버전을 가리킨다
    }

    // 사이클이 가리키는 버전의 VR 상세 값
    private BigDecimal cycleVersionValue(String column) {
        return jdbc.queryForObject("SELECT v." + column + " FROM trading.strategy_cycle c JOIN trading.strategy_vr_version v ON v.strategy_version_id = c.strategy_version_id WHERE c.id = ?",
                BigDecimal.class, cycleId);
    }

    // 끝나거나 이 DB의 다른 세션이 trading 테이블 잠금을 기다릴 때까지 확인한다 — 고정 대기 시간에 기대지 않는다
    private void awaitDoneOrBlocked(Future<?> task) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(20));
        while (Instant.now().isBefore(deadline)) {
            if (task.isDone()) return;
            jdbc.execute("SELECT pg_stat_clear_snapshot()"); // 트랜잭션 안에서 부르면 pg_stat_activity가 첫 조회 값으로 고정된다
            Long waiting = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND cardinality(pg_blocking_pids(pid)) > 0 AND query LIKE '%trading.strategy%'", Long.class);
            if (waiting != null && waiting > 0) return;
            Thread.sleep(50);
        }
        throw new AssertionError("겹친 요청이 끝나지도 잠금을 기다리지도 않았습니다.");
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
