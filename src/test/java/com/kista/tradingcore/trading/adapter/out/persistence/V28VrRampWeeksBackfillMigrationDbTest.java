package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.shared.platform.time.TimeZones;
import com.kista.shared.support.DataJpaTestBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// V28 백필 SQL을 실 DB에서 다시 실행해 기존 VR 사이클의 램프 주수가 일정대로 채워지는지 확인한다
// (컬럼 추가 문은 이미 적용돼 있으므로 백필 문(WITH RECURSIVE …)만 다시 돌린다)
@Execution(ExecutionMode.SAME_THREAD)
class V28VrRampWeeksBackfillMigrationDbTest extends DataJpaTestBase {

    private static final Path V28 = Path.of("src/main/resources/db/migration-trading/V28__strategy_cycle_vr_ramp_weeks.sql"); // workingDir=루트

    @Autowired JdbcTemplate jdbc;

    @Test
    void 정기_롤오버는_주기를_더하고_재설정_사이클은_실제_경과_주수를_내림한다() throws IOException {
        UUID account = insertAccount();
        UUID strategy = insertStrategy(account);
        UUID v1 = insertVersion(strategy, 1);
        // 2026-12-22(화) 시작 2주 주기 — 01-05 롤오버, 01-19 due를 MLK로 01-16에 당겨 롤오버(3일 앞당김)
        UUID c1 = insertCycle(strategy, v1, "2026-12-22", "2027-01-05");
        UUID c2 = insertCycle(strategy, v1, "2027-01-05", "2027-01-16");
        UUID c3 = insertCycle(strategy, v1, "2027-01-16", "2027-02-07");
        // 02-07 운영 중 재설정(새 버전) — 최초 시작부터 47일 = 6주 5일 → 내림 6주(반올림이면 7주), 이전 4주보다 크다
        UUID c4 = insertEventCycle(strategy, 2, 2, "2027-02-07", "2027-02-21");
        UUID v2 = versionOf(c4);
        // 02-21 정기 롤오버 — 6 + 2 = 8주(최초 시작부터 61일을 반올림하면 9주)
        UUID c5 = insertCycle(strategy, v2, "2027-02-21", null);

        jdbc.execute(backfillSql());

        assertThat(rampWeeks(c1)).isZero();
        assertThat(rampWeeks(c2)).isEqualTo(2);
        assertThat(rampWeeks(c3)).isEqualTo(4);
        assertThat(rampWeeks(c4)).isEqualTo(6);
        assertThat(rampWeeks(c5)).isEqualTo(8);
    }

    @Test
    void 휴장_앞당김이_4일_쌓여도_롤오버_사슬은_일정대로_센다() throws IOException {
        UUID strategy = insertStrategy(insertAccount());
        UUID v1 = insertVersion(strategy, 1);
        // KST 12-22(화) 시작 → 01-05 → 01-16(토, 3일 당김) → … → 03-13(토) → 03-26(금, 1일 더 당김) — 03-26 사이클은 일정상 14주
        // 최초 시작부터 94일이라 일수 반올림이면 13주
        String[] starts = {"2026-12-22", "2027-01-05", "2027-01-16", "2027-01-30", "2027-02-13", "2027-02-27", "2027-03-13", "2027-03-26"};
        UUID last = null;
        for (int i = 0; i < starts.length; i++) {
            last = insertCycle(strategy, v1, starts[i], i + 1 < starts.length ? starts[i + 1] : null);
        }

        jdbc.execute(backfillSql());

        assertThat(rampWeeks(last)).isEqualTo(14); // 8번째 사이클 = 7번 롤오버 × 2주
    }

