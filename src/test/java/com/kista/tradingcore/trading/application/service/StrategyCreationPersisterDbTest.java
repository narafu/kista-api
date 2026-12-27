package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.application.service.kind.CreationDraft;
import com.kista.tradingcore.trading.application.service.kind.StrategyKinds;
import com.kista.tradingcore.trading.application.service.kind.dca.DcaKind;
import com.kista.tradingcore.trading.application.service.kind.infinite.InfiniteKind;
import com.kista.tradingcore.trading.application.service.kind.privacy.PrivacyKind;
import com.kista.tradingcore.trading.application.service.kind.vr.VrKind;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.trading.adapter.out.persistence.DcaExecutionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StockSplitStore;
import com.kista.tradingcore.trading.domain.creation.ResolvedCreation;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.tradingcore.trading.domain.creation.VrRampParams;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.support.DataJpaTestBase;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.tradingcore.support.TradingFixtures;

// 전략 등록 저장 5단계 원자성 — 마지막 단계 실패 시 앞선 strategy·version·cycle·position이 남지 않는지 실 DB로 검증.
// 테스트 트랜잭션을 끄고(NOT_SUPPORTED) persister의 @Transactional이 유일한 경계가 되게 한다 — 테스트 트랜잭션 안에서 실패시키면
// 어차피 테스트 종료 롤백으로 지워져 원자성을 증명하지 못한다. 커밋된 행은 @AfterEach에서 계좌 삭제(FK CASCADE)로 정리.
@Execution(ExecutionMode.SAME_THREAD)
@Import({StrategyCreationPersisterDbTest.PersisterTestConfig.class})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class StrategyCreationPersisterDbTest extends DataJpaTestBase {

    // persister + 실제 Store 3종(생성자가 package-private이라 이름 필터로 스캔)
    @TestConfiguration
    @Import({StrategyCreationPersister.class, StrategyKinds.class, InfiniteKind.class, VrKind.class, PrivacyKind.class, DcaKind.class})
    @ComponentScan(basePackages = "com.kista.tradingcore.trading.adapter.out.persistence", useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = {
                    ".*\\.StrategyStore", ".*\\.StrategyCycleStore", ".*\\.CyclePositionStore"}))
    static class PersisterTestConfig {
    }

    @Autowired StrategyCreationPersister persister;
    @Autowired JdbcTemplate jdbcTemplate;
    @MockitoSpyBean CyclePositionStore cyclePositionStore; // 마지막 저장 단계 — 실패 주입 지점
    @MockitoBean VrStrategyDetailService vrStrategyDetailService; // INFINITE 경로에선 미호출
    // 종류 핸들러의 주문 계획 입력용 의존 — 저장 경로에선 미호출
    @MockitoBean OrderStore orderStore;
    @MockitoBean MarketDataClient marketDataClient;
    @MockitoBean StockSplitStore stockSplitStore;
    @MockitoBean MarketCalendarPort marketCalendarPort;
    // DCA 상세 조회용 의존 — 저장 경로에선 미호출
    @MockitoBean DcaExecutionStore dcaExecutionStore;
    @MockitoBean DcaSummaryAssembler dcaSummaryAssembler;

    private UUID accountId;

    @BeforeEach
    void setUp() {
        accountId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), now())",
                accountId, UUID.randomUUID(), "테스트계좌", "TOSS", "74420614", "01", "key", "secret");
    }

    @AfterEach
    void tearDown() {
        jdbcTemplate.update("DELETE FROM trading.accounts WHERE id = ?", accountId); // strategy 이하 FK CASCADE
    }

    @Test
    void persist_rollsBackAllRows_whenLastStepFails() {
        doThrow(new IllegalStateException("주입된 실패")).when(cyclePositionStore).saveInfiniteDetail(any());

        assertThatThrownBy(this::persistInfinite).isInstanceOf(IllegalStateException.class);

        assertThat(countStrategyRows()).isZero();
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM trading.strategy_cycle sc JOIN trading.strategy s ON s.id = sc.strategy_id WHERE s.account_id = ?",
                Integer.class, accountId)).isZero();
    }

    @Test
    void persist_commitsAllRows_whenEveryStepSucceeds() {
        persistInfinite();

        assertThat(countStrategyRows()).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM trading.cycle_position cp JOIN trading.strategy_cycle sc ON sc.id = cp.strategy_cycle_id JOIN trading.strategy s ON s.id = sc.strategy_id WHERE s.account_id = ?",
                Integer.class, accountId)).isEqualTo(1);
    }

    @Test
    void persist_dca_savesDcaRuleRowAndZeroPosition() {
        var config = TradingFixtures.dcaConfig(TradingFixtures.stockDcaRule(
                "11111111-1111-1111-1111-111111111111", OrderDirection.BUY, "300", OrderType.MOC));

        persister.persist(new CreationDraft(accountId, StrategyType.DCA, CycleRestartPolicy.STOP,
                new ResolvedCreation(StrategyTicker.UPRO, 20, null, null, null), null,
                BigDecimal.ZERO, BigDecimal.ZERO, null, null, BigDecimal.ZERO, BigDecimal.ZERO, null, LocalDate.now(), config));

        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM trading.strategy_dca_rule dv JOIN trading.strategy_version sv ON sv.id = dv.strategy_version_id JOIN trading.strategy s ON s.id = sv.strategy_id WHERE s.account_id = ?",
                Integer.class, accountId)).isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM trading.cycle_position cp JOIN trading.strategy_cycle sc ON sc.id = cp.strategy_cycle_id JOIN trading.strategy s ON s.id = sc.strategy_id WHERE s.account_id = ?",
                Integer.class, accountId)).isEqualTo(1);
    }

    // 03 T1 안전망 — 타입별 detail 저장 분기(INFINITE·VR·PRIVACY)가 StrategyKind로 옮겨진 뒤에도 같은 행을 남기는지 고정
    @Test
    void persist_infinite_savesVersionDetailRowAndPositionDetail() {
        persistInfinite();

        assertThat(jdbcTemplate.queryForObject(
                "SELECT sv.division_count FROM trading.strategy_version sv JOIN trading.strategy s ON s.id = sv.strategy_id WHERE s.account_id = ?",
                Integer.class, accountId)).isEqualTo(20);
        verify(cyclePositionStore).saveInfiniteDetail(argThat(d -> !d.isReverseMode()));
        verifyNoInteractions(vrStrategyDetailService);
    }

    @Test
    void persist_vr_delegatesVersionAndCycleDetailToVrService() {
        VrRampParams ramp = new VrRampParams(10, 52, 26, 20, new BigDecimal("1.00"), 26, 26, new BigDecimal("0.75"));
        StrategyVrDetail vrDetail = new StrategyVrDetail(UUID.randomUUID(), 2, new BigDecimal("15.00"), 250,
                10, 52, 26, 20, new BigDecimal("1.00"), 26, 26, new BigDecimal("0.75"));
        when(vrStrategyDetailService.saveVersionDetail(any(), any(), any(), any(), any())).thenReturn(vrDetail);

        persister.persist(new CreationDraft(accountId, StrategyType.VR, CycleRestartPolicy.STOP,
                new ResolvedCreation(StrategyTicker.TQQQ, 20, 2, new BigDecimal("15.00"), 250), ramp,
                new BigDecimal("3000"), BigDecimal.ZERO, null, null, new BigDecimal("3000"), new BigDecimal("3000"),
                new BigDecimal("2500"), LocalDate.now(), null));

        verify(vrStrategyDetailService).saveVersionDetail(any(), eq(2), eq(new BigDecimal("15.00")), eq(250), eq(ramp));
        verify(vrStrategyDetailService).saveInitialCycleDetail(any(), eq(new BigDecimal("2500")), eq(vrDetail));
        verify(cyclePositionStore, never()).saveInfiniteDetail(any());
        assertThat(countInfiniteVersions()).isZero();
        assertThat(countRows("trading.strategy_dca_rule", "strategy_version_id")).isZero();
    }

    @Test
    void persist_privacy_savesNoDetailRows() {
        persister.persist(new CreationDraft(accountId, StrategyType.PRIVACY, CycleRestartPolicy.STOP,
                new ResolvedCreation(StrategyTicker.SOXL, 20, null, null, null), null,
                new BigDecimal("1000"), BigDecimal.ZERO, null, null, new BigDecimal("1000"), new BigDecimal("1000"), null, LocalDate.now(), null));

        assertThat(countStrategyRows()).isEqualTo(1);
        assertThat(countInfiniteVersions()).isZero();
        assertThat(countRows("trading.strategy_dca_rule", "strategy_version_id")).isZero();
        verify(cyclePositionStore, never()).saveInfiniteDetail(any());
        verifyNoInteractions(vrStrategyDetailService);
    }

    @Test
    void persist_secondActiveStrategySameTicker_violatesUniqueIndex() {
        persistInfinite();

        assertThatThrownBy(this::persistInfinite)
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("uq_strategy_account_ticker_active");
        assertThat(countStrategyRows()).isEqualTo(1); // 두 번째 저장은 통째로 롤백
    }

    @Test
    void persist_sameTickerAllowed_whenExistingIsArchivedOrDeleted() {
        persistInfinite();
        jdbcTemplate.update("UPDATE trading.strategy SET status = 'ARCHIVED' WHERE account_id = ?", accountId);
        persistInfinite(); // 보관 전략은 인덱스 밖
        jdbcTemplate.update("UPDATE trading.strategy SET deleted_at = now() WHERE account_id = ? AND status = 'ACTIVE'", accountId);
        persistInfinite(); // 삭제 전략도 인덱스 밖

        assertThat(countStrategyRows()).isEqualTo(3);
    }

    private void persistInfinite() {
        persister.persist(new CreationDraft(accountId, StrategyType.INFINITE, CycleRestartPolicy.STOP,
                new ResolvedCreation(StrategyTicker.SOXL, 20, null, null, null), null,
                new BigDecimal("1000"), BigDecimal.ZERO, null, null, new BigDecimal("1000"), new BigDecimal("1000"), null, LocalDate.now(), null));
    }

    // 버전 단위 detail 테이블 행 수 (이 계좌 전략의 버전에 매달린 것만)
    private Integer countRows(String table, String versionColumn) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM " + table + " d JOIN trading.strategy_version sv ON sv.id = d."
                + versionColumn + " JOIN trading.strategy s ON s.id = sv.strategy_id WHERE s.account_id = ?", Integer.class, accountId);
    }

    // 분할 수(INFINITE 상세)가 있는 버전 수
    private Integer countInfiniteVersions() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM trading.strategy_version sv JOIN trading.strategy s ON s.id = sv.strategy_id "
                + "WHERE s.account_id = ? AND sv.division_count IS NOT NULL", Integer.class, accountId);
    }

    private Integer countStrategyRows() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM trading.strategy WHERE account_id = ?", Integer.class, accountId);
    }

    // ---- 03 T5 저장 순서 변경 고정: 종류 상세(버전 → 사이클)가 공통 저장(strategy·version·cycle·position) 뒤로 옮겨졌다.
    // 옮겨진 단계에서 실패해도 같은 트랜잭션이 전부 롤백하는지, 성공 시 최종 저장값이 옮기기 전(deploy/1230-am)과 같은지 실 DB로 확인한다.
    // 기대 문자열은 deploy/1230-am(2865288)의 StrategyCreationPersister.Draft로 같은 입력을 저장해 뽑은 값이다 — 고치지 말 것.

    @Test
    void persist_dca_rollsBackAllRows_whenVersionRuleSaveFailsInDb() {
        // rule_key는 varchar(36) — 37자 키는 strategy_dca_rule INSERT에서 DB가 거부한다(옮겨진 버전 상세 단계의 실제 DB 실패)
        var config = TradingFixtures.dcaConfig(TradingFixtures.stockDcaRule(
                "11111111-1111-1111-1111-1111111111112", OrderDirection.BUY, "300", OrderType.MOC));

        assertThatThrownBy(() -> persister.persist(new CreationDraft(accountId, StrategyType.DCA, CycleRestartPolicy.STOP,
                new ResolvedCreation(StrategyTicker.UPRO, 20, null, null, null), null,
                BigDecimal.ZERO, new BigDecimal("3"), new BigDecimal("80"), null, new BigDecimal("240"), new BigDecimal("240"),
                null, LocalDate.of(2026, 12, 14), config)))
                .isInstanceOf(DataIntegrityViolationException.class);

        assertThat(dumpStoredRows()).isEmpty(); // strategy·version·cycle·position 모두 남지 않는다
    }

    @Test
    void persist_vr_rollsBackAllRows_whenVersionDetailSaveFails() {
        VrRampParams ramp = new VrRampParams(10, 52, 26, 20, new BigDecimal("1.00"), 26, 26, new BigDecimal("0.75"));
        doThrow(new IllegalStateException("주입된 실패")).when(vrStrategyDetailService).saveVersionDetail(any(), any(), any(), any(), any());

        assertThatThrownBy(() -> persister.persist(new CreationDraft(accountId, StrategyType.VR, CycleRestartPolicy.STOP,
                new ResolvedCreation(StrategyTicker.TQQQ, 20, 2, new BigDecimal("15.00"), 250), ramp,
                new BigDecimal("3000"), BigDecimal.ZERO, null, null, new BigDecimal("3000"), new BigDecimal("3000"),
                new BigDecimal("2500"), LocalDate.of(2026, 12, 14), null)))
                .isInstanceOf(IllegalStateException.class);

        assertThat(dumpStoredRows()).isEmpty();
    }

    @Test
    void persist_infinite_storedRowsSameAsBeforeReorder() {
        persister.persist(new CreationDraft(accountId, StrategyType.INFINITE, new CycleRestartPolicy(true, 40),
                new ResolvedCreation(StrategyTicker.SOXL, 30, null, null, null), null,
                new BigDecimal("1000.00"), new BigDecimal("10"), new BigDecimal("20.5"), new BigDecimal("25.25"),
                new BigDecimal("1252.50"), new BigDecimal("1252.50"), null, LocalDate.of(2026, 12, 14), null));

        assertThat(dumpStoredRows()).isEqualTo("""
                strategy {cycle_auto_start=true, cycle_reinvest_percent=40, status=ACTIVE, ticker=SOXL, type=INFINITE}
                strategy_version {version_no=1}
                strategy_infinite_version {division_count=30}
                strategy_cycle {end_amount=null, end_date=null, open_amount=1252.50, start_amount=1252.50, start_date=2026-12-14}
                cycle_position {avg_price=20.50, closing_price=25.25, deposit=1000.00, holdings=10.00000000}
                """);
        verify(cyclePositionStore).saveInfiniteDetail(argThat(d -> !d.isReverseMode()));
    }

    @Test
    void persist_dca_storedRowsSameAsBeforeReorder() {
        var config = TradingFixtures.dcaConfig(
                TradingFixtures.stockDcaRule("11111111-1111-1111-1111-111111111111", OrderDirection.BUY, "300", OrderType.MOC),
                TradingFixtures.stockDcaRule("22222222-2222-2222-2222-222222222222", OrderDirection.SELL, "150", OrderType.MOO));

        persister.persist(new CreationDraft(accountId, StrategyType.DCA, CycleRestartPolicy.STOP,
                new ResolvedCreation(StrategyTicker.UPRO, 20, null, null, null), null,
                BigDecimal.ZERO, new BigDecimal("3"), new BigDecimal("80"), null, new BigDecimal("240"), new BigDecimal("240"),
                null, LocalDate.of(2026, 12, 14), config));

        assertThat(dumpStoredRows()).isEqualTo("""
                strategy {cycle_auto_start=false, cycle_reinvest_percent=100, status=ACTIVE, ticker=UPRO, type=DCA}
                strategy_version {version_no=1}
                strategy_dca_rule {amount=300.00, day_of_month=null, day_of_week=null, direction=BUY, frequency=DAILY, order_type=MOC, percent=null, rule_key=11111111-1111-1111-1111-111111111111, shortfall_policy=PARTIAL, sizing_type=AMOUNT, sort_order=0}
                strategy_dca_rule {amount=150.00, day_of_month=null, day_of_week=null, direction=SELL, frequency=DAILY, order_type=MOO, percent=null, rule_key=22222222-2222-2222-2222-222222222222, shortfall_policy=PARTIAL, sizing_type=AMOUNT, sort_order=1}
                strategy_cycle {end_amount=null, end_date=null, open_amount=240.00, start_amount=240.00, start_date=2026-12-14}
                cycle_position {avg_price=80.00, closing_price=null, deposit=0.00, holdings=3.00000000}
                """);
    }

    @Test
    void persist_privacy_storedRowsSameAsBeforeReorder() {
        persister.persist(new CreationDraft(accountId, StrategyType.PRIVACY, CycleRestartPolicy.REINVEST_ALL,
                new ResolvedCreation(StrategyTicker.SOXL, 20, null, null, null), null,
                new BigDecimal("1000"), BigDecimal.ZERO, null, null, new BigDecimal("1000"), new BigDecimal("1000"),
                null, LocalDate.of(2026, 12, 14), null));

        assertThat(dumpStoredRows()).isEqualTo("""
                strategy {cycle_auto_start=true, cycle_reinvest_percent=100, status=ACTIVE, ticker=SOXL, type=PRIVACY}
                strategy_version {version_no=1}
                strategy_cycle {end_amount=null, end_date=null, open_amount=1000.00, start_amount=1000.00, start_date=2026-12-14}
                cycle_position {avg_price=null, closing_price=null, deposit=1000.00, holdings=0E-8}
                """);
    }

    // ---- 저장값 덤프(행 id·FK·시각 열 제외) — 저장 순서 변경 전후 최종 저장값 비교용. 부모 행에 담긴 종류별 상세는 값이 있을 때만 따로 한 줄로 낸다(이름은 기대 문자열을 뽑을 때의 테이블 이름)
    private static final String[][] DUMP_TABLES = {
            {"strategy", "SELECT t.* FROM trading.strategy t WHERE t.account_id = ?"},
            {"strategy_version", "SELECT t.version_no FROM trading.strategy_version t JOIN trading.strategy s ON s.id = t.strategy_id WHERE s.account_id = ?"},
            {"strategy_infinite_version", "SELECT t.division_count FROM trading.strategy_version t JOIN trading.strategy s ON s.id = t.strategy_id WHERE s.account_id = ? AND t.division_count IS NOT NULL"},
            {"strategy_vr_version", "SELECT t.interval_weeks, t.band_width FROM trading.strategy_version t JOIN trading.strategy s ON s.id = t.strategy_id WHERE s.account_id = ? AND t.interval_weeks IS NOT NULL"},
            {"strategy_dca_rule", "SELECT t.* FROM trading.strategy_dca_rule t JOIN trading.strategy_version sv ON sv.id = t.strategy_version_id JOIN trading.strategy s ON s.id = sv.strategy_id WHERE s.account_id = ? ORDER BY t.sort_order"},
            {"strategy_cycle", "SELECT t.start_amount, t.open_amount, t.end_amount, t.start_date, t.end_date FROM trading.strategy_cycle t JOIN trading.strategy s ON s.id = t.strategy_id WHERE s.account_id = ?"},
            {"cycle_position", "SELECT t.deposit, t.closing_price, t.avg_price, t.holdings FROM trading.cycle_position t JOIN trading.strategy_cycle sc ON sc.id = t.strategy_cycle_id JOIN trading.strategy s ON s.id = sc.strategy_id WHERE s.account_id = ?"}};

    private String dumpStoredRows() {
        StringBuilder sb = new StringBuilder();
        for (String[] t : DUMP_TABLES) {
            for (java.util.Map<String, Object> row : jdbcTemplate.queryForList(t[1], accountId)) {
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
