package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.crypto.AesCryptoService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.application.service.support.TradingOrderPlanner;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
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
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;

// 배치가 전략을 읽고 주문을 저장하기 전에 정지·삭제가 끼어드는 경합의 실 DB 검증 —
// 정지가 먼저 커밋되면 저장하지 않고, 저장이 먼저면 정지가 그 주문까지 지운다. 어느 순서든 PLANNED가 남지 않아야 한다
@Tag("integration")
@SpringBootTest(properties = "spring.data.redis.url=redis://localhost:6379")
@DirtiesContext // 주문 저장기 spy 컨텍스트 — 다른 테스트에 재사용되지 않게 폐기
@Import(com.kista.tradingcore.support.MockErrorReportConfig.class) // 관리자 텔레그램 대체
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB 커밋
class PauseDuringPlanningIT {

    @Autowired TradingCandidatePlanner planner;
    @Autowired StrategyService strategyService;
    @Autowired StrategyStore strategyStore;
    @Autowired StrategyCycleStore strategyCycleStore;
    @Autowired TransactionOperations transactions;
    @Autowired JdbcTemplate jdbc;
    @Autowired AesCryptoService crypto;
    @MockitoSpyBean TradingOrderPlanner orderPlanner;     // 저장 직후 트랜잭션을 열어 둔 채 세운다
    @MockitoBean TradingUserProfilePort userProfilePort;  // api.user 사용자 조회 대체

    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final UUID strategyId = UUID.randomUUID();
    private final LocalDate today = LocalDate.now(TimeZones.KST);
    private BatchContext ctx; // 배치가 시작 때 읽어 둔 ACTIVE 스냅샷

    @BeforeEach
    void setUp() {
        UUID versionId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        UUID positionId = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key) VALUES (?, ?, '정지경합IT', 'MOCK', ?, '01', ?, ?)",
                accountId, userId, crypto.encrypt("12345678-01"), crypto.encrypt("key"), crypto.encrypt("secret"));
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, created_at) VALUES (?, ?, 'INFINITE', 'SOXL', 'ACTIVE', now())",
                strategyId, accountId);
        jdbc.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, 1, now())", versionId, strategyId);
        jdbc.update("INSERT INTO trading.strategy_infinite_version (strategy_version_id, division_count) VALUES (?, 20)", versionId);
        jdbc.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) "
                + "VALUES (?, ?, ?, 1000.00, 1000.00, ?, now())", cycleId, strategyId, versionId, today.minusDays(1));
        jdbc.update("INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, closing_price, avg_price, holdings, created_at) VALUES (?, ?, 1000.00, 20.00, NULL, 0, now())",
                positionId, cycleId);
        jdbc.update("INSERT INTO trading.cycle_position_infinite (cycle_position_id, is_reverse_mode) VALUES (?, false)", positionId);

        TradingAccount account = TradingFixtures.tradingAccount(accountId, userId);
        ctx = new BatchContext(strategyStore.findByIdOrThrow(strategyId), strategyCycleStore.requireLatestByStrategyId(strategyId),
                account, TradingFixtures.tradingUserProfile(userId));
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM trading.orders WHERE account_id = ?", accountId);
        jdbc.update("DELETE FROM trading.strategy WHERE id = ?", strategyId); // 버전·사이클·포지션은 ON DELETE CASCADE
        jdbc.update("DELETE FROM trading.accounts WHERE id = ?", accountId);
        jdbc.update("DELETE FROM public.event_publication WHERE serialized_event LIKE ?", "%" + userId + "%");
    }

    @Test
    void 정지가_먼저_끝나면_배치는_그_전략의_주문을_저장하지_않는다() throws Exception {
        strategyService.pause(strategyId, userId);

        assertThat(planner.saveAllocatedOrders(List.of(candidate()), today).savedContexts()).isEmpty();
        assertThat(plannedCount()).isZero();
    }

    @Test
    void 삭제가_먼저_끝나면_배치는_그_전략의_주문을_저장하지_않는다() throws Exception {
        strategyService.delete(strategyId, userId);

        assertThat(planner.saveAllocatedOrders(List.of(candidate()), today).savedContexts()).isEmpty();
        assertThat(plannedCount()).isZero();
    }

    @Test
    void 저장_트랜잭션_도중_정지하면_정지가_기다렸다가_그_주문까지_지운다() throws Exception {
        pauseWhileOrderUncommitted(() -> planner.saveAllocatedOrders(List.of(candidate()), today));
    }

    // 접수 직전 재캡은 사이클 행을 잠그고 PLANNED를 새 행으로 바꾼다 — 전략 행은 잠그지 않으므로 PLANNED 삭제가 사이클 행을 기다려야 한다
    @Test
    void 재캡이_주문을_다시_쓰는_도중_정지해도_새_주문이_남지_않는다() throws Exception {
        pauseWhileOrderUncommitted(() -> transactions.execute(_ -> {
            strategyCycleStore.lockForUpdate(ctx.currentCycle().id());
            orderPlanner.savePlannedOrders(List.of(buy()), ctx.account(), ctx.currentCycle().id());
            return null;
        }));
    }

    // 주문이 들어갔고 커밋 전인 시점에 정지를 끼워 넣는다 — 정지는 아직 그 주문을 볼 수 없다
    private void pauseWhileOrderUncommitted(Callable<?> writer) throws Exception {
        CountDownLatch orderInserted = new CountDownLatch(1);
        CountDownLatch commitAllowed = new CountDownLatch(1);
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            orderInserted.countDown();
            commitAllowed.await(10, TimeUnit.SECONDS);
            return result;
        }).when(orderPlanner).savePlannedOrders(any(), any(), eq(ctx.currentCycle().id()));

        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            try {
                Future<?> batch = pool.submit(writer);
                assertThat(orderInserted.await(10, TimeUnit.SECONDS)).isTrue();
                Future<?> pause = pool.submit(() -> strategyService.pause(strategyId, userId));
                Thread.sleep(500); // 정지가 잠금 앞에 도달할 시간 — 잠금이 없으면 이 사이 지울 주문 없이 끝난다
                commitAllowed.countDown();
                batch.get(30, TimeUnit.SECONDS);
                pause.get(30, TimeUnit.SECONDS);
            } finally {
                commitAllowed.countDown(); // 단언 실패 때도 배치 스레드를 풀어 풀이 닫히게 한다
            }
        }

        assertThat(plannedCount()).isZero();
        assertThat(strategyStore.findByIdOrThrow(strategyId).isPaused()).isTrue();
    }

    private TradingCandidatePlanner.CyclePlanCandidate candidate() {
        return new TradingCandidatePlanner.CyclePlanCandidate(
                new TradingCandidatePlanner.CycleState(ctx, new AccountBalance(0, null, new BigDecimal("1000.00")), null, null, null),
                List.of(buy()), false);
    }

    private PlannedOrder buy() {
        return PlannedOrder.of(today, StrategyTicker.SOXL, OrderType.LOC, OrderDirection.BUY, 1,
                new BigDecimal("20.00"), OrderTiming.AT_CLOSE, "INFINITE_BUY_01");
    }

    private long plannedCount() {
        return jdbc.queryForObject("SELECT count(*) FROM trading.orders WHERE strategy_cycle_id = ? AND status = 'PLANNED'",
                Long.class, ctx.currentCycle().id());
    }
}
