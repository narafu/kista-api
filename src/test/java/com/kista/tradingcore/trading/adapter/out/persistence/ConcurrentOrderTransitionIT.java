package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.shared.platform.crypto.AesCryptoService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.support.MockErrorReportConfig;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.model.OrderStateConflictException;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

// 같은 주문의 접수 선점과 취소가 겹칠 때의 실 DB 검증 — 앞선 트랜잭션이 커밋될 때까지 뒤쪽이 행 잠금에서 기다렸다가
// 커밋된 상태를 보고 경합으로 끝나는지(증권사에 낸 주문을 취소로 덮거나, 취소한 주문을 접수하지 않는지) 잠근다
@Tag("integration")
@SpringBootTest(properties = "spring.data.redis.url=redis://localhost:6379")
@Import(MockErrorReportConfig.class) // 관리자 텔레그램 대체
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB 커밋
class ConcurrentOrderTransitionIT {

    @Autowired OrderStore orderStore;
    @Autowired JdbcTemplate jdbc;
    @Autowired AesCryptoService crypto;
    @Autowired TransactionTemplate transactions;
    @MockitoBean TradingUserProfilePort userProfilePort; // api.user 사용자 조회 대체

    private final UUID accountId = UUID.randomUUID();
    private final UUID strategyId = UUID.randomUUID();
    private final UUID orderId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        // 계좌 → 전략 → 버전 → 사이클 → PLANNED 주문
        UUID versionId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        LocalDate today = LocalDate.now(TimeZones.KST);
        jdbc.update("INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key) VALUES (?, ?, '주문경합IT', 'MOCK', ?, '01', ?, ?)",
                accountId, UUID.randomUUID(), crypto.encrypt("12345678-01"), crypto.encrypt("key"), crypto.encrypt("secret"));
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_auto_start, created_at) VALUES (?, ?, 'INFINITE', 'SOXL', 'PAUSED', false, now())",
                strategyId, accountId);
        jdbc.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, 1, now())", versionId, strategyId);
        jdbc.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) VALUES (?, ?, ?, 1000.00, 1000.00, ?, now())",
                cycleId, strategyId, versionId, today);
        jdbc.update("INSERT INTO trading.orders (id, account_id, strategy_cycle_id, trade_date, ticker, order_type, timing, direction, order_leg, price, quantity, status, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, 'SOXL', 'LOC', 'AT_CLOSE', 'BUY', 'UNKNOWN', 22.00, 5, 'PLANNED', now(), now())",
                orderId, accountId, cycleId, today);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM trading.orders WHERE id = ?", orderId);
        jdbc.update("DELETE FROM trading.strategy WHERE id = ?", strategyId); // 버전·사이클은 ON DELETE CASCADE
        jdbc.update("DELETE FROM trading.accounts WHERE id = ?", accountId);
    }

    @Test
    void 접수가_먼저_선점하면_겹친_취소는_기다렸다가_경합으로_끝난다() throws Exception {
        Throwable second = overlap(() -> orderStore.markSubmitting(orderId), () -> orderStore.cancelPlanned(orderId));

        assertThat(second).isInstanceOf(OrderStateConflictException.class);
        assertThat(status()).isEqualTo("SUBMITTING");
    }

    @Test
    void 취소가_먼저면_겹친_접수_선점은_기다렸다가_경합으로_끝난다() throws Exception {
        Throwable second = overlap(() -> orderStore.cancelPlanned(orderId), () -> orderStore.markSubmitting(orderId));

        assertThat(second).isInstanceOf(OrderStateConflictException.class);
        assertThat(status()).isEqualTo("CANCELLED");
    }

    // first를 커밋하지 않은 채 second를 시작하고, second가 DB 잠금에서 기다리는 것을 확인한 뒤 first를 커밋한다. second의 예외(없으면 null)를 돌려준다
    private Throwable overlap(Runnable first, Runnable second) throws Exception {
        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Throwable> result = transactions.execute(_ -> {
                first.run();
                jdbc.update("UPDATE trading.orders SET price = price WHERE id = ?", orderId); // 변경 없이 이 트랜잭션이 행을 쥔 상태를 보장한다
                int holderPid = jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                Future<Throwable> started = pool.submit(() -> catchThrowable(second::run));
                awaitBlockedBy(holderPid);
                return started;
            });
            return result.get(10, TimeUnit.SECONDS);
        }
    }

    // 이 트랜잭션을 기다리는 세션이 생길 때까지 확인한다 — pg_stat_activity는 트랜잭션 안에서 첫 조회 값이 고정돼 쓰지 않는다
    private void awaitBlockedBy(int holderPid) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (jdbc.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted AND ? = ANY(pg_blocking_pids(pid))", Integer.class, holderPid) == 0) {
            if (System.nanoTime() > deadline) throw new AssertionError("뒤쪽 전이가 행 잠금에서 기다리지 않음");
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
    }

    private String status() {
        return jdbc.queryForObject("SELECT status FROM trading.orders WHERE id = ?", String.class, orderId);
    }
}
