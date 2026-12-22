package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.trading.domain.model.VrRolloverHoldReason;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;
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
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;
import java.util.List;

@Import({
        StrategyPersistenceAdapter.class,
        StrategyVersionPersistenceAdapter.class,
        StrategyCyclePersistenceAdapter.class,
        StrategyCycleVrPersistenceAdapter.class
})
@Execution(ExecutionMode.SAME_THREAD) // @DataJpaTest + parallel execution — 트랜잭션 경합 방지
class StrategyCycleVrPersistenceAdapterTest extends DataJpaTestBase {

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired EntityManager entityManager;
    @Autowired StrategyPersistenceAdapter strategyAdapter;
    @Autowired StrategyVersionPersistenceAdapter strategyVersionAdapter;
    @Autowired StrategyCyclePersistenceAdapter strategyCycleAdapter;
    @Autowired StrategyCycleVrPersistenceAdapter cycleVrAdapter;

    private UUID accountId;

    @BeforeEach
    void setUp() {
        UUID userId = UUID.randomUUID();
        accountId = UUID.randomUUID();

        jdbcTemplate.update(
                "INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), now())",
                accountId, userId, "테스트계좌", "TOSS", "74420614", "01", "key", "secret");
    }

    // 계좌당 활성 종목 유니크 인덱스 때문에 전략마다 다른 종목을 쓴다
    private final TradingFixtures.TickerSequence tickers = new TradingFixtures.TickerSequence();

    private StrategyCycle createCycle() {
        Strategy strategy = strategyAdapter.save(aStrategy()
                .id(null)
                .accountId(accountId)
                .type(StrategyType.VR)
                .ticker(tickers.next())
                .build());
        StrategyVersion version = strategyVersionAdapter.save(
                new StrategyVersion(null, strategy.id(), 1, null));
        return strategyCycleAdapter.save(aStrategyCycle()
                .id(null)
                .strategyId(strategy.id())
                .strategyVersionId(version.id())
                .startAmount(new BigDecimal("10000.00"))
                .startDate(LocalDate.now())
                .build());
    }

    @Test
    void save_andFindByCycleId_roundTrip() {
        StrategyCycle cycle = createCycle();
        StrategyCycleVrDetail detail = new StrategyCycleVrDetail(
                cycle.id(), new BigDecimal("5000.00"), 10, new BigDecimal("0.75"), 0L);

        // RED → GREEN: save 후 findByCycleId 왕복 검증
        StrategyCycleVrDetail saved = cycleVrAdapter.save(detail);
        Optional<StrategyCycleVrDetail> found = cycleVrAdapter.findByCycleId(cycle.id());

        assertThat(saved.strategyCycleId()).isEqualTo(cycle.id());
        assertThat(saved.value()).isEqualByComparingTo(new BigDecimal("5000.00"));
        assertThat(saved.gradient()).isEqualTo(10);
        assertThat(saved.poolLimitRate()).isEqualByComparingTo(new BigDecimal("0.75"));
        assertThat(found).isPresent();
        assertThat(found.get()).isEqualTo(saved);
    }

    @Test
    void rampWeeks_roundTrip_includingNullForRowsWrittenBeforeColumn() {
        StrategyCycle scheduled = createCycle();
        StrategyCycle legacy = createCycle();
        cycleVrAdapter.save(new StrategyCycleVrDetail(scheduled.id(), new BigDecimal("5000.00"), 11, new BigDecimal("0.75"), 16L));
        cycleVrAdapter.save(new StrategyCycleVrDetail(legacy.id(), new BigDecimal("5000.00"), 10, new BigDecimal("0.75"), null));
        entityManager.flush();
        entityManager.clear();

        assertThat(cycleVrAdapter.findByCycleId(scheduled.id())).get()
                .extracting(StrategyCycleVrDetail::rampWeeks).isEqualTo(16L);
        assertThat(cycleVrAdapter.findByCycleId(legacy.id())).get()
                .extracting(StrategyCycleVrDetail::rampWeeks).isNull();
        assertThat(jdbcTemplate.queryForObject("SELECT ramp_weeks FROM trading.strategy_cycle_vr WHERE strategy_cycle_id = ?",
                Integer.class, scheduled.id())).isEqualTo(16);
    }

