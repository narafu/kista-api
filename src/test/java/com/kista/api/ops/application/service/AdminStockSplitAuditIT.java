package com.kista.api.ops.application.service;

import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.api.ops.domain.model.SplitApplyRequest;
import com.kista.api.ops.domain.model.SplitLedgerValues;
import com.kista.api.ops.domain.model.StockSplitConfirmRequest;
import com.kista.api.ops.domain.model.StockSplitRegisterRequest;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.crypto.AesCryptoService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import com.kista.tradingcore.support.MockErrorReportConfig;
import com.kista.tradingcore.support.MockTradingBatchScheduler;
import com.kista.tradingcore.trading.domain.model.SplitApplicationView;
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
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// 원장 환산과 감사 기록이 한 트랜잭션인지 실 DB로 본다. 시세는 mock, 계좌는 MOCK이라 외부 호출이 없다
@Tag("integration")
@SpringBootTest(properties = "spring.data.redis.url=redis://localhost:6379")
@Import(MockErrorReportConfig.class) // 관리자 텔레그램 대체
@MockTradingBatchScheduler
@DirtiesContext // spy 컨텍스트 — 다른 테스트에 재사용되지 않게 폐기
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB 커밋
class AdminStockSplitAuditIT {

    @Autowired AdminStockSplitService service;
    @Autowired JdbcTemplate jdbc;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired AesCryptoService crypto;
    @MockitoBean MarketDataClient marketData;     // 공용 시세
    @MockitoSpyBean MarketCalendarPort calendar;  // 새 DB에는 시장 세션이 없다 — 평일마다 연다
    @MockitoSpyBean AuditLogStore auditLogStore;  // 감사 저장 실패를 만든다

    private final UUID adminId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final UUID strategyId = UUID.randomUUID();
    private final UUID cycleId = UUID.randomUUID();
    private final UUID splitId = UUID.randomUUID();
    // 3~4주 전 수요일
    private final LocalDate exDate = LocalDate.now(TimeZones.NY).minusWeeks(3).with(TemporalAdjusters.previousOrSame(DayOfWeek.WEDNESDAY));

