package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.shared.kernel.StrategyType;
import com.kista.shared.support.DataJpaTestBase;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.CyclePositionInfiniteDetail;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.trading.domain.model.StrategyInfiniteDetail;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;
import com.kista.tradingcore.matching.domain.model.VrRolloverHoldReason;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 1:1 상세를 부모 컬럼으로 접는 expand 단계(V32) — 부모와 옛 상세 테이블에 같은 값이 남고, 부모 행의 다른 저장이 상세를 지우지 않는다
@Import({StrategyStore.class, StrategyCycleStore.class, CyclePositionStore.class})
@Execution(ExecutionMode.SAME_THREAD)
public class DetailColumnsDualWriteDbTest extends DataJpaTestBase {

    private static final Path V32 = Path.of("src/main/resources/db/migration-trading/V32__fold_detail_columns.sql"); // workingDir=루트

    // 배포 뒤 운영에서 돌리는 비교 SQL과 같은 조건(지침서 11의 12절) — 어긋난 행 수
    public static final List<String> MISMATCH_COUNTS = List.of("""
            SELECT count(*) FROM trading.strategy_version sv
            LEFT JOIN trading.strategy_infinite_version i ON i.strategy_version_id = sv.id
            LEFT JOIN trading.strategy_vr_version v ON v.strategy_version_id = sv.id
            WHERE (sv.division_count, sv.interval_weeks, sv.band_width, sv.recurring_amount, sv.initial_gradient, sv.g_grace_weeks, sv.g_step_weeks,
                   sv.g_max, sv.initial_pool_limit_rate, sv.p_grace_weeks, sv.p_step_weeks, sv.pool_limit_floor)
               IS DISTINCT FROM
                  (i.division_count, v.interval_weeks, v.band_width, v.recurring_amount, v.initial_gradient, v.g_grace_weeks, v.g_step_weeks,
                   v.g_max, v.initial_pool_limit_rate, v.p_grace_weeks, v.p_step_weeks, v.pool_limit_floor)
            """, """
            SELECT count(*) FROM trading.strategy_cycle sc
            LEFT JOIN trading.strategy_cycle_vr v ON v.strategy_cycle_id = sc.id
            WHERE (sc.vr_value, sc.vr_gradient, sc.vr_pool_limit_rate, sc.vr_ramp_weeks, sc.vr_rollover_hold_reason)
               IS DISTINCT FROM (v.value, v.gradient, v.pool_limit_rate, v.ramp_weeks, v.rollover_hold_reason)
            """, """
            SELECT count(*) FROM trading.cycle_position cp
            LEFT JOIN trading.cycle_position_infinite i ON i.cycle_position_id = cp.id
            WHERE cp.reverse_mode IS DISTINCT FROM i.is_reverse_mode
            """);

    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;
    @Autowired StrategyStore strategyStore;
    @Autowired StrategyCycleStore strategyCycleStore;
    @Autowired CyclePositionStore cyclePositionStore;

    private UUID versionId;
    private StrategyCycle cycle;
    private CyclePosition position;

