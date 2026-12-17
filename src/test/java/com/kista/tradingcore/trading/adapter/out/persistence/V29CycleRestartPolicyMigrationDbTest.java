package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.shared.support.DataJpaTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// V29 전체 SQL을 실 DB의 임시 테이블에서 다시 실행해 옛 cycle_seed_type이 자동 시작·재투자 비율로 옮겨지는지 확인한다
// (trading.strategy에는 이미 적용돼 cycle_seed_type이 없으므로, 옛 컬럼만 가진 세션 임시 테이블로 대상을 바꿔 돌린다 — 테스트 트랜잭션 롤백으로 함께 사라진다)
class V29CycleRestartPolicyMigrationDbTest extends DataJpaTestBase {

    private static final Path V29 = Path.of("src/main/resources/db/migration-trading/V29__strategy_cycle_restart_policy.sql"); // workingDir=루트
    private static final String TEMP = "pg_temp.v29_strategy";

    @Autowired JdbcTemplate jdbc;

    @Test
    void 옛_시드_정책을_자동_시작과_재투자_비율로_옮기고_옛_컬럼을_지운다() throws IOException {
        jdbc.execute("CREATE TEMP TABLE v29_strategy (id INTEGER PRIMARY KEY, cycle_seed_type VARCHAR(20) DEFAULT 'NONE' NOT NULL)");
        jdbc.update("INSERT INTO " + TEMP + " (id, cycle_seed_type) VALUES (1, 'NONE'), (2, 'MAINTAIN'), (3, 'MAX')");

        jdbc.execute(migrationSql());

        assertThat(policy(1)).containsEntry("cycle_auto_start", false).containsEntry("cycle_reinvest_percent", 100);
        assertThat(policy(2)).containsEntry("cycle_auto_start", true).containsEntry("cycle_reinvest_percent", 0);
        assertThat(policy(3)).containsEntry("cycle_auto_start", true).containsEntry("cycle_reinvest_percent", 100);
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM information_schema.columns
                WHERE table_name = 'v29_strategy' AND column_name = 'cycle_seed_type'""", Integer.class)).isZero();
    }

    @Test
    void 재투자_비율은_0_미만이나_100_초과를_DB가_거절한다() throws IOException {
        jdbc.execute("CREATE TEMP TABLE v29_strategy (id INTEGER PRIMARY KEY, cycle_seed_type VARCHAR(20) DEFAULT 'NONE' NOT NULL)");
        jdbc.execute(migrationSql());

        jdbc.update("INSERT INTO " + TEMP + " (id, cycle_reinvest_percent) VALUES (1, 0), (2, 100)");
        assertThatThrownBy(() -> jdbc.update("INSERT INTO " + TEMP + " (id, cycle_reinvest_percent) VALUES (3, 101)"))
                .hasMessageContaining("strategy_cycle_reinvest_percent_check");
    }

    // 대상 테이블만 임시 테이블로 바꾼 V29 전문
    private static String migrationSql() throws IOException {
        String sql = Files.readString(V29, StandardCharsets.UTF_8);
        assertThat(sql).contains("trading.strategy ");
        return sql.replace("trading.strategy ", TEMP + " ").replace("trading.strategy\n", TEMP + "\n");
    }

    private Map<String, Object> policy(int id) {
        return jdbc.queryForMap("SELECT cycle_auto_start, cycle_reinvest_percent FROM " + TEMP + " WHERE id = ?", id);
    }
}
