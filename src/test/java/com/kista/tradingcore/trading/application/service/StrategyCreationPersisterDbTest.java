package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.domain.creation.StrategyCreationResolver.ResolvedCreation;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.tradingcore.trading.domain.creation.VrRampParams;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.support.DataJpaTestBase;
import com.kista.tradingcore.trading.application.port.output.CyclePositionInfiniteDetailPort;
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

    // persister + 실제 저장 어댑터 6종(package-private이라 클래스 리터럴 대신 이름 필터로 스캔)
    @TestConfiguration
    @Import(StrategyCreationPersister.class)
    @ComponentScan(basePackages = "com.kista.tradingcore.trading.adapter.out.persistence", useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = {
                    ".*\\.StrategyPersistenceAdapter", ".*\\.StrategyVersionPersistenceAdapter",
                    ".*\\.StrategyInfiniteDetailPersistenceAdapter", ".*\\.StrategyCyclePersistenceAdapter",
                    ".*\\.CyclePositionPersistenceAdapter", ".*\\.StrategyDcaDetailPersistenceAdapter"}))
    static class PersisterTestConfig {
    }

    @Autowired StrategyCreationPersister persister;
    @Autowired JdbcTemplate jdbcTemplate;
    @MockitoBean CyclePositionInfiniteDetailPort cyclePositionInfiniteDetailPort; // 마지막 저장 단계 — 실패 주입 지점
    @MockitoBean VrStrategyDetailService vrStrategyDetailService; // INFINITE 경로에선 미호출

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
        doThrow(new IllegalStateException("주입된 실패")).when(cyclePositionInfiniteDetailPort).save(any());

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

        persister.persist(new StrategyCreationPersister.Draft(accountId, StrategyType.DCA, CycleRestartPolicy.STOP,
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
                "SELECT division_count FROM trading.strategy_infinite_version iv JOIN trading.strategy_version sv ON sv.id = iv.strategy_version_id JOIN trading.strategy s ON s.id = sv.strategy_id WHERE s.account_id = ?",
                Integer.class, accountId)).isEqualTo(20);
        verify(cyclePositionInfiniteDetailPort).save(argThat(d -> !d.isReverseMode()));
        verifyNoInteractions(vrStrategyDetailService);
    }

    @Test
    void persist_vr_delegatesVersionAndCycleDetailToVrService() {
        VrRampParams ramp = new VrRampParams(10, 52, 26, 20, new BigDecimal("1.00"), 26, 26, new BigDecimal("0.75"));
        StrategyVrDetail vrDetail = new StrategyVrDetail(UUID.randomUUID(), 2, new BigDecimal("15.00"), 250,
                10, 52, 26, 20, new BigDecimal("1.00"), 26, 26, new BigDecimal("0.75"));
        when(vrStrategyDetailService.saveVersionDetail(any(), any(), any(), any(), any())).thenReturn(vrDetail);

        persister.persist(new StrategyCreationPersister.Draft(accountId, StrategyType.VR, CycleRestartPolicy.STOP,
                new ResolvedCreation(StrategyTicker.TQQQ, 20, 2, new BigDecimal("15.00"), 250), ramp,
                new BigDecimal("3000"), BigDecimal.ZERO, null, null, new BigDecimal("3000"), new BigDecimal("3000"),
                new BigDecimal("2500"), LocalDate.now(), null));

        verify(vrStrategyDetailService).saveVersionDetail(any(), eq(2), eq(new BigDecimal("15.00")), eq(250), eq(ramp));
        verify(vrStrategyDetailService).saveInitialCycleDetail(any(), eq(new BigDecimal("2500")), eq(vrDetail));
        verifyNoInteractions(cyclePositionInfiniteDetailPort);
        assertThat(countRows("trading.strategy_infinite_version", "strategy_version_id")).isZero();
        assertThat(countRows("trading.strategy_dca_rule", "strategy_version_id")).isZero();
    }

    @Test
    void persist_privacy_savesNoDetailRows() {
        persister.persist(new StrategyCreationPersister.Draft(accountId, StrategyType.PRIVACY, CycleRestartPolicy.STOP,
                new ResolvedCreation(StrategyTicker.SOXL, 20, null, null, null), null,
                new BigDecimal("1000"), BigDecimal.ZERO, null, null, new BigDecimal("1000"), new BigDecimal("1000"), null, LocalDate.now(), null));

        assertThat(countStrategyRows()).isEqualTo(1);
        assertThat(countRows("trading.strategy_infinite_version", "strategy_version_id")).isZero();
        assertThat(countRows("trading.strategy_dca_rule", "strategy_version_id")).isZero();
        verifyNoInteractions(cyclePositionInfiniteDetailPort, vrStrategyDetailService);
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
        persister.persist(new StrategyCreationPersister.Draft(accountId, StrategyType.INFINITE, CycleRestartPolicy.STOP,
                new ResolvedCreation(StrategyTicker.SOXL, 20, null, null, null), null,
                new BigDecimal("1000"), BigDecimal.ZERO, null, null, new BigDecimal("1000"), new BigDecimal("1000"), null, LocalDate.now(), null));
    }

    // 버전 단위 detail 테이블 행 수 (이 계좌 전략의 버전에 매달린 것만)
    private Integer countRows(String table, String versionColumn) {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM " + table + " d JOIN trading.strategy_version sv ON sv.id = d."
                + versionColumn + " JOIN trading.strategy s ON s.id = sv.strategy_id WHERE s.account_id = ?", Integer.class, accountId);
    }

    private Integer countStrategyRows() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM trading.strategy WHERE account_id = ?", Integer.class, accountId);
    }
}
