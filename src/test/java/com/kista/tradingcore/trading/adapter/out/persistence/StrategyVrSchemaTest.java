package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.shared.support.DataJpaTestBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

@Execution(ExecutionMode.SAME_THREAD)
class StrategyVrSchemaTest extends DataJpaTestBase {

    @Autowired JdbcTemplate jdbcTemplate;

    // 상세가 없는 종류의 행은 NULL이라 모든 상세 컬럼이 NULL을 허용한다 — 종류별 필수 여부는 Store가 맡는다
    @Test
    void strategyVersion_holdsVrDetailColumns() {
        assertThat(columnSpecs("strategy_version", "interval_weeks", "band_width", "recurring_amount", "initial_gradient", "g_grace_weeks",
                "g_step_weeks", "g_max", "initial_pool_limit_rate", "p_grace_weeks", "p_step_weeks", "pool_limit_floor"))
                .containsExactly("band_width:numeric:YES", "g_grace_weeks:integer:YES", "g_max:integer:YES", "g_step_weeks:integer:YES",
                        "initial_gradient:integer:YES", "initial_pool_limit_rate:numeric:YES", "interval_weeks:integer:YES",
                        "p_grace_weeks:integer:YES", "p_step_weeks:integer:YES", "pool_limit_floor:numeric:YES", "recurring_amount:integer:YES");
        assertThat(checkConstraints("strategy_version"))
                .anyMatch(d -> d.contains("interval_weeks > 0"))
                .anyMatch(d -> d.contains("g_max >= initial_gradient"));
    }

    @Test
    void strategyCycle_holdsVrDetailColumns() {
        assertThat(columnSpecs("strategy_cycle", "vr_value", "vr_gradient", "vr_pool_limit_rate", "vr_ramp_weeks", "vr_rollover_hold_reason"))
                .containsExactly("vr_gradient:integer:YES", "vr_pool_limit_rate:numeric:YES", "vr_ramp_weeks:integer:YES",
                        "vr_rollover_hold_reason:character varying:YES", "vr_value:numeric:YES");
        assertThat(checkConstraints("strategy_cycle"))
                .anyMatch(d -> d.contains("vr_gradient > 0"))
                .anyMatch(d -> d.contains("vr_ramp_weeks >= 0"))
                .anyMatch(d -> d.contains("vr_pool_limit_rate > (0)::numeric") && d.contains("vr_pool_limit_rate <= (1)::numeric"));
    }

    @Test
    void detailTables_areDropped() {
        assertThat(jdbcTemplate.queryForList("""
                SELECT table_name FROM information_schema.tables
                WHERE table_schema = 'trading'
                  AND table_name IN ('strategy_infinite_version', 'strategy_vr_version', 'strategy_cycle_vr', 'cycle_position_infinite')
                """, String.class)).isEmpty();
    }

    // 컬럼 "이름:타입:NULL허용" — 파일 텍스트가 아닌 실제 DB 카탈로그로 규약을 검사한다
    private java.util.List<String> columnSpecs(String table, String... columns) {
        return jdbcTemplate.queryForList("""
                SELECT column_name || ':' || data_type || ':' || is_nullable
                FROM information_schema.columns
                WHERE table_schema = 'trading' AND table_name = ? AND column_name = ANY (?)
                ORDER BY column_name
                """, String.class, table, columns);
    }

    private java.util.List<String> checkConstraints(String table) {
        return jdbcTemplate.queryForList("""
                SELECT pg_get_constraintdef(c.oid)
                FROM pg_constraint c
                JOIN pg_class t ON t.oid = c.conrelid
                JOIN pg_namespace n ON n.oid = t.relnamespace
                WHERE n.nspname = 'trading' AND t.relname = ? AND c.contype = 'c'
                """, String.class, table);
    }
}