    @Test
    void 시작_후_재설정_뒤_새_버전으로_연_정기_롤오버도_주기를_더한다() throws IOException {
        UUID strategy = insertStrategy(insertAccount());
        UUID v1 = insertVersion(strategy, 1);
        UUID v2 = insertVersion(strategy, 2, 2, kst("2026-06-20", 10)); // 06-20 시작 후 재설정 — 버전만 발급, 롤오버(06-26)보다 며칠 앞선다
        // 06-01 시작 2주 주기 → due 06-15를 06-12로 3일 당겨 롤오버
        insertCycle(strategy, v1, "2026-06-01", "2026-06-12");
        UUID pulled = insertCycle(strategy, v1, "2026-06-12", "2026-06-26");
        // 그 사이 시작 후 재설정은 버전만 새로 내고(사이클을 열지 않음), 06-26 정기 롤오버가 새 버전(v2)으로 사이클을 연다
        // 버전만 보면 재설정 사이클로 오인해 최초 시작부터 25일 = 내림 3주가 된다 — 일정상 2 + 2 = 4주
        UUID rolled = insertCycle(strategy, v2, "2026-06-26", null);

        jdbc.execute(backfillSql());

        assertThat(rampWeeks(pulled)).isEqualTo(2);
        assertThat(rampWeeks(rolled)).isEqualTo(4);
    }

    @Test
    void 운영_중_재설정이나_투자금_조정이_due_6일_안에_연_사이클은_정기_롤오버로_보지_않는다() throws IOException {
        UUID strategy = insertStrategy(insertAccount());
        UUID v1 = insertVersion(strategy, 1);
        // 06-02(화) 시작 2주 주기 — due 06-16 5일 전인 06-11에 현금 인출(main: 새 버전 + 오늘 시작 새 사이클을 한 트랜잭션에서)
        UUID first = insertCycle(strategy, v1, "2026-06-02", "2026-06-11");
        UUID withdrawn = insertEventCycle(strategy, 2, 2, "2026-06-11", "2026-06-25");
        UUID v2 = versionOf(withdrawn);
        // 그 뒤 정기 롤오버 06-25, 07-09 — 같은 버전
        UUID rolled = insertCycle(strategy, v2, "2026-06-25", "2026-07-09");
        UUID next = insertCycle(strategy, v2, "2026-07-09", null);

        jdbc.execute(backfillSql());

        // 인출 사이클 = 최초 시작부터 9일 내림 1주(정기 롤오버로 보면 2주), 이후 사슬 3·5주(main이 06-25 롤오버에 쓴 주수도 3)
        assertThat(rampWeeks(first)).isZero();
        assertThat(rampWeeks(withdrawn)).isEqualTo(1);
        assertThat(rampWeeks(rolled)).isEqualTo(3);
        assertThat(rampWeeks(next)).isEqualTo(5);
    }

    @Test
    void 일주_주기는_사이클_중_어느_날_연_재설정_사이클도_정기_롤오버로_보지_않는다() throws IOException {
        UUID strategy = insertStrategy(insertAccount());
        UUID v1 = insertVersion(strategy, 1, 1, kst("2026-05-01", 9));
        // 06-02(화) 시작 1주 주기 — 06-04 운영 중 재설정(6일 창이 사이클 전체를 덮는다), 06-11 정기 롤오버
        insertCycle(strategy, v1, "2026-06-02", "2026-06-04");
        UUID reconfigured = insertEventCycle(strategy, 2, 1, "2026-06-04", "2026-06-11");
        UUID rolled = insertCycle(strategy, versionOf(reconfigured), "2026-06-11", null);

        jdbc.execute(backfillSql());

        assertThat(rampWeeks(reconfigured)).isZero(); // 최초 시작부터 2일 내림 0주
        assertThat(rampWeeks(rolled)).isEqualTo(1);
    }

    @Test
    void 사이클이_하나뿐인_전략은_0주() throws IOException {
        UUID strategy = insertStrategy(insertAccount());
        UUID cycle = insertCycle(strategy, insertVersion(strategy, 1), "2026-12-01", null);

        jdbc.execute(backfillSql());

        assertThat(rampWeeks(cycle)).isZero();
    }

