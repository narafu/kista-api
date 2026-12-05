package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.shared.kernel.DcaFrequency;
import com.kista.shared.kernel.DcaShortfallPolicy;
import com.kista.shared.kernel.DcaSizingType;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.support.DataJpaTestBase;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.DcaSizing;
import com.kista.tradingcore.matching.domain.model.DcaStrategyConfig;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyInfiniteDetail;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// 버전을 두 번 올린 전략(v1 -> v2 -> v3)에서 "현재 버전"은 최대 version_no이고, 옛 사이클은 자기 버전의 설정을 읽는다
// 버전 올리기는 CycleSnapshotCreator·DcaConfigService와 같은 순서(nextVersionNo -> softDeleteActive -> save)를 bump()에 모았다 — T3에서 이 한 곳만 고친다
@Import({
        StrategyVersionPersistenceAdapter.class,
        StrategyCyclePersistenceAdapter.class,
        StrategyInfiniteDetailPersistenceAdapter.class,
        StrategyVrDetailPersistenceAdapter.class,
        StrategyDcaDetailPersistenceAdapter.class
})
@Execution(ExecutionMode.SAME_THREAD)
class StrategyVersionBumpDbTest extends DataJpaTestBase {

    private static final Instant T0 = Instant.parse("2026-03-01T00:00:00Z");

    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;
    @Autowired StrategyVersionPersistenceAdapter versionAdapter;
    @Autowired StrategyCyclePersistenceAdapter cycleAdapter;
    @Autowired StrategyInfiniteDetailPersistenceAdapter infiniteAdapter;
    @Autowired StrategyVrDetailPersistenceAdapter vrAdapter;
    @Autowired StrategyDcaDetailPersistenceAdapter dcaAdapter;
    @Autowired StrategyDcaRuleJpaRepository dcaRuleRepository;

