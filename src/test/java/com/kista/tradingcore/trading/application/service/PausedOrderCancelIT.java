package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.crypto.AesCryptoService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.broker.adapter.out.mock.MockBrokerAdapter;
import com.kista.tradingcore.broker.domain.model.CancelInstruction;
import com.kista.tradingcore.broker.domain.model.CancelOutcome;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.model.CancelResult;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.domain.model.StrategyStatusConflictException;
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

import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

// 정지 전략의 남은 주문 다시 취소와 재개의 경합을 실 DB로 검증 — 재개가 먼저면 아무것도 취소하지 않고, 도중에 재개돼도 새 주문은 건드리지 않는다
@Tag("integration")
@SpringBootTest(properties = "spring.data.redis.url=redis://localhost:6379")
@DirtiesContext // 증권사 spy 컨텍스트 — 다른 테스트에 재사용되지 않게 폐기
@Import(com.kista.tradingcore.support.MockErrorReportConfig.class) // 관리자 텔레그램 대체
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB 커밋
class PausedOrderCancelIT {

    @Autowired TradingExecutionFacade tradingExecution;
    @Autowired StrategyService strategyService;
    @Autowired StrategyPort strategyPort;
    @Autowired TransactionOperations transactions;
    @Autowired JdbcTemplate jdbc;
    @Autowired AesCryptoService crypto;
    @MockitoSpyBean MockBrokerAdapter broker;             // 모의계좌 증권사 — 어떤 주문에 취소를 보냈는지 확인
    @MockitoBean TradingUserProfilePort userProfilePort;  // api.user 사용자 조회 대체

    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final UUID strategyId = UUID.randomUUID();
    private final UUID cycleId = UUID.randomUUID();
    private final LocalDate today = LocalDate.now(TimeZones.KST);

    @BeforeEach
    void setUp() {
        UUID versionId = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key) VALUES (?, ?, '정지취소IT', 'MOCK', ?, '01', ?, ?)",
                accountId, userId, crypto.encrypt("12345678-01"), crypto.encrypt("key"), crypto.encrypt("secret"));
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, created_at) VALUES (?, ?, 'INFINITE', 'SOXL', 'PAUSED', now())",
                strategyId, accountId);
        jdbc.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, 1, now())", versionId, strategyId);
        jdbc.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) "
                + "VALUES (?, ?, ?, 1000.00, 1000.00, ?, now())", cycleId, strategyId, versionId, today.minusDays(1));
        doReturn(CancelOutcome.CANCELLED).when(broker).cancel(any(), any());
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM trading.orders WHERE account_id = ?", accountId);
        jdbc.update("DELETE FROM trading.strategy WHERE id = ?", strategyId); // 버전·사이클은 ON DELETE CASCADE
        jdbc.update("DELETE FROM trading.accounts WHERE id = ?", accountId);
        jdbc.update("DELETE FROM public.event_publication WHERE serialized_event LIKE ?", "%" + strategyId + "%");
    }

    @Test
    void 취소_도중_재개되면_재개_뒤_나온_주문은_취소하지_않는다() throws Exception {
        insertOrder("LEG_PLANNED", "PLANNED", null);
        UUID inFlight = insertOrder("LEG_OLD", "SUBMITTING", null); // 접수 결과를 기다리는 동안 재개를 끼워 넣는다

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<CancelResult> cancel = pool.submit(() -> tradingExecution.cancelPausedOrders(strategyId, userId));
            try {
                awaitNoPlanned(); // PLANNED가 사라졌으면 대상 확정이 커밋된 것
                strategyService.resume(strategyId, userId);
                insertOrder("LEG_NEW", "PLACED", "NEW-1");
            } finally {
                jdbc.update("UPDATE trading.orders SET status = 'PLACED', external_order_id = 'OLD-1' WHERE id = ?", inFlight);
            }
            assertThat(cancel.get(30, TimeUnit.SECONDS)).isEqualTo(new CancelResult(2, 0));
        }

        verify(broker).cancel(eq(new CancelInstruction(StrategyTicker.SOXL, "OLD-1")), any());
        verify(broker, never()).cancel(eq(new CancelInstruction(StrategyTicker.SOXL, "NEW-1")), any());
        assertThat(statusOf("LEG_NEW")).isEqualTo("PLACED");
    }

    @Test
    void 재개가_커밋되는_중이면_기다렸다가_아무것도_취소하지_않고_거부한다() throws Exception {
        insertOrder("LEG_PLANNED", "PLANNED", null);
        CountDownLatch resumed = new CountDownLatch(1);
        CountDownLatch commitAllowed = new CountDownLatch(1);

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            try {
                Future<?> resume = pool.submit(() -> transactions.execute(_ -> {
                    strategyPort.updateStatusUnlessArchived(strategyId, StrategyStatus.ACTIVE);
                    resumed.countDown();
                    await(commitAllowed);
                    return null;
                }));
                assertThat(resumed.await(10, TimeUnit.SECONDS)).isTrue();
                Future<CancelResult> cancel = pool.submit(() -> tradingExecution.cancelPausedOrders(strategyId, userId));
                Thread.sleep(500); // 취소가 전략 행 잠금 앞에 도달할 시간 — 잠금이 없으면 이 사이 PAUSED로 읽고 지운다
                commitAllowed.countDown();
                resume.get(30, TimeUnit.SECONDS);
                assertThatThrownBy(() -> cancel.get(30, TimeUnit.SECONDS))
                        .isInstanceOf(ExecutionException.class).hasCauseInstanceOf(StrategyStatusConflictException.class);
            } finally {
                commitAllowed.countDown(); // 단언 실패 때도 재개 스레드를 풀어 풀이 닫히게 한다
            }
        }

        assertThat(statusOf("LEG_PLANNED")).isEqualTo("PLANNED");
        verify(broker, never()).cancel(any(), any());
    }

    private static void await(CountDownLatch latch) {
        try {
            latch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt();
        }
    }

    private void awaitNoPlanned() throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            Long planned = jdbc.queryForObject("SELECT count(*) FROM trading.orders WHERE strategy_cycle_id = ? AND status = 'PLANNED'", Long.class, cycleId);
            if (planned == 0) return;
            Thread.sleep(100);
        }
        throw new AssertionError("PLANNED 주문이 지워지지 않았다");
    }

    private UUID insertOrder(String leg, String status, String externalOrderId) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.orders (id, account_id, strategy_cycle_id, trade_date, ticker, order_type, timing, direction, order_leg, price, quantity, status, external_order_id, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, 'SOXL', 'LOC', 'AT_CLOSE', 'BUY', ?, 20.00, 1, ?, ?, now(), now())",
                id, accountId, cycleId, today, leg, status, externalOrderId);
        return id;
    }

    private String statusOf(String leg) {
        return jdbc.queryForObject("SELECT status FROM trading.orders WHERE strategy_cycle_id = ? AND order_leg = ?", String.class, cycleId, leg);
    }
}