    private static String backfillSql() throws IOException {
        String sql = Files.readString(V28, StandardCharsets.UTF_8);
        return sql.substring(sql.indexOf("WITH RECURSIVE"));
    }

    private Integer rampWeeks(UUID cycleId) {
        return jdbc.queryForObject("SELECT ramp_weeks FROM trading.strategy_cycle_vr WHERE strategy_cycle_id = ?", Integer.class, cycleId);
    }

    private UUID insertAccount() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.accounts (id, user_id, broker, nickname, app_key, secret_key) VALUES (?, ?, 'TOSS', 'test', 'k', 's')",
                id, UUID.randomUUID());
        return id;
    }

    private UUID insertStrategy(UUID accountId) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker) VALUES (?, ?, 'VR', 'TQQQ')", id, accountId);
        return id;
    }

    // 2주 주기 VR 버전 — 모든 사이클보다 먼저 발급
    private UUID insertVersion(UUID strategyId, int versionNo) {
        return insertVersion(strategyId, versionNo, 2, kst("2026-01-01", 9));
    }

    // created_at: 버전 발급 시각 — 백필이 main 시절 재설정(사이클과 같은 트랜잭션에서 발급)을 가르는 기준
    private UUID insertVersion(UUID strategyId, int versionNo, int intervalWeeks, OffsetDateTime createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, ?, ?)",
                id, strategyId, versionNo, createdAt);
        jdbc.update("""
                INSERT INTO trading.strategy_vr_version (strategy_version_id, interval_weeks, band_width, recurring_amount, initial_gradient,
                    g_grace_weeks, g_step_weeks, g_max, initial_pool_limit_rate, p_grace_weeks, p_step_weeks, pool_limit_floor)
                VALUES (?, ?, 15, 0, 10, 52, 26, 20, 0.75, 52, 26, 0.50)""", id, intervalWeeks);
        return id;
    }

    // 사이클 + VR 상세(램프 주수 NULL — 컬럼 추가 직후 상태), 생성 시각은 시작일 아침 롤오버 배치(06:00 KST)
    private UUID insertCycle(UUID strategyId, UUID versionId, String startDate, String endDate) {
        return insertCycle(strategyId, versionId, startDate, endDate, kst(startDate, 6));
    }

    private UUID insertCycle(UUID strategyId, UUID versionId, String startDate, String endDate, OffsetDateTime createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, start_date, end_date, open_amount, created_at) VALUES (?, ?, ?, 1000, ?, ?, 1000, ?)",
                id, strategyId, versionId, LocalDate.parse(startDate), endDate != null ? LocalDate.parse(endDate) : null, createdAt);
        jdbc.update("INSERT INTO trading.strategy_cycle_vr (strategy_cycle_id, value, gradient, pool_limit_rate, ramp_weeks) VALUES (?, 1000, 10, 0.75, NULL)", id);
        return id;
    }

    // main 시절 운영 중 재설정·VR 투자금 추가·인출 — 새 버전과 오늘 시작 새 사이클을 한 트랜잭션에서 수 ms 차이로 만든다(낮 14:00 KST)
    private UUID insertEventCycle(UUID strategyId, int versionNo, int intervalWeeks, String startDate, String endDate) {
        OffsetDateTime issuedAt = kst(startDate, 14);
        UUID versionId = insertVersion(strategyId, versionNo, intervalWeeks, issuedAt);
        return insertCycle(strategyId, versionId, startDate, endDate, issuedAt.plus(Duration.ofMillis(15)));
    }

    private UUID versionOf(UUID cycleId) {
        return jdbc.queryForObject("SELECT strategy_version_id FROM trading.strategy_cycle WHERE id = ?", UUID.class, cycleId);
    }

    private static OffsetDateTime kst(String date, int hour) {
        return LocalDate.parse(date).atTime(hour, 0).atZone(TimeZones.KST).toOffsetDateTime();
    }
}