    private UUID insertStrategy(String type, String ticker) {
        UUID accountId = UUID.randomUUID();
        UUID strategyId = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), now())",
                accountId, UUID.randomUUID(), "테스트계좌", "TOSS", "74420614", "01", "key", "secret");
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_seed_type, created_at, updated_at) VALUES (?, ?, ?, ?, 'ACTIVE', 'NONE', now(), now())",
                strategyId, accountId, type, ticker);
        return strategyId;
    }

    // 버전 올리기 — 서비스와 같은 순서
    private UUID bump(UUID strategyId) {
        int next = versionAdapter.nextVersionNo(strategyId);
        versionAdapter.softDeleteActiveByStrategyId(strategyId, Instant.now());
        UUID id = versionAdapter.save(new StrategyVersion(null, strategyId, next, null, null)).id();
        em.flush();
        em.clear();
        return id;
    }

    // 사이클 — 버전 id를 FK로 가리킨다. 옛 사이클은 종료(전략당 열린 사이클 하나)
    private UUID insertCycle(UUID strategyId, UUID versionId, Instant createdAt, boolean ended) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, end_date, created_at) VALUES (?, ?, ?, 1000.00, 0, ?, ?, ?)",
                id, strategyId, versionId, LocalDate.of(2026, 3, 1), ended ? LocalDate.of(2026, 3, 2) : null, Timestamp.from(createdAt));
        return id;
    }

    // 현재 버전은 version_no 최대 — 같은 전략의 버전·사이클 3개를 만들고 v1·v3 사이클을 돌려준다
    private record Bumped(UUID strategyId, UUID v1, UUID v2, UUID v3) {}

    private Bumped bumpTwice(String type, String ticker) {
        UUID strategyId = insertStrategy(type, ticker);
        UUID v1 = versionAdapter.save(new StrategyVersion(null, strategyId, 1, null, null)).id();
        em.flush();
        em.clear();
        UUID v2 = bump(strategyId);
        UUID v3 = bump(strategyId);
        insertCycle(strategyId, v1, T0, true);
        insertCycle(strategyId, v3, T0.plusSeconds(3600), false);
        return new Bumped(strategyId, v1, v2, v3);
    }

    private void assertCurrentVersionIsHighest(Bumped b) {
        StrategyVersion current = versionAdapter.findActiveByStrategyId(b.strategyId()).orElseThrow();
        assertThat(current.id()).isEqualTo(b.v3());
        assertThat(current.versionNo()).isEqualTo(3);
        assertThat(versionAdapter.findActiveByStrategyIds(List.of(b.strategyId())).get(b.strategyId()).id()).isEqualTo(b.v3());
        assertThat(versionAdapter.nextVersionNo(b.strategyId())).isEqualTo(4); // 옛 버전 번호도 계속 센다
        // 사이클은 자기 버전을 계속 가리킨다
        StrategyCycle oldCycle = cycleAdapter.findFirstByStrategyId(b.strategyId()).orElseThrow();
        StrategyCycle newCycle = cycleAdapter.findLatestByStrategyId(b.strategyId()).orElseThrow();
        assertThat(oldCycle.strategyVersionId()).isEqualTo(b.v1());
        assertThat(newCycle.strategyVersionId()).isEqualTo(b.v3());
    }

    @Test
    void infinite_currentVersionIsHighestAndOldCycleReadsOwnVersion() {
        Bumped b = bumpTwice("INFINITE", "SOXL");
        // 상세 created_at: 최신 버전이 가장 오래된 값 — 현재 판정이 created_at이 아니라 version_no여야 한다
        insertInfinite(b.v1(), 20, T0.plusSeconds(200));
        insertInfinite(b.v2(), 30, T0.plusSeconds(100));
        insertInfinite(b.v3(), 40, T0);

        assertCurrentVersionIsHighest(b);
        assertThat(infiniteAdapter.findActiveByStrategyId(b.strategyId())).get()
                .extracting(StrategyInfiniteDetail::divisionCount).isEqualTo(40);
        UUID oldVersionId = cycleAdapter.findFirstByStrategyId(b.strategyId()).orElseThrow().strategyVersionId();
        assertThat(infiniteAdapter.findByStrategyVersionId(oldVersionId)).get()
                .extracting(StrategyInfiniteDetail::divisionCount).isEqualTo(20);
    }

    private void insertInfinite(UUID versionId, int divisionCount, Instant createdAt) {
        jdbc.update("INSERT INTO trading.strategy_infinite_version (strategy_version_id, division_count, created_at, updated_at) VALUES (?, ?, ?, ?)",
                versionId, divisionCount, Timestamp.from(createdAt), Timestamp.from(createdAt));
    }

    @Test
    void vr_currentVersionIsHighestAndOldCycleReadsOwnVersion() {
        Bumped b = bumpTwice("VR", "TQQQ");
        insertVr(b.v1(), 2, T0.plusSeconds(200));
        insertVr(b.v2(), 3, T0.plusSeconds(100));
        insertVr(b.v3(), 4, T0);

        assertCurrentVersionIsHighest(b);
        assertThat(vrAdapter.findActiveByStrategyId(b.strategyId())).get()
                .satisfies(d -> assertThat(d.intervalWeeks()).isEqualTo(4));
        UUID oldVersionId = cycleAdapter.findFirstByStrategyId(b.strategyId()).orElseThrow().strategyVersionId();
        assertThat(vrAdapter.findByStrategyVersionId(oldVersionId)).get()
                .satisfies(d -> assertThat(d.intervalWeeks()).isEqualTo(2));
    }

    // intervalWeeks로 버전을 구분한다 — 나머지 컬럼은 CHECK를 만족하는 고정값
    private void insertVr(UUID versionId, int intervalWeeks, Instant createdAt) {
        jdbc.update("INSERT INTO trading.strategy_vr_version (strategy_version_id, interval_weeks, band_width, recurring_amount, initial_gradient, g_grace_weeks, g_step_weeks, g_max, initial_pool_limit_rate, p_grace_weeks, p_step_weeks, pool_limit_floor, created_at, updated_at) "
                        + "VALUES (?, ?, 15.00, 250, 10, 0, 0, 10, 0.50, 0, 0, 0.10, ?, ?)",
                versionId, intervalWeeks, Timestamp.from(createdAt), Timestamp.from(createdAt));
    }

    @Test
    void dca_currentVersionIsHighestAndOldVersionKeepsItsRules() {
        Bumped b = bumpTwice("DCA", "UPRO");
        String k1 = "11111111-1111-1111-1111-111111111111";
        String k2 = "22222222-2222-2222-2222-222222222222";
        dcaAdapter.save(b.v1(), new DcaStrategyConfig(List.of(buy(k1))));
        dcaAdapter.save(b.v2(), new DcaStrategyConfig(List.of(buy(k1), buy(k2))));
        DcaStrategyConfig latest = new DcaStrategyConfig(List.of(buy(k2)));
        dcaAdapter.save(b.v3(), latest);
        em.flush();
        em.clear();

        assertCurrentVersionIsHighest(b);
        assertThat(dcaAdapter.findActiveByStrategyId(b.strategyId())).contains(latest);
        assertThat(dcaAdapter.findActiveByStrategyIds(List.of(b.strategyId()))).containsEntry(b.strategyId(), latest);
        // DCA 어댑터에는 버전 id로 읽는 메서드가 없다 — 옛 버전 규칙이 지워지지 않았는지는 규칙 테이블로 확인한다
        UUID oldVersionId = cycleAdapter.findFirstByStrategyId(b.strategyId()).orElseThrow().strategyVersionId();
        assertThat(dcaRuleRepository.findByStrategyVersionIdInOrderBySortOrderAsc(List.of(oldVersionId)))
                .extracting(StrategyDcaRuleEntity::getRuleKey).containsExactly(k1);
    }

    private static DcaRule buy(String key) {
        return new DcaRule(key, OrderDirection.BUY, DcaFrequency.MONTHLY, null, null, OrderType.MOC,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal("300.00"), null), DcaShortfallPolicy.PARTIAL, List.of());
    }
}
