package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.shared.support.DataJpaTestBase;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.StrategyCycleSeedType;

@Import({
        StrategyPersistenceAdapter.class,
        StrategyVersionPersistenceAdapter.class,
        StrategyVrDetailPersistenceAdapter.class
})
@Execution(ExecutionMode.SAME_THREAD) // @DataJpaTest + parallel execution — 트랜잭션 경합 방지
class StrategyVrDetailPersistenceAdapterTest extends DataJpaTestBase {

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired EntityManager entityManager;
    @Autowired StrategyPersistenceAdapter strategyAdapter;
    @Autowired StrategyVersionPersistenceAdapter strategyVersionAdapter;
    @Autowired StrategyVrDetailPersistenceAdapter vrDetailAdapter;

    private UUID accountId;

    // 램프가 개입하지 않는(고정값처럼 동작하는) 기본 테스트 데이터 — gMax=initialGradient, poolLimitFloor=initialPoolLimitRate
    private static StrategyVrDetail noRampDetail(UUID versionId, int intervalWeeks, BigDecimal bandWidth, int recurringAmount) {
        return new StrategyVrDetail(versionId, intervalWeeks, bandWidth, recurringAmount,
                10, 52, 26, 10,
                new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75"));
    }

    @BeforeEach
    void setUp() {
        UUID userId = UUID.randomUUID();
        accountId = UUID.randomUUID();

        // FK 선행 행 — 같은 패키지 리포지토리가 없는 user/account는 JdbcTemplate 직접 삽입
        jdbcTemplate.update(
                "INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), now())",
                accountId, userId, "테스트계좌", "TOSS", "74420614", "01", "key", "secret");
    }

    @Test
    void save_andFindByVersionId_roundTrip() {
        // strategy_version 선행 저장 (FK 필요)
        Strategy strategy = strategyAdapter.save(new Strategy(
                null, accountId, StrategyType.VR,
                StrategyStatus.ACTIVE, StrategyTicker.SOXL, StrategyCycleSeedType.NONE
        ));
        StrategyVersion version = strategyVersionAdapter.save(
                new StrategyVersion(null, strategy.id(), 1, null));

        StrategyVrDetail detail = noRampDetail(version.id(), 4, new BigDecimal("15.00"), 100);

        // RED → GREEN: save 후 findByVersionId로 왕복 검증
        StrategyVrDetail saved = vrDetailAdapter.save(detail);
        Optional<StrategyVrDetail> found = vrDetailAdapter.findByStrategyVersionId(version.id());

        assertThat(saved.strategyVersionId()).isEqualTo(version.id());
        assertThat(saved.intervalWeeks()).isEqualTo(4);
        assertThat(saved.bandWidth()).isEqualByComparingTo(new BigDecimal("15.00"));
        assertThat(saved.recurringAmount()).isEqualTo(100);
        assertThat(saved.initialGradient()).isEqualTo(10);
        assertThat(saved.gGraceWeeks()).isEqualTo(52);
        assertThat(saved.gStepWeeks()).isEqualTo(26);
        assertThat(saved.gMax()).isEqualTo(10);
        assertThat(saved.initialPoolLimitRate()).isEqualByComparingTo(new BigDecimal("0.75"));
        assertThat(saved.pGraceWeeks()).isEqualTo(52);
        assertThat(saved.pStepWeeks()).isEqualTo(26);
        assertThat(saved.poolLimitFloor()).isEqualByComparingTo(new BigDecimal("0.75"));
        assertThat(found).isPresent();
        assertThat(found.get()).isEqualTo(saved);
    }

    @Test
    void save_andFindByVersionId_roundTrip_withActiveRamp() {
        // 램프가 실제로 개입하는(gMax>initial, floor<initial) 값도 그대로 왕복되는지 검증
        Strategy strategy = strategyAdapter.save(new Strategy(
                null, accountId, StrategyType.VR,
                StrategyStatus.ACTIVE, StrategyTicker.SOXL, StrategyCycleSeedType.NONE
        ));
        StrategyVersion version = strategyVersionAdapter.save(
                new StrategyVersion(null, strategy.id(), 1, null));

        StrategyVrDetail detail = new StrategyVrDetail(
                version.id(), 4, new BigDecimal("15.00"), 100,
                10, 52, 26, 15,
                new BigDecimal("0.75"), 52, 26, new BigDecimal("0.50"));

        StrategyVrDetail saved = vrDetailAdapter.save(detail);
        Optional<StrategyVrDetail> found = vrDetailAdapter.findByStrategyVersionId(version.id());

        assertThat(found).isPresent();
        assertThat(found.get().gMax()).isEqualTo(15);
        assertThat(found.get().poolLimitFloor()).isEqualByComparingTo(new BigDecimal("0.50"));
        // gradientAt/poolLimitRateAt이 유예기간 이후 실제로 램프 상승/하강하는지도 확인
        assertThat(found.get().gradientAt(200)).isEqualTo(15);
        assertThat(found.get().poolLimitRateAt(200)).isEqualByComparingTo(new BigDecimal("0.50"));
    }

    @Test
    void save_andFindByVersionId_roundTrip_withDisabledGradientRamp() {
        Strategy strategy = strategyAdapter.save(new Strategy(
                null, accountId, StrategyType.VR,
                StrategyStatus.ACTIVE, StrategyTicker.SOXL, StrategyCycleSeedType.NONE
        ));
        StrategyVersion version = strategyVersionAdapter.save(
                new StrategyVersion(null, strategy.id(), 1, null));
        StrategyVrDetail detail = new StrategyVrDetail(
                version.id(), 4, new BigDecimal("15.00"), 100,
                10, 0, 0, 0,
                new BigDecimal("0.75"), 52, 26, new BigDecimal("0.50"));

        StrategyVrDetail saved = vrDetailAdapter.save(detail);
        entityManager.flush();
        entityManager.clear();

        assertThat(saved.gStepWeeks()).isZero();
        assertThat(vrDetailAdapter.findByStrategyVersionId(version.id()))
                .get()
                .extracting(StrategyVrDetail::gGraceWeeks, StrategyVrDetail::gStepWeeks, StrategyVrDetail::gMax)
                .containsExactly(0, 0, 0);
    }

    @Test
    void findByStrategyVersionId_returnsEmptyIfNotExists() {
        // 존재하지 않는 버전 ID → Optional.empty
        Optional<StrategyVrDetail> result = vrDetailAdapter.findByStrategyVersionId(UUID.randomUUID());

        assertThat(result).isEmpty();
    }

    @Test
    void findActiveByStrategyId_returnsLatestActiveVersion() {
        // 현재 버전(version_no 최대)의 VR 상세 조회
        Strategy strategy = strategyAdapter.save(new Strategy(
                null, accountId, StrategyType.VR,
                StrategyStatus.ACTIVE, StrategyTicker.SOXL, StrategyCycleSeedType.NONE
        ));
        StrategyVersion v1 = strategyVersionAdapter.save(
                new StrategyVersion(null, strategy.id(), 1, null));
        StrategyVersion v2 = strategyVersionAdapter.save(
                new StrategyVersion(null, strategy.id(), 2, null));

        vrDetailAdapter.save(noRampDetail(v1.id(), 4, new BigDecimal("10.00"), 0));
        StrategyVrDetail latestDetail = noRampDetail(v2.id(), 8, new BigDecimal("20.00"), 200);
        vrDetailAdapter.save(latestDetail);

        // version_no 최대 = v2
        Optional<StrategyVrDetail> result = vrDetailAdapter.findActiveByStrategyId(strategy.id());

        assertThat(result).isPresent();
        assertThat(result.get().strategyVersionId()).isEqualTo(v2.id());
        assertThat(result.get().intervalWeeks()).isEqualTo(8);
        assertThat(result.get().bandWidth()).isEqualByComparingTo(new BigDecimal("20.00"));
        assertThat(result.get().recurringAmount()).isEqualTo(200);
    }

    @Test
    void findActiveByStrategyId_currentVersionWithoutDetail_doesNotFallBackToOldVersion() {
        // 현재 버전(v2)에 VR 상세가 없으면 옛 버전(v1) 상세로 내려가지 않고 빈 값 — 현재 판정은 version_no 최대 하나
        Strategy strategy = strategyAdapter.save(new Strategy(
                null, accountId, StrategyType.VR,
                StrategyStatus.ACTIVE, StrategyTicker.SOXL, StrategyCycleSeedType.NONE
        ));
        StrategyVersion v1 = strategyVersionAdapter.save(
                new StrategyVersion(null, strategy.id(), 1, null));
        StrategyVersion v2 = strategyVersionAdapter.save(
                new StrategyVersion(null, strategy.id(), 2, null));

        assertThat(v2.versionNo()).isEqualTo(2);
        vrDetailAdapter.save(noRampDetail(v1.id(), 4, new BigDecimal("10.00"), 100));
        entityManager.flush();
        entityManager.clear();

        assertThat(vrDetailAdapter.findActiveByStrategyId(strategy.id())).isEmpty();
    }

    @Test
    void findActiveByStrategyId_returnsEmptyIfNoStrategy() {
        // 존재하지 않는 전략 ID → Optional.empty
        Optional<StrategyVrDetail> result = vrDetailAdapter.findActiveByStrategyId(UUID.randomUUID());

        assertThat(result).isEmpty();
    }

    @Test
    void save_upsert_updatesExistingRecord() {
        // 동일 strategyVersionId로 재저장 시 upsert(update) 동작 확인
        Strategy strategy = strategyAdapter.save(new Strategy(
                null, accountId, StrategyType.VR,
                StrategyStatus.ACTIVE, StrategyTicker.SOXL, StrategyCycleSeedType.NONE
        ));
        StrategyVersion version = strategyVersionAdapter.save(
                new StrategyVersion(null, strategy.id(), 1, null));

        vrDetailAdapter.save(noRampDetail(version.id(), 4, new BigDecimal("15.00"), 100));
        // 같은 PK로 다시 저장 — intervalWeeks 변경
        StrategyVrDetail updated = vrDetailAdapter.save(
                noRampDetail(version.id(), 8, new BigDecimal("25.00"), 50));

        Optional<StrategyVrDetail> found = vrDetailAdapter.findByStrategyVersionId(version.id());
        assertThat(found).isPresent();
        assertThat(found.get().intervalWeeks()).isEqualTo(8);
        assertThat(updated.bandWidth()).isEqualByComparingTo(new BigDecimal("25.00"));

        // JPA 1차 캐시를 DB에 반영 후 native 쿼리로 중복 저장 여부 확인
        entityManager.flush();
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trading.strategy_vr_version WHERE strategy_version_id = ?",
                Integer.class, version.id());
        assertThat(count).isEqualTo(1);
    }

