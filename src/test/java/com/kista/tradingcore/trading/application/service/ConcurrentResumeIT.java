package com.kista.tradingcore.trading.application.service;

import java.util.concurrent.atomic.AtomicBoolean;
import com.kista.shared.platform.crypto.AesCryptoService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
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

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

// 종료 사이클 전략의 동시 재개 실 DB 검증 — 두 요청이 모두 "종료 사이클"을 읽은 뒤에 진행하도록 맞춰도
// 사이클 행 잠금으로 재오픈이 한 번만 일어나고(uq_strategy_cycle_open 위반 500 없음) 둘 다 성공하는지 잠근다
@Tag("integration")
@SpringBootTest(properties = "spring.data.redis.url=redis://localhost:6379")
@DirtiesContext // StrategyCycleStore spy 컨텍스트 — 다른 테스트에 재사용되지 않게 폐기
@Import(com.kista.tradingcore.support.MockErrorReportConfig.class) // 관리자 텔레그램 대체
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB 커밋
class ConcurrentResumeIT {

    @Autowired StrategyService strategyService;
    @Autowired JdbcTemplate jdbc;
    @Autowired AesCryptoService crypto;
    @MockitoSpyBean StrategyCycleStore strategyCycleStore;  // 첫 최신 사이클 조회 뒤 두 요청을 맞춰 세운다
    @MockitoBean TradingUserProfilePort userProfilePort;  // api.user 사용자 조회 대체

    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final UUID strategyId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        // 계좌 → PAUSED INFINITE(NONE) 전략 → 버전 → 종료된 사이클(end_amount 1000) → 포지션(종가 20 — 1주 미만 거부에 걸리지 않음)
        UUID versionId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        UUID positionId = UUID.randomUUID();
        LocalDate today = LocalDate.now(TimeZones.KST);
        jdbc.update("INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key) VALUES (?, ?, '재개IT', 'MOCK', ?, '01', ?, ?)",
                accountId, userId, crypto.encrypt("12345678-01"), crypto.encrypt("key"), crypto.encrypt("secret"));
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_auto_start, created_at) VALUES (?, ?, 'INFINITE', 'SOXL', 'PAUSED', false, now())",
                strategyId, accountId);
        jdbc.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, 1, now())", versionId, strategyId);
        jdbc.update("UPDATE trading.strategy_version SET division_count = 20 WHERE id = ?", versionId);
        jdbc.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, end_amount, end_date, created_at) "
                        + "VALUES (?, ?, ?, 1000.00, 1000.00, ?, 1000.00, ?, now() - interval '1 day')",
                cycleId, strategyId, versionId, today.minusDays(10), today.minusDays(1));
        jdbc.update("INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, closing_price, avg_price, holdings, created_at) VALUES (?, ?, 1000.00, 20.00, NULL, 0, now() - interval '1 day')",
                positionId, cycleId);
        jdbc.update("UPDATE trading.cycle_position SET reverse_mode = false WHERE id = ?", positionId);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM trading.strategy WHERE id = ?", strategyId); // 버전·사이클·포지션은 ON DELETE CASCADE
        jdbc.update("DELETE FROM trading.accounts WHERE id = ?", accountId);
        jdbc.update("DELETE FROM public.event_publication WHERE serialized_event LIKE ?", "%" + userId + "%"); // 재오픈이 발행한 StrategyCapitalChangedEvent 잔여 행
    }

    @Test
    void 동시_재개는_사이클을_한_번만_열고_둘_다_성공한다() throws Exception {
        // 각 스레드의 첫 최신 사이클 조회(종료 판정) 뒤 두 요청이 모두 도착할 때까지 기다린다 — 둘 다 "종료됨"을 본 상태에서 경합시킨다
        CyclicBarrier bothSawEnded = new CyclicBarrier(2);
        ThreadLocal<Boolean> first = ThreadLocal.withInitial(() -> true);
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            if (strategyId.equals(invocation.getArgument(0)) && first.get()) { // 이 테스트 전략만 — 컨텍스트의 다른 스레드는 막지 않는다
                first.set(false);
                bothSawEnded.await(10, TimeUnit.SECONDS);
            }
            return result;
        }).when(strategyCycleStore).findLatestByStrategyId(any());

        List<Future<?>> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            for (int i = 0; i < 2; i++) {
                results.add(pool.submit(() -> strategyService.resume(strategyId, userId)));
            }
            for (Future<?> result : results) {
                result.get(30, TimeUnit.SECONDS); // 예외(uq_strategy_cycle_open 위반 등)면 여기서 실패
            }
        }

        assertThat(jdbc.queryForObject("SELECT count(*) FROM trading.strategy_cycle WHERE strategy_id = ? AND end_date IS NULL", Long.class, strategyId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trading.strategy_cycle WHERE strategy_id = ?", Long.class, strategyId)).isEqualTo(2); // 종료 1 + 재오픈 1
        assertThat(jdbc.queryForObject("SELECT status FROM trading.strategy WHERE id = ?", String.class, strategyId)).isEqualTo("ACTIVE");
    }

    @Test
    void 재개가_진행_중으로_읽은_뒤_전량_인출이_사이클을_끝내도_새_사이클이_남는다() throws Exception {
        // 진행 중 사이클 — 재개의 첫 조회와 잠금 사이에 다른 커밋이 사이클을 끝낸다(정지 전략 전량 인출)
        jdbc.update("UPDATE trading.strategy_cycle SET end_date = NULL, end_amount = NULL WHERE strategy_id = ?", strategyId);
        AtomicBoolean first = new AtomicBoolean(true);
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            if (strategyId.equals(invocation.getArgument(0)) && first.getAndSet(false)) {
                Thread withdrawal = Thread.ofPlatform().start(() -> // 다른 커넥션에서 바로 커밋
                        jdbc.update("UPDATE trading.strategy_cycle SET end_date = ?, end_amount = 1000.00 WHERE strategy_id = ?",
                                LocalDate.now(TimeZones.KST), strategyId));
                withdrawal.join(10_000);
            }
            return result;
        }).when(strategyCycleStore).findLatestByStrategyId(any());

        strategyService.resume(strategyId, userId);

        // ACTIVE에 끝난 사이클만 남으면 배치가 매번 건너뛴다
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trading.strategy_cycle WHERE strategy_id = ? AND end_date IS NULL", Long.class, strategyId)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT status FROM trading.strategy WHERE id = ?", String.class, strategyId)).isEqualTo("ACTIVE");
    }
}
