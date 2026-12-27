package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.support.DataJpaTestBase;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.InfiniteCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.PrivacyCycleOrderStrategy;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.CyclePositionInfiniteDetail;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.WithdrawCapitalCommand;
import com.kista.tradingcore.trading.application.event.CycleCompletedEvent;
import com.kista.tradingcore.trading.application.event.NewCycleStartedEvent;
import com.kista.tradingcore.trading.application.event.CycleRotationFailedEvent;
import com.kista.tradingcore.trading.application.event.StrategyCapitalChangedEvent;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// 전량 주식 인출(0주) 뒤 사이클 처리를 실 DB로 검증.
// 무한매수는 인출 트랜잭션이 사이클을 끝내고 커밋 뒤 재시작 정책으로 새 사이클을 연다 — 다음 마감 리포트는 새 사이클의 0회차로 돈다(2026-12-26 결정).
// PRIVACY는 사이클을 유지한다 — 인출은 최신 포지션 행을 제자리 갱신하므로 다음 리포트의 "직전 보유" 판정(CyclePositionPersistor)이 0주를 본다 → 청산으로 오인하지 않아야 하고,
// 이어간 뒤 다시 사서 실제로 전량 매도하면 그때는 사이클이 정상적으로 닫힌다.
@Execution(ExecutionMode.SAME_THREAD)
@Import(ZeroShareWithdrawalCycleDbTest.AdaptersConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ZeroShareWithdrawalCycleDbTest extends DataJpaTestBase {

    @org.springframework.boot.test.context.TestConfiguration
    @ComponentScan(basePackages = "com.kista.tradingcore.trading.adapter.out.persistence", useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = {
                    ".*\\.CyclePositionStore",
                    ".*\\.TradingBatchRunStore", ".*\\.StrategyStore",
                    ".*\\.StrategyCycleStore"}))
    static class AdaptersConfig {
    }

    // 인출 시각은 FixedClockTestConfig.FIXED(KST 2026-01-06 12:00, 마감 리포트 창 밖), 리포트는 그날부터 하루씩
    static final LocalDate DAY1 = LocalDate.of(2026, 1, 6);
    static final BigDecimal PRICE = new BigDecimal("45.00");

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired PlatformTransactionManager txManager;
    @Autowired CyclePositionStore cyclePositionStore;
    @Autowired TradingBatchRunStore batchRunStore;
    @Autowired StrategyCycleStore strategyCycleStore;
    @Autowired StrategyStore strategyStore;

    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final UUID strategyId = UUID.randomUUID();
    private final UUID versionId = UUID.randomUUID();
    private final UUID cycleId = UUID.randomUUID();
    private final UUID firstPositionId = UUID.randomUUID();

    @AfterEach
    void tearDown() {
        jdbcTemplate.update("DELETE FROM trading.trading_batch_report WHERE strategy_id = ?", strategyId);
        jdbcTemplate.update("DELETE FROM trading.accounts WHERE id = ?", accountId); // strategy 이하 FK CASCADE
    }

    @ParameterizedTest
    @EnumSource(value = StrategyType.class, names = {"PRIVACY"})
    @DisplayName("PRIVACY 전량 주식 인출 → 다음 마감 리포트는 사이클을 닫지 않고, 다시 산 뒤 전량 매도하면 그때 닫는다")
    void zeroShareWithdrawal_keepsCycleOpen_untilRealLiquidation(StrategyType type) {
        seed(type);
        CycleRotationService rotation = mock(CycleRotationService.class);
        CyclePositionPersistor persistor = persistor(rotation);

        // 1) 보유 10주 전량 인출 — 실제 인출 서비스 경로(사이클 잠금·약정 검사·제자리 갱신)
        new TransactionTemplate(txManager).executeWithoutResult(s ->
                assertThat(ledgerService().withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10), null)).isEmpty());

        CyclePosition afterWithdraw = cyclePositionStore.findLatestOne(cycleId).orElseThrow();
        assertThat(afterWithdraw.id()).isEqualTo(firstPositionId); // append가 아니라 제자리 갱신
        assertThat(afterWithdraw.holdings()).isEqualByComparingTo("0");
        assertThat(afterWithdraw.avgPrice()).isNull();
        assertThat(cycleRow("start_amount", BigDecimal.class)).isEqualByComparingTo("550.00"); // 1000 − 평단 45 × 10
        if (type == StrategyType.INFINITE) {
            assertThat(latestReverseMode()).isFalse(); // 리버스모드였던 행을 일반 모드로
        }

        // 2) 그날 마감 리포트 — 체결 없음, 보유 0. 직전 행도 0주이므로 청산으로 보지 않는다
        persistor.saveCyclePosition(DAY1, new AccountBalance(0, null, new BigDecimal("500.00")), ctx(type), PRICE, null, latest());

        assertThat(cycleEnded()).isFalse();
        verify(rotation, never()).rotate(any(), any(), any(), any(), any(), any());
        assertThat(positionCount()).isEqualTo(2);
        if (type == StrategyType.INFINITE) {
            assertThat(latestReverseMode()).isFalse(); // 0주에서 리버스모드로 다시 들어가지 않는다
        }

        // 3) 다음 날 같은 사이클에서 다시 매수 — 여전히 진행 중
        backdatePositions();
        persistor.saveCyclePosition(DAY1.plusDays(1), new AccountBalance(3, new BigDecimal("40.00"), new BigDecimal("380.00")),
                ctx(type), new BigDecimal("40.00"), null, latest());
        assertThat(cycleEnded()).isFalse();

        // 4) 그다음 날 전량 매도 — 직전 보유 3주 → 0주라 이번에는 사이클 종료와 재시작 정책이 돈다
        backdatePositions();
        persistor.saveCyclePosition(DAY1.plusDays(2), new AccountBalance(0, null, new BigDecimal("515.00")),
                ctx(type), new BigDecimal("45.00"), null, latest());
        assertThat(cycleEnded()).isTrue();
        assertThat(cycleRow("end_amount", BigDecimal.class)).isEqualByComparingTo("515.00");
        verify(rotation, times(1)).rotate(any(), any(), any(), any(), any(), any());
    }

    @org.junit.jupiter.api.Test
    @DisplayName("무한매수 전량 주식 인출 → 그 자리에서 사이클 종료(종료 원장 = 남은 예수금), 새 사이클 시드 = 재투자 비율 반영, 다음 마감 리포트는 새 사이클 0회차")
    void zeroShareWithdrawal_infinite_endsCycleAndNextReportRunsNewCycle() {
        // 시작 금액 1,000, 예수금 5,000, 10주(평단 45) — 수익 난 사이클, 재투자 50%
        seed(StrategyType.INFINITE, new BigDecimal("5000.00"), true, 50);
        List<Object> events = new java.util.ArrayList<>();
        ApplicationEventPublisher publisher = events::add;
        CycleRotationService rotation = rotation();
        FullWithdrawalCycleRestarter restarter = restarter(rotation, publisher);

        // 1) 전량 인출 — CapitalAdjustmentService와 같은 순서: 원장 트랜잭션 커밋 뒤 새 사이클
        StrategyCycle ended = new TransactionTemplate(txManager).execute(s ->
                ledgerService().withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10), null)).orElseThrow();
        assertThat(ended.id()).isEqualTo(cycleId);
        assertThat(cycleEnded()).isTrue();
        assertThat(cycleRow("end_amount", BigDecimal.class)).isEqualByComparingTo("5000.00");
        assertThat(cycleRow("end_date", LocalDate.class)).isEqualTo(DAY1); // 오늘 KST
        assertThat(cycleRow("start_amount", BigDecimal.class)).isEqualByComparingTo("550.00"); // 1000 − 평단 45 × 10
        List<Object> deferred = restarter.restart(TradingFixtures.tradingAccount(accountId, userId), ended);
        assertThat(events).hasOnlyElementsOfType(StrategyCapitalChangedEvent.class); // 계좌 락 안에서는 알림을 발행하지 않는다
        restarter.publish(strategyId, deferred);

        StrategyCycle next = strategyCycleStore.requireLatestByStrategyId(strategyId);
        assertThat(next.id()).isNotEqualTo(cycleId);
        assertThat(next.isEnded()).isFalse();
        // 다음 시드 = 시작 금액 550 + 수익(5,000 − 550) × 50% = 2,775 (마감 리포트 청산과 같은 nextSeed)
        assertThat(next.startAmount()).isEqualByComparingTo("2775.00");
        CyclePosition start = cyclePositionStore.findLatestOne(next.id()).orElseThrow();
        assertThat(start.holdings()).isEqualByComparingTo("0");
        assertThat(start.deposit()).isEqualByComparingTo("2775.00");
        // 완료·새 사이클 알림은 한 번씩, 이 순서로
        assertThat(events).filteredOn(e -> e instanceof CycleCompletedEvent || e instanceof NewCycleStartedEvent)
                .extracting(Object::getClass).containsExactly(CycleCompletedEvent.class, NewCycleStartedEvent.class);

        // 2) 그날 마감 리포트 — 새 사이클의 시작 스냅샷(0주) 위라 청산으로 보지 않고 0회차로 이어간다
        CycleRotationService guard = mock(CycleRotationService.class);
        persistor(guard).saveCyclePosition(DAY1, new AccountBalance(0, null, new BigDecimal("2775.00")), ctx(StrategyType.INFINITE),
                PRICE, null, latest());
        verify(guard, never()).rotate(any(), any(), any(), any(), any(), any());
        assertThat(strategyCycleStore.requireLatestByStrategyId(strategyId).id()).isEqualTo(next.id());
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM trading.cycle_position WHERE strategy_cycle_id = ?",
                Integer.class, next.id())).isEqualTo(2);
        assertThat(positionCount()).isEqualTo(1); // 끝난 사이클에는 더 쌓이지 않는다

        // 3) 다음 날 0회차 매수 체결 — 새 사이클 진행 중, 끝난 사이클은 그대로
        jdbcTemplate.update("UPDATE trading.cycle_position SET created_at = created_at - interval '1 day' WHERE strategy_cycle_id = ?", next.id());
        persistor(guard).saveCyclePosition(DAY1.plusDays(1), new AccountBalance(3, new BigDecimal("45.00"), new BigDecimal("2640.00")),
                ctx(StrategyType.INFINITE), PRICE, null, latest());
        assertThat(strategyCycleStore.requireLatestByStrategyId(strategyId).isEnded()).isFalse();
        assertThat(cycleRow("end_amount", BigDecimal.class)).isEqualByComparingTo("5000.00");
        assertThat(events).filteredOn(e -> e instanceof CycleCompletedEvent || e instanceof NewCycleStartedEvent).hasSize(2);
    }

    @org.junit.jupiter.api.Test
    @DisplayName("정지한 무한매수 전략 전량 주식 인출 → 사이클 종료만 남기고 새 사이클·알림은 없다(재개 때 연다)")
    void zeroShareWithdrawal_infinite_paused_endsOnly() {
        seed(StrategyType.INFINITE, new BigDecimal("5000.00"), true, 50);
        jdbcTemplate.update("UPDATE trading.strategy SET status = 'PAUSED' WHERE id = ?", strategyId);
        CycleRotationService rotation = mock(CycleRotationService.class);
        FullWithdrawalCycleRestarter restarter = restarter(rotation, mock(ApplicationEventPublisher.class));

        StrategyCycle ended = new TransactionTemplate(txManager).execute(s ->
                ledgerService().withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10), null)).orElseThrow();
        assertThat(restarter.restart(TradingFixtures.tradingAccount(accountId, userId), ended)).isEmpty();

        assertThat(cycleEnded()).isTrue();
        assertThat(strategyCycleStore.requireLatestByStrategyId(strategyId).id()).isEqualTo(cycleId); // 재개(reopenCycleIfEnded)가 이 종료 원장으로 연다
        verifyNoInteractions(rotation);
    }

    @org.junit.jupiter.api.Test
    @DisplayName("인출 커밋 뒤 재개가 먼저 새 사이클을 열었으면 물러난다 — 새 사이클 하나, 전략은 진행 중 그대로")
    void zeroShareWithdrawal_infinite_resumedFirst_keepsActive() {
        seed(StrategyType.INFINITE, new BigDecimal("5000.00"), true, 50);
        StrategyCycle ended = new TransactionTemplate(txManager).execute(s ->
                ledgerService().withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10), null)).orElseThrow();
        // 재개가 연 새 사이클(reopenCycleIfEnded와 같은 생성 경로), 전략은 ACTIVE
        new TransactionTemplate(txManager).executeWithoutResult(s ->
                snapshotCreator().createCycleAndSnapshot(strategyId, versionId, new BigDecimal("2775.00"), PRICE));
        UUID resumed = strategyCycleStore.requireLatestByStrategyId(strategyId).id();

        List<Object> deferred = restarter(rotation(), mock(ApplicationEventPublisher.class))
                .restart(TradingFixtures.tradingAccount(accountId, userId), ended);

        assertThat(deferred).isEmpty();
        assertThat(strategyCycleStore.requireLatestByStrategyId(strategyId).id()).isEqualTo(resumed);
        assertThat(strategyStatus()).isEqualTo("ACTIVE");
    }

    @org.junit.jupiter.api.Test
    @DisplayName("새 사이클 생성 실패 — 생성 트랜잭션은 롤백되고 정지는 따로 커밋된다(ACTIVE에 끝난 사이클만 남지 않는다)")
    void zeroShareWithdrawal_infinite_openFailure_pauses() {
        seed(StrategyType.INFINITE, new BigDecimal("5000.00"), true, 50);
        StrategyCycle ended = new TransactionTemplate(txManager).execute(s ->
                ledgerService().withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10), null)).orElseThrow();
        CycleSnapshotCreator failing = mock(CycleSnapshotCreator.class);
        // DB 제약 위반 — 트랜잭션이 중단돼 같은 트랜잭션에서는 정지도 남길 수 없는 경우
        when(failing.createCycleAndSnapshot(any(), any(), any(), any())).thenAnswer(_ ->
                jdbcTemplate.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, 1, now())", versionId, strategyId));

        List<Object> deferred = restarter(rotation(failing), mock(ApplicationEventPublisher.class))
                .restart(TradingFixtures.tradingAccount(accountId, userId), ended);

        assertThat(deferred).extracting(Object::getClass).containsExactly(CycleCompletedEvent.class,
                CycleRotationFailedEvent.class, TradingErrorEvent.class);
        assertThat(strategyStatus()).isEqualTo("PAUSED");
        assertThat(cycleEnded()).isTrue();
        assertThat(strategyCycleStore.requireLatestByStrategyId(strategyId).id()).isEqualTo(cycleId);
    }

    @org.junit.jupiter.api.Test
    @DisplayName("재개 트랜잭션이 끝난 사이클을 쥐고 있으면 커밋을 기다렸다가 물러난다 — 겹쳐 열다 정지하지 않는다")
    void zeroShareWithdrawal_infinite_waitsForConcurrentResume() throws Exception {
        seed(StrategyType.INFINITE, new BigDecimal("5000.00"), true, 50);
        StrategyCycle ended = new TransactionTemplate(txManager).execute(s ->
                ledgerService().withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10), null)).orElseThrow();
        java.util.concurrent.CountDownLatch opened = new java.util.concurrent.CountDownLatch(1);
        try (var pool = java.util.concurrent.Executors.newSingleThreadExecutor()) {
            var resume = pool.submit(() -> new TransactionTemplate(txManager).executeWithoutResult(s -> {
                strategyCycleStore.lockForUpdate(cycleId);
                snapshotCreator().createCycleAndSnapshot(strategyId, versionId, new BigDecimal("2775.00"), PRICE);
                opened.countDown();
                try {
                    Thread.sleep(500); // 커밋 전 — restart가 잠금에서 기다려야 한다
                } catch (InterruptedException e) {
                    throw new IllegalStateException(e);
                }
            }));
            opened.await();

            List<Object> deferred = restarter(rotation(), mock(ApplicationEventPublisher.class))
                    .restart(TradingFixtures.tradingAccount(accountId, userId), ended);

            resume.get();
            assertThat(deferred).isEmpty();
        }
        assertThat(strategyStatus()).isEqualTo("ACTIVE");
        assertThat(strategyCycleStore.requireLatestByStrategyId(strategyId).isEnded()).isFalse();
    }

    private FullWithdrawalCycleRestarter restarter(CycleRotationService rotation, ApplicationEventPublisher publisher) {
        return new FullWithdrawalCycleRestarter(strategyStore, strategyCycleStore, cyclePositionStore, rotation,
                new TransactionTemplate(txManager), publisher);
    }

    private CycleRotationService rotation() {
        return rotation(snapshotCreator());
    }

    private CycleRotationService rotation(CycleSnapshotCreator creator) {
        return new CycleRotationService(strategyStore, cyclePositionStore, creator, mock(ApplicationEventPublisher.class), strategies());
    }

    private CycleSnapshotCreator snapshotCreator() {
        return new CycleSnapshotCreator(strategyCycleStore, cyclePositionStore, strategyStore, mock(VrStrategyDetailService.class),
                FixedClockTestConfig.FIXED);
    }

    private String strategyStatus() {
        return jdbcTemplate.queryForObject("SELECT status FROM trading.strategy WHERE id = ?", String.class, strategyId);
    }

    // 계좌·전략·버전·사이클 + 보유 10주(평단 45) 시작 포지션. 무한매수는 리버스모드 진행 중으로 둔다
    private void seed(StrategyType type) {
        seed(type, new BigDecimal("500.00"), false, 100);
    }

    private void seed(StrategyType type, BigDecimal deposit, boolean autoStart, int reinvestPercent) {
        jdbcTemplate.update(
                "INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), now())",
                accountId, userId, "테스트계좌", "TOSS", "74420614", "01", "key", "secret");
        jdbcTemplate.update(
                "INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_auto_start, cycle_reinvest_percent, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, now(), now())",
                strategyId, accountId, type.name(), "SOXL", "ACTIVE", autoStart, reinvestPercent);
        jdbcTemplate.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, ?, now())",
                versionId, strategyId, 1);
        jdbcTemplate.update(
                "INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) VALUES (?, ?, ?, ?, 0, ?, now() - interval '10 days')",
                cycleId, strategyId, versionId, new BigDecimal("1000.00"), DAY1.minusDays(10));
        jdbcTemplate.update(
                "INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, closing_price, avg_price, holdings, created_at) VALUES (?, ?, ?, ?, ?, ?, now() - interval '5 days')",
                firstPositionId, cycleId, deposit, PRICE, new BigDecimal("45.00"), new BigDecimal("10"));
        if (type == StrategyType.INFINITE) {
            cyclePositionStore.saveInfiniteDetail(new CyclePositionInfiniteDetail(firstPositionId, true));
        }
    }

    // 실제 인출 서비스 — DB 포트는 실 어댑터, 주문·시세·달력·이벤트는 빈 목(체결 전 주문 없음, 리포트 창 밖)
    private CapitalLedgerService ledgerService() {
        return ledgerService(strategyCycleStore);
    }

    private CapitalLedgerService ledgerService(StrategyCycleStore strategyCycleStore) {
        AccountPort accountPort = mock(AccountPort.class);
        when(accountPort.requireOwnedAccount(accountId, userId)).thenReturn(TradingFixtures.stockAccount(accountId, userId));
        OrderStore orderStore = mock(OrderStore.class);
        return new CapitalLedgerService(strategyStore, accountPort, strategyCycleStore, cyclePositionStore, orderStore, batchRunStore,
                new StrategyLedgerBudget(cyclePositionStore, orderStore, batchRunStore, strategies()),
                mock(MarketCalendarPort.class), mock(SplitGuard.class), FixedClockTestConfig.FIXED, mock(ApplicationEventPublisher.class),
                TestCycleOrderComputers.kinds(cyclePositionStore, mock(StrategyStore.class),
                        mock(StrategyCycleStore.class), orderStore, mock(MarketDataClient.class),
                        mock(MarketCalendarPort.class)));
    }

    // 리포트가 잔고를 읽은 최신 원장 행
    private CyclePosition latest() {
        return cyclePositionStore.findLatestOne(strategyCycleStore.requireLatestByStrategyId(strategyId).id()).orElseThrow();
    }

    private CyclePositionPersistor persistor(CycleRotationService rotation) {
        return new CyclePositionPersistor(cyclePositionStore, mock(StrategyStore.class),
                strategyCycleStore, rotation, mock(VrCycleRolloverService.class), batchRunStore,
                new TransactionTemplate(txManager), mock(SplitGuard.class));
    }

    private static CycleOrderStrategies strategies() {
        return new CycleOrderStrategies(List.of(new InfiniteCycleOrderStrategy(null, null), new PrivacyCycleOrderStrategy(null)));
    }

    private BatchContext ctx(StrategyType type) {
        Strategy strategy = aStrategy().id(strategyId).accountId(accountId).type(type).build();
        StrategyCycle cycle = strategyCycleStore.requireLatestByStrategyId(strategyId);
        return new BatchContext(strategy, cycle, TradingFixtures.tradingAccount(accountId, userId),
                TradingFixtures.tradingUserProfile(userId));
    }

    // 하루가 지난 것으로 — 같은 테스트 안의 포지션 행 created_at 순서를 날짜 순서와 맞춘다
    private void backdatePositions() {
        jdbcTemplate.update("UPDATE trading.cycle_position SET created_at = created_at - interval '1 day' WHERE strategy_cycle_id = ?", cycleId);
    }

    private boolean latestReverseMode() {
        return cyclePositionStore.findLatestInfiniteDetails(cycleId, 1).getFirst().isReverseMode();
    }

    private boolean cycleEnded() {
        return cycleRow("end_date", LocalDate.class) != null;
    }

    private <T> T cycleRow(String column, Class<T> type) {
        return jdbcTemplate.queryForObject("SELECT " + column + " FROM trading.strategy_cycle WHERE id = ?", type, cycleId);
    }

    private Integer positionCount() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM trading.cycle_position WHERE strategy_cycle_id = ?", Integer.class, cycleId);
    }

    // ---- 03 T8: 무한매수 0주 인출의 리버스모드 해제 쓰기가 포지션 잔고 갱신 앞으로 옮겨졌다(같은 트랜잭션) — 최종 저장값과 실패 시 롤백을 고정한다

    @org.junit.jupiter.api.Test
    @DisplayName("무한매수 리버스모드 중 전량 주식 인출 — 최종 저장값(포지션·리버스모드·시작 금액, 사이클 종료)")
    void zeroShareWithdrawal_infinite_storedRowsSameAsBeforeReorder() {
        seed(StrategyType.INFINITE);

        new TransactionTemplate(txManager).executeWithoutResult(s ->
                ledgerService().withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10), null));

        // 기대값은 deploy/1230-am(저장 순서 변경 전)에서 같은 시드·같은 인출로 뽑은 덤프 + 2026-12-26 사이클 종료(end_amount = 남은 예수금, end_date = 오늘 KST)
        assertThat(dumpStoredRows()).isEqualTo(EXPECTED_AFTER_ZERO_SHARE_WITHDRAWAL);
    }

    @org.junit.jupiter.api.Test
    @DisplayName("무한매수 전량 주식 인출 중 뒤 단계가 실패하면 리버스모드 해제·잔고·시작 금액·사이클 종료가 모두 롤백된다")
    void zeroShareWithdrawal_infinite_rollsBackReverseModeRelease_whenLaterStepFails() {
        seed(StrategyType.INFINITE);
        String before = dumpStoredRows();
        StrategyCycleStore failingEventStore = spy(AopTestUtils.<StrategyCycleStore>getTargetObject(strategyCycleStore)); // 트랜잭션 프록시는 spy로 감쌀 수 없다
        doThrow(new IllegalStateException("이력 저장 실패")).when(failingEventStore).saveCapitalEvent(any());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new TransactionTemplate(txManager).executeWithoutResult(s ->
                        ledgerService(failingEventStore).withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10), null)))
                .isInstanceOf(IllegalStateException.class);

        assertThat(dumpStoredRows()).isEqualTo(before);
        assertThat(cycleEnded()).isFalse();
        assertThat(latestReverseMode()).isTrue();
        assertThat(cyclePositionStore.findLatestOne(cycleId).orElseThrow().holdings()).isEqualByComparingTo("10");
    }

    @org.junit.jupiter.api.Test
    @DisplayName("무한매수 전량 주식 인출 — 사이클 종료 뒤 단계가 실패해도 종료·잔고·시작 금액·이력이 함께 롤백된다")
    void zeroShareWithdrawal_infinite_rollsBackCycleEnd_whenStepAfterEndFails() {
        seed(StrategyType.INFINITE);
        String before = dumpStoredRows();
        StrategyCycleStore failingStore = spy(AopTestUtils.<StrategyCycleStore>getTargetObject(strategyCycleStore));
        // 잠금 전·후 재조회 두 번은 그대로, 종료 뒤 마지막 재조회에서 실패
        org.mockito.Mockito.doCallRealMethod().doCallRealMethod().doThrow(new IllegalStateException("재조회 실패"))
                .when(failingStore).requireLatestByStrategyId(strategyId);

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new TransactionTemplate(txManager).executeWithoutResult(s ->
                        ledgerService(failingStore).withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10), null)))
                .isInstanceOf(IllegalStateException.class).hasMessage("재조회 실패");

        verify(failingStore).markEnded(any(), any(), any());
        assertThat(dumpStoredRows()).isEqualTo(before);
        assertThat(cycleEnded()).isFalse();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM trading.cycle_capital_event WHERE strategy_cycle_id = ?",
                Integer.class, cycleId)).isZero();
    }

    private static final String EXPECTED_AFTER_ZERO_SHARE_WITHDRAWAL = """
            strategy_cycle {end_amount=500.00, end_date=2026-01-06, open_amount=0.00, start_amount=550.00, start_date=2025-12-27}
            cycle_position {avg_price=null, closing_price=45.00, deposit=500.00, holdings=0E-8}
            cycle_position_infinite {is_reverse_mode=false}
            """;

    // 저장값 덤프(행 id·FK·시각 열 제외) — 사이클·포지션·리버스모드 행. 포지션 행에 담긴 리버스모드는 값이 있을 때만 따로 한 줄로 낸다(이름은 기대 문자열을 뽑을 때의 테이블·열 이름)
    private static final String[][] DUMP_TABLES = {
            {"strategy_cycle", "SELECT t.start_amount, t.open_amount, t.end_amount, t.start_date, t.end_date FROM trading.strategy_cycle t WHERE t.strategy_id = ?"},
            {"cycle_position", "SELECT t.deposit, t.closing_price, t.avg_price, t.holdings FROM trading.cycle_position t JOIN trading.strategy_cycle sc ON sc.id = t.strategy_cycle_id WHERE sc.strategy_id = ? ORDER BY t.created_at"},
            {"cycle_position_infinite", "SELECT t.reverse_mode AS is_reverse_mode FROM trading.cycle_position t JOIN trading.strategy_cycle sc ON sc.id = t.strategy_cycle_id WHERE sc.strategy_id = ? AND t.reverse_mode IS NOT NULL ORDER BY t.created_at"}};

    private String dumpStoredRows() {
        StringBuilder sb = new StringBuilder();
        for (String[] t : DUMP_TABLES) {
            for (java.util.Map<String, Object> row : jdbcTemplate.queryForList(t[1], strategyId)) {
                java.util.TreeMap<String, Object> kept = new java.util.TreeMap<>();
                row.forEach((k, v) -> {
                    if (!k.equals("id") && !k.endsWith("_id") && !k.endsWith("_at")) kept.put(k, v);
                });
                sb.append(t[0]).append(' ').append(kept).append('\n');
            }
        }
        return sb.toString();
    }
}