    @Test
    void findByStrategyVersionIds_returnsDetailsKeyedByVersionId() {
        Strategy strategy = strategyAdapter.save(new Strategy(
                null, accountId, StrategyType.VR,
                StrategyStatus.ACTIVE, StrategyTicker.SOXL, StrategyCycleSeedType.NONE
        ));
        StrategyVersion v1 = strategyVersionAdapter.save(new StrategyVersion(null, strategy.id(), 1, null));
        StrategyVersion v2 = strategyVersionAdapter.save(new StrategyVersion(null, strategy.id(), 2, null));
        vrDetailAdapter.save(noRampDetail(v1.id(), 4, new BigDecimal("10.00"), 100));
        vrDetailAdapter.save(noRampDetail(v2.id(), 8, new BigDecimal("20.00"), 200));

        var result = vrDetailAdapter.findByStrategyVersionIds(java.util.List.of(v1.id(), v2.id(), UUID.randomUUID()));

        assertThat(result).hasSize(2);
        assertThat(result.get(v1.id()).intervalWeeks()).isEqualTo(4);
        assertThat(result.get(v2.id()).intervalWeeks()).isEqualTo(8);
    }

    @Test
    void findByStrategyVersionIds_emptyCollection_returnsEmptyMap() {
        assertThat(vrDetailAdapter.findByStrategyVersionIds(java.util.List.of())).isEmpty();
    }

    @Test
    void strategyVrVersionHasNoDeletedAt_confirmedBySchema() {
        // strategy_vr_version 테이블에 deleted_at 없음 — 부모 FK CASCADE로 처리
        Integer deletedAtCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM information_schema.columns
                WHERE table_name = 'strategy_vr_version'
                  AND column_name = 'deleted_at'
                """, Integer.class);
        assertThat(deletedAtCount).isZero();
    }
}
