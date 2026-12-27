package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.shared.support.DataJpaTestBase;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;

// 포지션·상세·리포트 마커 원자성 — markReported(JdbcTemplate)가 JPA 트랜잭션에 합류해 함께 롤백되는지 실 DB로 검증.
// 테스트 트랜잭션을 끄고(NOT_SUPPORTED) persistor의 TransactionOperations가 유일한 경계가 되게 한다. 커밋된 행은 계좌 삭제(FK CASCADE)로 정리.
@Execution(ExecutionMode.SAME_THREAD)
@Import(CyclePositionPersistorDbTest.AdaptersConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class CyclePositionPersistorDbTest extends DataJpaTestBase {

    // 실제 어댑터 3종(package-private이라 이름 필터로 스캔)
    @org.springframework.boot.test.context.TestConfiguration
    @ComponentScan(basePackages = "com.kista.tradingcore.trading.adapter.out.persistence", useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = {
                    ".*\\.CyclePositionStore",
                    ".*\\.TradingBatchRunStore", ".*\\.StrategyStore",
                    ".*\\.StrategyCycleStore"}))
    static class AdaptersConfig {
    }

    static final LocalDate TODAY = LocalDate.of(2026, 6, 29);

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired PlatformTransactionManager txManager;
    @Autowired CyclePositionStore cyclePositionStore;
    @Autowired TradingBatchRunStore batchRunStore;
    @Autowired StrategyCycleStore strategyCycleStore;
    @Autowired StrategyStore strategyStore;

    private UUID accountId;
    private UUID strategyId;
    private UUID cycleId;

    @BeforeEach
    void setUp() {
        accountId = UUID.randomUUID();
        strategyId = UUID.randomUUID();
        cycleId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), now())",
                accountId, UUID.randomUUID(), "테스트계좌", "TOSS", "74420614", "01", "key", "secret");
        jdbcTemplate.update(
                "INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_auto_start, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, now(), now())",
                strategyId, accountId, "INFINITE", "SOXL", "ACTIVE", false);
        jdbcTemplate.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, ?, now())",
                versionId, strategyId, 1);
        jdbcTemplate.update(
                "INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) VALUES (?, ?, ?, ?, 0, ?, now())",
                cycleId, strategyId, versionId, new BigDecimal("1000.00"), TODAY);
    }

    @AfterEach
    void tearDown() {
        jdbcTemplate.update("DELETE FROM trading.trading_batch_report WHERE strategy_id = ?", strategyId);
        jdbcTemplate.update("DELETE FROM trading.accounts WHERE id = ?", accountId); // strategy 이하 FK CASCADE
    }

    @Test
    void saveCyclePosition_rollsBackPositionAndDetail_whenMarkReportedFails() {
        // 실 어댑터의 INSERT 실행 후 예외 — 마커 행이 이미 쓰인 뒤 실패해도 position·detail과 함께 롤백돼야 한다
        TradingBatchRunStore failing = spy(batchRunStore);
        doAnswer(inv -> {
            inv.callRealMethod();
            throw new IllegalStateException("주입된 실패");
        }).when(failing).markReported(any(), any());

        assertThatThrownBy(() -> persistor(failing).saveCyclePosition(TODAY, balance(), ctx(), new BigDecimal("50.00"), null, latest()))
                .isInstanceOf(IllegalStateException.class);

        assertThat(count("trading.cycle_position WHERE strategy_cycle_id = ?", cycleId)).isZero();
        assertThat(count("trading.trading_batch_report WHERE strategy_id = ?", strategyId)).isZero();
    }

    @Test
    void saveCyclePosition_commitsPositionDetailAndMarker_whenAllSucceed() {
        persistor(batchRunStore).saveCyclePosition(TODAY, balance(), ctx(), new BigDecimal("50.00"), null, latest());

        assertThat(count("trading.cycle_position WHERE strategy_cycle_id = ?", cycleId)).isEqualTo(1);
        assertThat(count("trading.cycle_position WHERE strategy_cycle_id = ? AND reverse_mode IS NOT NULL", cycleId)).isEqualTo(1);
        assertThat(count("trading.trading_batch_report WHERE strategy_id = ?", strategyId)).isEqualTo(1);
    }

    @Test
    void saveCyclePosition_rollsBackPositionAndMarker_whenMarkEndedFails() {
        // 직전 보유 이력 + 이번 청산(holdings=0) — markEnded가 마커와 같은 트랜잭션이므로 실패 시 포지션·마커도 롤백돼야 한다
        jdbcTemplate.update("INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, holdings, created_at) VALUES (?, ?, ?, ?, now() - interval '1 hour')",
                UUID.randomUUID(), cycleId, new BigDecimal("500.00"), new BigDecimal("5"));
        StrategyCycleStore failingCycles = mock(StrategyCycleStore.class);
        doAnswer(inv -> { throw new IllegalStateException("주입된 실패"); }).when(failingCycles).markEnded(any(), any(), any());

        assertThatThrownBy(() -> persistor(batchRunStore, failingCycles).saveCyclePosition(TODAY,
                new AccountBalance(0, null, new BigDecimal("1050.00")), ctx(), new BigDecimal("50.00"), null, latest()))
                .isInstanceOf(IllegalStateException.class);

        assertThat(count("trading.cycle_position WHERE strategy_cycle_id = ?", cycleId)).isEqualTo(1); // 사전 삽입 행만 남음
        assertThat(count("trading.trading_batch_report WHERE strategy_id = ?", strategyId)).isZero();
    }

    @Test
    @DisplayName("CQ-38: 마커 커밋 뒤 rotate가 던지면 예외가 전파되고 포지션·종료·마커는 커밋된 채 남는다 — 원장 보존, PAUSE는 rotate가 책임진다")
    void saveCyclePosition_keepsCommittedEndAndMarker_whenRotateThrowsAfterCommit_cq38() {
        jdbcTemplate.update("INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, holdings, created_at) VALUES (?, ?, ?, ?, now() - interval '1 hour')",
                UUID.randomUUID(), cycleId, new BigDecimal("500.00"), new BigDecimal("5"));
        CycleRotationService rotation = mock(CycleRotationService.class);
        doAnswer(inv -> { throw new IllegalStateException("rotate 주입된 실패"); })
                .when(rotation).rotate(any(), any(), any(), any(), any(), any());

        assertThatThrownBy(() -> persistor(batchRunStore, strategyCycleStore, rotation).saveCyclePosition(TODAY,
                new AccountBalance(0, null, new BigDecimal("1050.00")), ctx(), new BigDecimal("50.00"), null, latest()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("rotate");

        // 커밋된 상태: 청산 스냅샷(사전 1 + 신규 1), 사이클 종료일·종료금액, 리포트 마커
        assertThat(count("trading.cycle_position WHERE strategy_cycle_id = ?", cycleId)).isEqualTo(2);
        assertThat(count("trading.strategy_cycle WHERE id = ? AND end_date IS NOT NULL AND end_amount IS NOT NULL", cycleId)).isEqualTo(1);
        assertThat(count("trading.trading_batch_report WHERE strategy_id = ?", strategyId)).isEqualTo(1);
    }

    @Test
    @DisplayName("자동 시작이 꺼진 전략은 청산하면 바깥 트랜잭션 없이도 사이클 종료와 함께 PAUSED가 저장된다")
    void saveCyclePosition_pausesStrategy_whenAutoStartOff() {
        jdbcTemplate.update("INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, holdings, created_at) VALUES (?, ?, ?, ?, now() - interval '1 hour')",
                UUID.randomUUID(), cycleId, new BigDecimal("500.00"), new BigDecimal("5"));
        // 정지 저장 경로만 실 어댑터 — 자동 시작 꺼짐은 나머지 협력자를 부르지 않는다
        CycleRotationService rotation = new CycleRotationService(strategyStore, cyclePositionStore, mock(CycleSnapshotCreator.class),
                mock(ApplicationEventPublisher.class), mock());

        persistor(batchRunStore, strategyCycleStore, rotation).saveCyclePosition(TODAY,
                new AccountBalance(0, null, new BigDecimal("1050.00")), ctx(CycleRestartPolicy.STOP), new BigDecimal("50.00"), null, latest());

        assertThat(count("trading.strategy_cycle WHERE id = ? AND end_date IS NOT NULL", cycleId)).isEqualTo(1);
        assertThat(count("trading.strategy WHERE id = ? AND status = 'PAUSED'", strategyId)).isEqualTo(1);
    }

    // 주식분할 반영이 리포트를 기다리지 않고 그날을 닫은 경우 — 분할 전 잔고로 환산한 원장을 덮지 않는다
    @Test
    void 이미_닫은_거래일이면_원장을_쓰지_않는다() {
        batchRunStore.markReported(TODAY, ctx().strategy().id());
        int before = jdbcTemplate.queryForObject("SELECT count(*) FROM trading.cycle_position", Integer.class);

        assertThatThrownBy(() -> persistor(batchRunStore).saveCyclePosition(TODAY, balance(), ctx(), new BigDecimal("50.00"), null, latest()))
                .isInstanceOf(IllegalStateException.class).hasMessage("이미 리포트를 끝낸 거래일이라 원장을 쓰지 않았습니다.");

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM trading.cycle_position", Integer.class)).isEqualTo(before);
    }

    // 리포트가 잔고를 읽은 최신 원장 행
    private CyclePosition latest() {
        return cyclePositionStore.findLatestOne(cycleId).orElse(null);
    }

    private CyclePositionPersistor persistor(TradingBatchRunStore batchRun) {
        return persistor(batchRun, mock(StrategyCycleStore.class));
    }

    private CyclePositionPersistor persistor(TradingBatchRunStore batchRun, StrategyCycleStore cycles) {
        return persistor(batchRun, cycles, mock(CycleRotationService.class));
    }

    private CyclePositionPersistor persistor(TradingBatchRunStore batchRun, StrategyCycleStore cycles,
                                             CycleRotationService rotation) {
        return new CyclePositionPersistor(cyclePositionStore, mock(StrategyStore.class),
                cycles, rotation,
                mock(VrCycleRolloverService.class), batchRun, new TransactionTemplate(txManager), mock(SplitGuard.class));
    }

    private AccountBalance balance() {
        return new AccountBalance(10, new BigDecimal("45.00"), new BigDecimal("1000.00")); // 보유 있음 — 사이클 종료·rotation 미발동
    }

    private BatchContext ctx() {
        return ctx(aStrategy().build().cycleRestart());
    }

    private BatchContext ctx(CycleRestartPolicy cycleRestart) {
        Strategy strategy = aStrategy().id(strategyId).accountId(accountId).cycleRestart(cycleRestart).build();
        StrategyCycle cycle = aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("1000.00"))
                .startDate(TODAY)
                .createdAt(Instant.now())
                .build();
        return new BatchContext(strategy, cycle, TradingFixtures.tradingAccount(accountId, UUID.randomUUID()),
                TradingFixtures.tradingUserProfile(UUID.randomUUID()));
    }

    private Integer count(String fromWhere, UUID id) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM " + fromWhere, Integer.class, id);
    }
}