    @BeforeEach
    void setUp() {
        UUID accountId = UUID.randomUUID();
        UUID strategyId = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.accounts (id, user_id, broker, nickname, app_key, secret_key) VALUES (?, ?, 'TOSS', 'test', 'k', 's')",
                accountId, UUID.randomUUID());
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker) VALUES (?, ?, ?, 'TQQQ')", strategyId, accountId, StrategyType.VR.name());
        versionId = strategyStore.saveVersion(new StrategyVersion(null, strategyId, 1, null)).id();
        cycle = strategyCycleStore.save(aStrategyCycle().id(null).strategyId(strategyId).strategyVersionId(versionId)
                .startAmount(new BigDecimal("1000.00")).startDate(LocalDate.of(2026, 12, 1)).build());
        position = cyclePositionStore.save(aCyclePosition().id(null).strategyCycleId(cycle.id()).deposit(new BigDecimal("1000.00")).holdings(BigDecimal.ZERO).build());
        reload();
    }

    @Test
    void 상세_저장은_부모와_옛_테이블에_같은_값을_남긴다() {
        saveAllDetails();
        reload();

        assertNoMismatch();
        assertThat(count("strategy_infinite_version", "strategy_version_id", versionId)).isOne();
        assertThat(count("strategy_vr_version", "strategy_version_id", versionId)).isOne();
        assertThat(count("strategy_cycle_vr", "strategy_cycle_id", cycle.id())).isOne();
        assertThat(count("cycle_position_infinite", "cycle_position_id", position.id())).isOne();
        assertThat(strategyStore.findVrDetail(versionId)).contains(vrDetail());
        assertThat(strategyCycleStore.findVrDetail(cycle.id())).contains(cycleVrDetail());
    }

    @Test
    void 부모_행의_다른_저장은_상세를_지우지_않는다() {
        saveAllDetails();
        reload();

        strategyCycleStore.save(cycle); // 같은 id로 다시 저장
        strategyCycleStore.updateStartAmount(cycle.id(), new BigDecimal("2000.00"));
        strategyCycleStore.markEnded(cycle.id(), new BigDecimal("2100.00"), LocalDate.of(2026, 12, 15));
        cyclePositionStore.save(position);
        cyclePositionStore.updateBalance(position.id(), new AccountBalance(3, new BigDecimal("50.00"), new BigDecimal("700.00")));
        reload();

        assertNoMismatch();
        assertThat(strategyCycleStore.findVrDetail(cycle.id())).contains(cycleVrDetail());
        assertThat(cyclePositionStore.findLatestInfiniteDetails(cycle.id(), 1)).containsExactly(new CyclePositionInfiniteDetail(position.id(), true));
    }

    @Test
    void 상세_저장은_같은_행을_다른_트랜잭션이_바꾼_값을_덮지_않는다() {
        strategyCycleStore.findVrDetail(cycle.id()); // 사이클을 먼저 읽어 둔다
        // 다른 트랜잭션이 바꾼 것처럼 영속성 컨텍스트를 거치지 않고 갱신한다
        jdbc.update("UPDATE trading.strategy_cycle SET start_amount = 5000.00 WHERE id = ?", cycle.id());

        strategyCycleStore.saveVrDetail(cycleVrDetail());
        reload();

        assertThat(strategyCycleStore.requireLatestByStrategyId(cycle.strategyId()).startAmount()).isEqualByComparingTo("5000.00");
    }

    @Test
    void 잠금_전에_읽은_사이클이라도_잠금_뒤에는_다른_트랜잭션이_바꾼_값을_읽는다() {
        strategyCycleStore.saveVrDetail(cycleVrDetail());
        reload();
        strategyCycleStore.requireLatestByStrategyId(cycle.strategyId()); // 투자금 추가·인출처럼 잠금 전에 읽는다
        // 잠금을 기다리는 동안 다른 트랜잭션이 커밋한 것처럼 영속성 컨텍스트를 거치지 않고 갱신한다
        jdbc.update("UPDATE trading.strategy_cycle SET vr_value = 9000.00, start_amount = 5000.00, end_date = DATE '2026-12-20' WHERE id = ?", cycle.id());

        strategyCycleStore.lockForUpdate(cycle.id());

        assertThat(strategyCycleStore.findVrDetail(cycle.id()).orElseThrow().value()).isEqualByComparingTo("9000.00");
        StrategyCycle current = strategyCycleStore.requireLatestByStrategyId(cycle.strategyId());
        assertThat(current.startAmount()).isEqualByComparingTo("5000.00");
        assertThat(current.isEnded()).isTrue();
    }

    @Test
    void 롤오버_보류_사유도_두_곳에_남는다() {
        strategyCycleStore.saveVrDetail(cycleVrDetail());
        reload();

        assertThat(strategyCycleStore.markRolloverHold(cycle.id(), VrRolloverHoldReason.NEGATIVE_DEPOSIT)).isTrue();
        reload();

        assertNoMismatch();
        assertThat(jdbc.queryForObject("SELECT vr_rollover_hold_reason FROM trading.strategy_cycle WHERE id = ?", String.class, cycle.id()))
                .isEqualTo("NEGATIVE_DEPOSIT");
    }

    @Test
    void 백필은_옛_테이블의_값을_부모로_복사하고_상세_없는_행은_NULL로_둔다() throws IOException {
        saveAllDetails();
        strategyCycleStore.markRolloverHold(cycle.id(), VrRolloverHoldReason.NON_POSITIVE_VALUE);
        CyclePosition manual = cyclePositionStore.save(aCyclePosition().id(null).strategyCycleId(cycle.id()).deposit(new BigDecimal("1000.00")).holdings(BigDecimal.ZERO).build()); // 상세 없는 수동 보정 행
        reload();
        // 직전 이미지가 옛 테이블에만 쓴 상태로 되돌린다
        jdbc.update("""
                UPDATE trading.strategy_version SET division_count = NULL, interval_weeks = NULL, band_width = NULL, recurring_amount = NULL,
                    initial_gradient = NULL, g_grace_weeks = NULL, g_step_weeks = NULL, g_max = NULL, initial_pool_limit_rate = NULL,
                    p_grace_weeks = NULL, p_step_weeks = NULL, pool_limit_floor = NULL WHERE id = ?""", versionId);
        jdbc.update("UPDATE trading.strategy_cycle SET vr_value = NULL, vr_gradient = NULL, vr_pool_limit_rate = NULL, vr_ramp_weeks = NULL, vr_rollover_hold_reason = NULL WHERE id = ?", cycle.id());
        jdbc.update("UPDATE trading.cycle_position SET reverse_mode = NULL WHERE id = ?", position.id());
        assertThat(MISMATCH_COUNTS).allSatisfy(sql -> assertThat(jdbc.queryForObject(sql, Integer.class)).isPositive());

        String sql = Files.readString(V32);
        jdbc.execute(sql.substring(sql.indexOf("-- 백필")));

        assertNoMismatch();
        assertThat(strategyStore.findInfiniteDetail(versionId)).contains(new StrategyInfiniteDetail(versionId, 30));
        assertThat(strategyStore.findVrDetail(versionId)).contains(vrDetail());
        assertThat(jdbc.queryForObject("SELECT reverse_mode FROM trading.cycle_position WHERE id = ?", Boolean.class, manual.id())).isNull();
    }

    @Test
    void 옛_테이블의_값_범위_제약이_부모에도_있다() {
        assertThat(jdbc.queryForList("""
                SELECT c.conname FROM pg_constraint c JOIN pg_class t ON t.oid = c.conrelid JOIN pg_namespace n ON n.oid = t.relnamespace
                WHERE n.nspname = 'trading' AND t.relname IN ('strategy_version', 'strategy_cycle') AND c.contype = 'c'
                """, String.class)).contains(
                "strategy_version_interval_weeks_check", "strategy_version_initial_gradient_check", "strategy_version_g_step_weeks_check",
                "strategy_version_g_max_check", "strategy_version_initial_pool_limit_rate_check", "strategy_version_p_step_weeks_check",
                "strategy_version_pool_limit_floor_check", "strategy_cycle_vr_gradient_check", "strategy_cycle_vr_pool_limit_rate_check",
                "strategy_cycle_vr_ramp_weeks_check");
        assertThatThrownBy(() -> jdbc.update("UPDATE trading.strategy_cycle SET vr_pool_limit_rate = 1.01 WHERE id = ?", cycle.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private void saveAllDetails() {
        // 한 버전이 INFINITE·VR 상세를 함께 갖는 일은 없지만 컬럼이 서로 독립이라 한 행으로 확인한다
        strategyStore.saveInfiniteDetail(new StrategyInfiniteDetail(versionId, 30));
        strategyStore.saveVrDetail(vrDetail());
        strategyCycleStore.saveVrDetail(cycleVrDetail());
        cyclePositionStore.saveInfiniteDetail(new CyclePositionInfiniteDetail(position.id(), true));
    }

    // 값이 모두 달라야 컬럼이 서로 바뀐 매핑을 잡는다
    private StrategyVrDetail vrDetail() {
        return new StrategyVrDetail(versionId, 2, new BigDecimal("15.50"), 250, 10, 52, 27, 20,
                new BigDecimal("0.75"), 53, 28, new BigDecimal("0.50"));
    }

    private StrategyCycleVrDetail cycleVrDetail() {
        return new StrategyCycleVrDetail(cycle.id(), new BigDecimal("4321.12"), 11, new BigDecimal("0.65"), 6L);
    }

    private void assertNoMismatch() {
        assertThat(MISMATCH_COUNTS).allSatisfy(sql -> assertThat(jdbc.queryForObject(sql, Integer.class)).isZero());
    }

    private Integer count(String table, String idColumn, UUID id) {
        return jdbc.queryForObject("SELECT count(*) FROM trading." + table + " WHERE " + idColumn + " = ?", Integer.class, id);
    }

    private void reload() {
        em.flush();
        em.clear();
    }
}