    @BeforeEach
    void setUp() {
        doAnswer(inv -> session(inv.<LocalDate>getArgument(0).minusDays(1))).when(calendar).findSession(any());
        doAnswer(inv -> session(inv.<LocalDate>getArgument(0).minusDays(1)).isPresent()).when(calendar).isMarketOpen(any());

        jdbc.update("INSERT INTO public.users (id, kakao_id, nickname, status, role) VALUES (?, ?, '분할감사IT', 'ACTIVE', 'ADMIN')", adminId, adminId.toString()); // audit_logs.admin_id FK

        // 60일 전에 만든 PRIVACY 전략 — 예수금 500, 117주
        UUID versionId = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key) VALUES (?, ?, '분할감사IT', 'MOCK', ?, '01', ?, ?)",
                accountId, UUID.randomUUID(), crypto.encrypt("12345678-01"), crypto.encrypt("key"), crypto.encrypt("secret"));
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_auto_start, created_at) VALUES (?, ?, 'PRIVACY', 'TQQQ', 'ACTIVE', false, now() - interval '60 days')",
                strategyId, accountId);
        jdbc.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, 1, now() - interval '60 days')", versionId, strategyId);
        jdbc.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) VALUES (?, ?, ?, 10000.00, 10000.00, ?, now() - interval '60 days')",
                cycleId, strategyId, versionId, LocalDate.now(TimeZones.KST).minusDays(60));
        jdbc.update("INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, closing_price, avg_price, holdings, created_at) VALUES (?, ?, 500.00, 110.00, 100.01, 117, now() - interval '59 days')",
                UUID.randomUUID(), cycleId);
        jdbc.update("INSERT INTO trading_ref.stock_split (id, ticker, ex_date, from_quantity, to_quantity, source, status) VALUES (?, 'TQQQ', ?, 1, 2, 'CORPORATE_ACTION', 'DETECTED')",
                splitId, exDate);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM trading.trading_batch_report WHERE strategy_id = ?", strategyId);
        jdbc.update("DELETE FROM trading.accounts WHERE id = ?", accountId); // 전략·사이클·포지션·반영 기록은 ON DELETE CASCADE
        jdbc.update("DELETE FROM trading_ref.stock_split WHERE ticker IN ('TQQQ', 'UPRO')");
        jdbc.update("DELETE FROM public.audit_logs WHERE admin_id = ?", adminId);
        jdbc.update("DELETE FROM public.users WHERE id = ?", adminId);
    }

    private static Optional<MarketSessionTimes> session(LocalDate usDate) {
        if (usDate.getDayOfWeek() == DayOfWeek.SATURDAY || usDate.getDayOfWeek() == DayOfWeek.SUNDAY) return Optional.empty();
        return Optional.of(new MarketSessionTimes(usDate.atTime(LocalTime.of(9, 30)).atZone(TimeZones.NY).toInstant(), usDate.atTime(LocalTime.of(16, 0)).atZone(TimeZones.NY).toInstant()));
    }

    // 계산값(234주)과 다르게 넣어 사유가 필요한 요청
    private SplitApplicationView apply() {
        return service.apply(adminId, splitId, new SplitApplyRequest(strategyId,
                new SplitLedgerValues(new BigDecimal("117"), new BigDecimal("100.01"), new BigDecimal("110.00")), List.of(),
                new BigDecimal("230"), new BigDecimal("50.01"), new BigDecimal("55.00"), null, "증권사 수량에 맞춤"));
    }

    private void failAudit() {
        doThrow(new IllegalStateException("감사 저장 실패")).when(auditLogStore).log(any(), any(), any(), any());
    }

    private int positions() {
        return jdbc.queryForObject("SELECT count(*) FROM trading.cycle_position WHERE strategy_cycle_id = ?", Integer.class, cycleId);
    }

    private String applicationStatus() {
        return jdbc.queryForObject("SELECT status FROM trading.strategy_split_application WHERE strategy_id = ?", String.class, strategyId);
    }

    private int audits() {
        return jdbc.queryForObject("SELECT count(*) FROM public.audit_logs WHERE admin_id = ?", Integer.class, adminId);
    }

    @Test
    void 반영과_감사_기록을_함께_커밋한다() {
        service.applications(splitId);

        SplitApplicationView view = apply();

        assertThat(view.applied().holdings()).isEqualByComparingTo("230");
        assertThat(positions()).isEqualTo(2);
        assertThat(applicationStatus()).isEqualTo("APPLIED");
        // jsonb에 숫자와 문자열로 들어갔는지 저장된 값으로 본다
        assertThat(jdbc.queryForMap("""
                SELECT action, target_type, target_id, payload->>'splitId' AS split_id, payload->>'ticker' AS ticker, payload->>'exDate' AS ex_date,
                       payload->>'toQuantity' AS to_quantity, payload#>>'{before,holdings}' AS before, payload#>>'{computed,holdings}' AS computed,
                       payload#>>'{applied,holdings}' AS applied, payload->>'reason' AS reason, payload->>'closedTradeDates' AS closed
                FROM public.audit_logs WHERE admin_id = ?""", adminId))
                .isEqualTo(Map.ofEntries(Map.entry("action", "STOCK_SPLIT_APPLY"), Map.entry("target_type", "STRATEGY"), Map.entry("target_id", strategyId),
                        Map.entry("split_id", splitId.toString()), Map.entry("ticker", "TQQQ"), Map.entry("ex_date", exDate.toString()), Map.entry("to_quantity", "2"),
                        Map.entry("before", "117"), Map.entry("computed", "234"), Map.entry("applied", "230"), Map.entry("reason", "증권사 수량에 맞춤"), Map.entry("closed", "[]")));
        assertThat(jdbc.queryForObject("SELECT payload::text FROM public.audit_logs WHERE admin_id = ?", String.class, adminId)).doesNotContain("12345678");
    }

    @Test
    void 감사_기록이_실패하면_반영도_되돌린다() {
        service.applications(splitId);
        failAudit();

        assertThatThrownBy(this::apply).hasMessage("감사 저장 실패");

        assertThat(positions()).isEqualTo(1);
        assertThat(applicationStatus()).isEqualTo("PENDING");
        assertThat(audits()).isZero();
    }

    @Test
    void 감사_기록이_실패하면_끝수_대금도_되돌린다() {
        service.applications(splitId);
        apply();
        failAudit();

        assertThatThrownBy(() -> service.recordCashInLieu(adminId, splitId, strategyId, new BigDecimal("12.34"))).hasMessage("감사 저장 실패");

        assertThat(positions()).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT cash_in_lieu FROM trading.strategy_split_application WHERE strategy_id = ?", BigDecimal.class, strategyId)).isNull();
    }

    // 시세 보정은 감사 기록까지 커밋된 뒤 트랜잭션 밖에서 돈다. 감사가 실패하면 등록도 시세 조회도 없다
    @Test
    void 등록은_감사와_함께_커밋한_뒤_시세를_맞춘다() {
        StockSplitRegisterRequest request = new StockSplitRegisterRequest(StrategyTicker.UPRO, exDate, BigDecimal.ONE, BigDecimal.TWO);
        AtomicInteger auditsAtProbe = new AtomicInteger(-1);
        AtomicBoolean inTransaction = new AtomicBoolean();
        when(marketData.probeSplits(anyCollection(), any())).thenAnswer(_ -> {
            inTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
            auditsAtProbe.set(audits());
            return Map.of();
        });
        clearInvocations(marketData);
        failAudit();
        assertThatThrownBy(() -> service.register(adminId, request)).hasMessage("감사 저장 실패");
        verifyNoInteractions(marketData);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM trading_ref.stock_split WHERE ticker = 'UPRO'", Integer.class)).isZero();

        reset(auditLogStore); // 실제 저장으로 되돌린다
        assertThat(service.register(adminId, request).split().ticker()).isEqualTo(StrategyTicker.UPRO);

        verify(marketData).probeSplits(anyCollection(), any());
        assertThat(auditsAtProbe).hasValue(1);
        assertThat(inTransaction).isFalse();
    }

    // 확정 전 값을 먼저 읽어도 잠근 뒤 새 값으로 저장하고 응답한다
    @Test
    void 확정과_해제는_이전_값을_감사에_남기고_새_현황을_준다() {
        var confirmed = service.confirm(adminId, splitId, new StockSplitConfirmRequest(exDate, BigDecimal.ONE, new BigDecimal("1.0005")));
        assertThat(confirmed.split().ratio().to()).isEqualByComparingTo("1.0005");
        assertThat(confirmed.pendingCount()).isEqualTo(1);
        assertThat(confirmed.effectiveAt()).isNotNull();
        assertThat(jdbc.queryForMap("SELECT payload#>>'{before,toQuantity}' AS before, payload#>>'{before,source}' AS source, payload->>'toQuantity' AS after FROM public.audit_logs WHERE admin_id = ?", adminId))
                .isEqualTo(Map.of("before", "2", "source", "CORPORATE_ACTION", "after", "1.0005"));

        assertThat(service.dismiss(adminId, splitId).pendingCount()).isZero();
        assertThat(audits()).isEqualTo(2);
    }

    // 잠금을 기다리는 동안 다른 요청이 커밋한 값이 실제로 덮어쓴 값이다
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void 확정과_해제의_이전_값은_잠근_뒤에_읽는다(boolean confirm) throws Exception {
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> deciding = transactionTemplate.execute(_ -> {
                jdbc.update("UPDATE trading_ref.stock_split SET to_quantity = 3, source = 'PRICE_CHECK' WHERE id = ?", splitId);
                Future<?> running = pool.submit(() -> confirm
                        ? service.confirm(adminId, splitId, new StockSplitConfirmRequest(exDate, BigDecimal.ONE, BigDecimal.TEN))
                        : service.dismiss(adminId, splitId));
                awaitRowWaiter(pool);
                return running;
            });
            deciding.get(20, TimeUnit.SECONDS);
        }
        assertThat(jdbc.queryForMap("SELECT payload#>>'{before,toQuantity}' AS ratio, payload#>>'{before,source}' AS source, payload#>>'{before,status}' AS status FROM public.audit_logs WHERE admin_id = ?", adminId))
                .isEqualTo(Map.of("ratio", "3", "source", "PRICE_CHECK", "status", "DETECTED"));
    }

    private void awaitRowWaiter(ExecutorService pool) {
        // pg_stat_activity는 트랜잭션 안에서 고정되므로 다른 스레드에서 읽는다
        Callable<Integer> waiters = () -> jdbc.queryForObject(
                "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'", Integer.class);
        try {
            for (int i = 0; i < 200; i++) {
                if (pool.submit(waiters).get() == 1) return;
                Thread.sleep(50);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        throw new IllegalStateException("잠금을 기다리는 요청이 없습니다.");
    }

    // 증권사 조회가 있는 목록은 트랜잭션을 열지 않는다
    @Test
    void 반영_상태_조회는_트랜잭션_밖에서_돈다() {
        AtomicBoolean inTransaction = new AtomicBoolean();
        doAnswer(inv -> {
            inTransaction.compareAndSet(false, TransactionSynchronizationManager.isActualTransactionActive());
            return session(inv.<LocalDate>getArgument(0).minusDays(1));
        }).when(calendar).findSession(any());

        assertThat(service.applications(splitId)).singleElement().satisfies(view -> assertThat(view.computed().holdings()).isEqualByComparingTo("234"));

        assertThat(inTransaction).isFalse();
    }
}
