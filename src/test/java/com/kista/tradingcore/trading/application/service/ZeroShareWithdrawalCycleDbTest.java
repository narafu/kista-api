package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.adapter.out.persistence.DetailColumnsDualWriteDbTest;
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
import static org.mockito.Mockito.when;

// 무한매수·PRIVACY 전량 주식 인출(0주) 뒤 마감 리포트가 사이클을 닫지 않고 이어가는지 실 DB로 검증.
// 인출은 최신 포지션 행을 제자리 갱신하므로 다음 리포트의 "직전 보유" 판정(CyclePositionPersistor)이 0주를 본다 → 청산으로 오인하지 않아야 한다.
// 이어간 뒤 다시 사서 실제로 전량 매도하면 그때는 사이클이 정상적으로 닫히는지도 함께 본다.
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
    @EnumSource(value = StrategyType.class, names = {"INFINITE", "PRIVACY"})
    @DisplayName("전량 주식 인출 → 다음 마감 리포트는 사이클을 닫지 않고, 다시 산 뒤 전량 매도하면 그때 닫는다")
    void zeroShareWithdrawal_keepsCycleOpen_untilRealLiquidation(StrategyType type) {
        seed(type);
        CycleRotationService rotation = mock(CycleRotationService.class);
        CyclePositionPersistor persistor = persistor(rotation);

        // 1) 보유 10주 전량 인출 — 실제 인출 서비스 경로(사이클 잠금·약정 검사·제자리 갱신·리버스 해제)
        new TransactionTemplate(txManager).executeWithoutResult(s ->
                ledgerService().withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10), null));

        CyclePosition afterWithdraw = cyclePositionStore.findLatestOne(cycleId).orElseThrow();
        assertThat(afterWithdraw.id()).isEqualTo(firstPositionId); // append가 아니라 제자리 갱신
        assertThat(afterWithdraw.holdings()).isEqualByComparingTo("0");
        assertThat(afterWithdraw.avgPrice()).isNull();
        assertThat(cycleRow("start_amount", BigDecimal.class)).isEqualByComparingTo("550.00"); // 1000 − 평단 45 × 10
        if (type == StrategyType.INFINITE) {
            assertThat(latestReverseMode()).isFalse(); // 리버스모드였던 행을 일반 모드로
        }

        // 2) 그날 마감 리포트 — 체결 없음, 보유 0. 직전 행도 0주이므로 청산으로 보지 않는다
        persistor.saveCyclePosition(DAY1, new AccountBalance(0, null, new BigDecimal("500.00")), ctx(type), PRICE, null);

        assertThat(cycleEnded()).isFalse();
        verify(rotation, never()).rotate(any(), any(), any(), any(), any(), any());
        assertThat(positionCount()).isEqualTo(2);
        if (type == StrategyType.INFINITE) {
            assertThat(latestReverseMode()).isFalse(); // 0주에서 리버스모드로 다시 들어가지 않는다
        }

        // 3) 다음 날 같은 사이클에서 다시 매수 — 여전히 진행 중
        backdatePositions();
        persistor.saveCyclePosition(DAY1.plusDays(1), new AccountBalance(3, new BigDecimal("40.00"), new BigDecimal("380.00")),
                ctx(type), new BigDecimal("40.00"), null);
        assertThat(cycleEnded()).isFalse();

        // 4) 그다음 날 전량 매도 — 직전 보유 3주 → 0주라 이번에는 사이클 종료와 재시작 정책이 돈다
        backdatePositions();
        persistor.saveCyclePosition(DAY1.plusDays(2), new AccountBalance(0, null, new BigDecimal("515.00")),
                ctx(type), new BigDecimal("45.00"), null);
        assertThat(cycleEnded()).isTrue();
        assertThat(cycleRow("end_amount", BigDecimal.class)).isEqualByComparingTo("515.00");
        verify(rotation, times(1)).rotate(any(), any(), any(), any(), any(), any());
    }

    // 계좌·전략·버전·사이클 + 보유 10주(평단 45) 시작 포지션. 무한매수는 리버스모드 진행 중으로 둔다
    private void seed(StrategyType type) {
        jdbcTemplate.update(
                "INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), now())",
                accountId, userId, "테스트계좌", "TOSS", "74420614", "01", "key", "secret");
        jdbcTemplate.update(
                "INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_auto_start, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, now(), now())",
                strategyId, accountId, type.name(), "SOXL", "ACTIVE", false);
        jdbcTemplate.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, ?, now())",
                versionId, strategyId, 1);
        jdbcTemplate.update(
                "INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) VALUES (?, ?, ?, ?, 0, ?, now() - interval '10 days')",
                cycleId, strategyId, versionId, new BigDecimal("1000.00"), DAY1.minusDays(10));
        jdbcTemplate.update(
                "INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, closing_price, avg_price, holdings, created_at) VALUES (?, ?, ?, ?, ?, ?, now() - interval '5 days')",
                firstPositionId, cycleId, new BigDecimal("500.00"), PRICE, new BigDecimal("45.00"), new BigDecimal("10"));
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
                mock(MarketCalendarPort.class), FixedClockTestConfig.FIXED, mock(ApplicationEventPublisher.class),
                TestCycleOrderComputers.kinds(cyclePositionStore, mock(StrategyStore.class),
                        mock(StrategyCycleStore.class), orderStore, mock(MarketDataClient.class),
                        mock(MarketCalendarPort.class)));
    }

    private CyclePositionPersistor persistor(CycleRotationService rotation) {
        return new CyclePositionPersistor(cyclePositionStore, mock(StrategyStore.class),
                strategyCycleStore, rotation, mock(VrCycleRolloverService.class), batchRunStore,
                new TransactionTemplate(txManager));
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
    @DisplayName("무한매수 리버스모드 중 전량 주식 인출 — 최종 저장값(포지션·리버스모드·시작 금액)이 저장 순서 변경 전과 같다")
    void zeroShareWithdrawal_infinite_storedRowsSameAsBeforeReorder() {
        seed(StrategyType.INFINITE);

        new TransactionTemplate(txManager).executeWithoutResult(s ->
                ledgerService().withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10), null));

        // 기대값은 deploy/1230-am(저장 순서 변경 전)에서 같은 시드·같은 인출로 뽑은 덤프
        assertThat(dumpStoredRows()).isEqualTo(EXPECTED_AFTER_ZERO_SHARE_WITHDRAWAL);
    }

    @org.junit.jupiter.api.Test
    @DisplayName("무한매수 전량 주식 인출 중 뒤 단계가 실패하면 리버스모드 해제·잔고·시작 금액이 모두 롤백된다")
    void zeroShareWithdrawal_infinite_rollsBackReverseModeRelease_whenLaterStepFails() {
        seed(StrategyType.INFINITE);
        String before = dumpStoredRows();
        StrategyCycleStore failingEventStore = spy(AopTestUtils.<StrategyCycleStore>getTargetObject(strategyCycleStore)); // 트랜잭션 프록시는 spy로 감쌀 수 없다
        doThrow(new IllegalStateException("이력 저장 실패")).when(failingEventStore).saveCapitalEvent(any());

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> new TransactionTemplate(txManager).executeWithoutResult(s ->
                        ledgerService(failingEventStore).withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10), null)))
                .isInstanceOf(IllegalStateException.class);

        assertThat(dumpStoredRows()).isEqualTo(before);
        assertThat(latestReverseMode()).isTrue();
        assertThat(cyclePositionStore.findLatestOne(cycleId).orElseThrow().holdings()).isEqualByComparingTo("10");
    }

    private static final String EXPECTED_AFTER_ZERO_SHARE_WITHDRAWAL = """
            strategy_cycle {end_amount=null, end_date=null, open_amount=0.00, start_amount=550.00, start_date=2025-12-27}
            cycle_position {avg_price=null, closing_price=45.00, deposit=500.00, holdings=0E-8}
            cycle_position_infinite {is_reverse_mode=false}
            """;

    // 저장값 덤프(행 id·FK·시각 열 제외) — 사이클·포지션·리버스모드 행. 부모에 접힌 상세 컬럼(V32)은 열에서 빼고 옛 테이블과의 일치로 확인한다
    private static final String[][] DUMP_TABLES = {
            {"strategy_cycle", "SELECT t.start_amount, t.open_amount, t.end_amount, t.start_date, t.end_date FROM trading.strategy_cycle t WHERE t.strategy_id = ?"},
            {"cycle_position", "SELECT t.deposit, t.closing_price, t.avg_price, t.holdings FROM trading.cycle_position t JOIN trading.strategy_cycle sc ON sc.id = t.strategy_cycle_id WHERE sc.strategy_id = ? ORDER BY t.created_at"},
            {"cycle_position_infinite", "SELECT t.* FROM trading.cycle_position_infinite t JOIN trading.cycle_position cp ON cp.id = t.cycle_position_id JOIN trading.strategy_cycle sc ON sc.id = cp.strategy_cycle_id WHERE sc.strategy_id = ?"}};

    private String dumpStoredRows() {
        // 부모에 접힌 상세 컬럼은 옛 상세 테이블과 같다(상세 없는 종류는 NULL)
        assertThat(DetailColumnsDualWriteDbTest.MISMATCH_COUNTS).allSatisfy(sql -> assertThat(jdbcTemplate.queryForObject(sql, Integer.class)).isZero());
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
