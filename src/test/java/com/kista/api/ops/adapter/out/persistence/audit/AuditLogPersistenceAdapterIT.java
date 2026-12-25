package com.kista.api.ops.adapter.out.persistence.audit;

import com.kista.api.ops.domain.model.AuditAction;
import com.kista.api.ops.domain.model.RuntimeSettings;
import com.kista.shared.kernel.StrategyType;
import com.kista.api.ops.domain.model.BenchmarkSettings;
import com.kista.shared.support.DataJpaTestBase;
import com.kista.api.ops.domain.model.AuditLog;
import com.kista.shared.platform.page.InstantKeyset;
import com.kista.shared.platform.time.KstDateRange;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// application-test.yml 로 연결된 로컬 PostgreSQL 위에서 AuditLogPersistenceAdapter JPA 저장/조회 검증
// @DataJpaTest가 JPA Auditing(@EnableJpaAuditing)을 자동 활성화하므로 JpaAuditingConfig import 불필요
@Tag("integration")
@Import(AuditLogPersistenceAdapter.class)
@DisplayName("AuditLogPersistenceAdapter — PG 통합 테스트")
class AuditLogPersistenceAdapterIT extends DataJpaTestBase {

    @Autowired AuditLogJpaRepository repo;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired EntityManager entityManager;

    AuditLogPersistenceAdapter adapter;

    @BeforeEach
    void setUp() {
        adapter = new AuditLogPersistenceAdapter(repo, entityManager);
    }

    private void insertAdmin(UUID adminId) {
        jdbcTemplate.update(
                "INSERT INTO users (id, kakao_id, status, role, notification_channel, created_at, updated_at) VALUES (?, ?, ?, ?, ?, now(), now())",
                adminId, "kakao_" + adminId, "ACTIVE", "USER", "TELEGRAM");
    }

    @Test
    @DisplayName("log() — payload 직렬화 후 PG에 저장, findById로 복원")
    void log_and_find_by_id() {
        UUID adminId = UUID.randomUUID();
        UUID targetId = UUID.randomUUID();
        Map<String, Object> payload = Map.of("before", "PENDING", "after", "ACTIVE");
        insertAdmin(adminId);

        adapter.log(adminId, AuditAction.USER_APPROVE, targetId, payload);
        // 1차 캐시(identity map)에 남은 인스턴스가 아니라 DB에 저장된 jsonb를 실제로 역직렬화해 읽는지 검증
        entityManager.flush();
        entityManager.clear();

        // findAll로 방금 저장된 행의 id를 가져옴
        List<AuditLog> all = adapter.findPage(new KstDateRange(null, null), null, 50);
        assertThat(all).isNotEmpty();

        AuditLog saved = all.getFirst();
        assertThat(saved.adminId()).isEqualTo(adminId);
        assertThat(saved.action()).isEqualTo("USER_APPROVE");
        assertThat(saved.targetType()).isEqualTo("USER");
        assertThat(saved.targetId()).isEqualTo(targetId);
        assertThat(saved.payload()).containsKey("before");
    }

    @Test
    @DisplayName("findById() — 없는 id 조회 시 NoSuchElementException")
    void findById_throws_when_not_found() {
        assertThatThrownBy(() -> adapter.findById(UUID.randomUUID()))
                .isInstanceOf(NoSuchElementException.class);
    }

    @Test
    @DisplayName("findPage() — 최신순 반환")
    void findPage_returns_list_ordered_by_created_at_desc() {
        UUID adminId = UUID.randomUUID();
        insertAdmin(adminId);
        adapter.log(adminId, AuditAction.USER_APPROVE, UUID.randomUUID(), null);
        adapter.log(adminId, AuditAction.USER_REJECT, UUID.randomUUID(), null);

        List<AuditLog> all = adapter.findPage(new KstDateRange(null, null), null, 50);
        assertThat(all).hasSizeGreaterThanOrEqualTo(2);
        // 최신순 — ACTION_B가 더 나중에 저장됐으므로 앞에 와야 함
        assertThat(all.getFirst().action()).isEqualTo("USER_REJECT");
    }

    // created_at을 지정해 행 삽입 — keyset 경계·동률 검증용
    private UUID insertAt(String createdAt, String action) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO public.audit_logs (id, action, created_at) VALUES (?, ?, ?::timestamptz)", id, action, createdAt);
        return id;
    }

    @Test
    @DisplayName("findPage() — 기간 필터는 from 포함·to 미포함, 100건 상한 없이 limit만큼 반환")
    void findPage_filters_range_without_fixed_limit() {
        insertAt("2026-03-01T00:00:00Z", "BEFORE");
        insertAt("2026-03-02T00:00:00Z", "IN_START");
        insertAt("2026-03-03T23:59:59Z", "IN_END");
        insertAt("2026-03-04T00:00:00Z", "AFTER");
        KstDateRange range = new KstDateRange(Instant.parse("2026-03-02T00:00:00Z"), Instant.parse("2026-03-04T00:00:00Z"));

        List<AuditLog> result = adapter.findPage(range, null, 200);

        assertThat(result).extracting(AuditLog::action).containsExactly("IN_END", "IN_START");
    }

    @Test
    @DisplayName("findPage() — keyset 두 번째 페이지는 커서 다음부터, 같은 created_at은 id 내림차순 tie-breaker")
    void findPage_keyset_second_page_and_tie_breaker() {
        UUID a = insertAt("2026-03-05T00:00:00.123456Z", "TIE_A");
        UUID b = insertAt("2026-03-05T00:00:00.123456Z", "TIE_B");
        insertAt("2026-03-04T00:00:00Z", "OLDER");
        KstDateRange all = new KstDateRange(Instant.parse("2026-03-01T00:00:00Z"), Instant.parse("2026-03-06T00:00:00Z"));

        List<AuditLog> first = adapter.findPage(all, null, 2);
        AuditLog last = first.getLast();
        List<AuditLog> second = adapter.findPage(all, new InstantKeyset(last.createdAt(), last.id()), 2);

        // 첫 페이지는 동률 두 행(id 큰 쪽 먼저), 둘째 페이지는 그 다음 OLDER 하나
        UUID hi = a.toString().compareTo(b.toString()) > 0 ? a : b;
        assertThat(first).extracting(AuditLog::id).startsWith(hi).containsExactlyInAnyOrder(a, b);
        assertThat(second).extracting(AuditLog::action).containsExactly("OLDER");
    }

    @Test
    @DisplayName("log() — 설정 record가 든 payload도 jsonb로 저장·복원된다")
    void log_settingsRecordPayload() {
        UUID adminId = UUID.randomUUID();
        insertAdmin(adminId);
        RuntimeSettings policy = RuntimeSettings.defaults();

        adapter.log(adminId, AuditAction.RUNTIME_SETTINGS_UPDATE, null,
                Map.of("VR", Map.of("before", policy.strategy(StrategyType.VR), "after", policy.strategy(StrategyType.VR)),
                        "benchmarks", Map.of("before", BenchmarkSettings.defaults())));
        entityManager.flush();
        entityManager.clear();

        String stored = jdbcTemplate.queryForObject(
                "SELECT payload #>> '{VR,after,ticker,defaultValue}' FROM public.audit_logs WHERE admin_id = ?", String.class, adminId);
        assertThat(stored).isEqualTo("TQQQ");
        assertThat(adapter.findPage(new KstDateRange(null, null), null, 50).getFirst().payload()).containsKeys("VR", "benchmarks");
    }
}