    @Test
    void markRolloverHold_returnsTrueOnlyWhenReasonChanges_andSurvivesReloadAndValueSave() {
        StrategyCycle cycle = createCycle();
        cycleVrAdapter.save(new StrategyCycleVrDetail(cycle.id(), new BigDecimal("5000.00"), 10, new BigDecimal("0.75"), 0L));
        reload();

        assertThat(cycleVrAdapter.markRolloverHold(cycle.id(), VrRolloverHoldReason.NEGATIVE_DEPOSIT)).isTrue();
        reload(); // 재기동처럼 DB에서 다시 읽어도 같은 사유는 새 보류가 아니다
        assertThat(cycleVrAdapter.markRolloverHold(cycle.id(), VrRolloverHoldReason.NEGATIVE_DEPOSIT)).isFalse();

        // 투자금 주식 조정이 V를 바꿔 저장해도 사유는 남는다
        cycleVrAdapter.save(cycleVrAdapter.findByCycleId(cycle.id()).orElseThrow().withValue(new BigDecimal("4000.00")));
        reload();
        assertThat(cycleVrAdapter.markRolloverHold(cycle.id(), VrRolloverHoldReason.NEGATIVE_DEPOSIT)).isFalse();
        assertThat(cycleVrAdapter.markRolloverHold(cycle.id(), VrRolloverHoldReason.NON_POSITIVE_VALUE)).isTrue();
    }

    private void reload() {
        entityManager.flush();
        entityManager.clear();
    }

    @Test
    void findByCycleId_returnsEmptyIfNotExists() {
        // 존재하지 않는 사이클 ID → Optional.empty
        Optional<StrategyCycleVrDetail> result = cycleVrAdapter.findByCycleId(UUID.randomUUID());

        assertThat(result).isEmpty();
    }

    @Test
    void save_upsert_updatesExistingRecord() {
        // 동일 strategyCycleId로 재저장 시 upsert(update) 동작 — value 변경
        StrategyCycle cycle = createCycle();
        cycleVrAdapter.save(new StrategyCycleVrDetail(
                cycle.id(), new BigDecimal("5000.00"), 10, new BigDecimal("0.75"), 0L));

        StrategyCycleVrDetail updated = cycleVrAdapter.save(new StrategyCycleVrDetail(
                cycle.id(), new BigDecimal("6000.00"), 20, new BigDecimal("0.50"), 0L));

        Optional<StrategyCycleVrDetail> found = cycleVrAdapter.findByCycleId(cycle.id());
        assertThat(found).isPresent();
        assertThat(found.get().value()).isEqualByComparingTo(new BigDecimal("6000.00"));
        assertThat(updated.gradient()).isEqualTo(20);

        // JPA 1차 캐시를 DB에 반영 후 native 쿼리로 중복 저장 여부 확인
        entityManager.flush();
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM trading.strategy_cycle_vr WHERE strategy_cycle_id = ?",
                Integer.class, cycle.id());
        assertThat(count).isEqualTo(1);
    }

    @Test
    void findByCycleIds_returnsDetailsKeyedByCycleId() {
        StrategyCycle cycleA = createCycle();
        StrategyCycle cycleB = createCycle();
        cycleVrAdapter.save(new StrategyCycleVrDetail(cycleA.id(), new BigDecimal("5000.00"), 10, new BigDecimal("0.75"), 0L));
        cycleVrAdapter.save(new StrategyCycleVrDetail(cycleB.id(), new BigDecimal("6000.00"), 20, new BigDecimal("0.50"), 0L));

        var result = cycleVrAdapter.findByCycleIds(List.of(cycleA.id(), cycleB.id(), UUID.randomUUID()));

        assertThat(result).hasSize(2);
        assertThat(result.get(cycleA.id()).value()).isEqualByComparingTo("5000.00");
        assertThat(result.get(cycleB.id()).value()).isEqualByComparingTo("6000.00");
    }

    @Test
    void findByCycleIds_emptyCollection_returnsEmptyMap() {
        assertThat(cycleVrAdapter.findByCycleIds(List.of())).isEmpty();
    }

    @Test
    void strategyCycleVrHasNoDeletedAt_confirmedBySchema() {
        // strategy_cycle_vr 테이블에 deleted_at 없음 — 부모 FK CASCADE로 처리
        Integer deletedAtCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM information_schema.columns
                WHERE table_name = 'strategy_cycle_vr'
                  AND column_name = 'deleted_at'
                """, Integer.class);
        assertThat(deletedAtCount).isZero();
    }
}
