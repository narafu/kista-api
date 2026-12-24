package com.kista.api.ops.adapter.out.persistence.audit;

import com.kista.shared.support.DataJpaTestBase;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.api.ops.domain.model.AppErrorLog;
import com.kista.shared.platform.page.InstantKeyset;
import com.kista.shared.platform.time.KstDateRange;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.PlatformTransactionManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// application-test.yml 로 연결된 로컬 PostgreSQL 위에서 AppErrorLogPersistenceAdapter JPA 저장/조회 검증
// context 필드(Map<String,String>, jsonb)가 Hibernate를 통해 실제로 왕복되는지가 이 테스트의 핵심
@Tag("integration")
@Import(AppErrorLogPersistenceAdapter.class)
@DisplayName("AppErrorLogPersistenceAdapter — PG 통합 테스트")
class AppErrorLogPersistenceAdapterIT extends DataJpaTestBase {

    @Autowired AppErrorLogJpaRepository repo;
    @Autowired EntityManager entityManager;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired PlatformTransactionManager txManager; // 어댑터의 REQUIRES_NEW 저장은 테스트 트랜잭션 밖에서 커밋된다

    private static final Instant NOW = Instant.now(FixedClockTestConfig.FIXED);

    AppErrorLogPersistenceAdapter adapter;

    @BeforeEach
    void setUp() {
        adapter = new AppErrorLogPersistenceAdapter(repo, txManager, FixedClockTestConfig.FIXED, entityManager);
    }

    // REQUIRES_NEW로 커밋된 행은 @DataJpaTest 롤백 대상이 아니라 별도 트랜잭션으로 정리
    @AfterEach
    void cleanUpCommittedRows() {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.executeWithoutResult(status -> repo.deleteAll());
    }

    // 수정은 별도 트랜잭션에서 커밋 — 테스트 트랜잭션이 행 락을 쥐면 @AfterEach 정리(REQUIRES_NEW)가 교착한다
    private void inNewTx(Runnable work) {
        TransactionTemplate tx = new TransactionTemplate(txManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        tx.executeWithoutResult(status -> work.run());
    }

    @Test
    @DisplayName("save() — context Map을 jsonb로 저장 후 findPage로 왕복 복원")
    void save_and_findPage_roundtrips_context() {
        Instant from = Instant.now().minusSeconds(60);

        adapter.save("TypeError", "cannot read property", "at foo()\nat bar()",
                java.util.Map.of("pathname", "/login", "caller", "TradingService"));
        // 1차 캐시(identity map)에 남은 인스턴스가 아니라 DB에 저장된 jsonb를 실제로 역직렬화해 읽는지 검증
        entityManager.flush();
        entityManager.clear();

        Instant to = Instant.now().plusSeconds(1);
        List<AppErrorLog> result = adapter.findPage(new KstDateRange(from, to), null, 50);

        // 다른 IT가 같은 시간 창에 남긴 행이 섞일 수 있어 자기 행(메시지)만 고른다
        AppErrorLog saved = result.stream().filter(log -> "cannot read property".equals(log.message())).findFirst().orElseThrow();
        assertThat(saved.errorType()).isEqualTo("TypeError");
        assertThat(saved.message()).isEqualTo("cannot read property");
        assertThat(saved.context()).containsEntry("pathname", "/login").containsEntry("caller", "TradingService");
    }

    @Test
    @DisplayName("resolve() 뒤 목록에서 빠지고 resolved_at이 채워진다")
    void resolve_excludesFromFindRecent() {
        // 다른 IT가 실시간 시계로 같은 시간 창에 오류 로그를 남길 수 있어 고유 메시지로 자기 행만 고른다
        String marker = "resolve-" + UUID.randomUUID();
        adapter.save("TypeError", marker, "s", java.util.Map.of());
        Instant from = Instant.now().minusSeconds(60);
        Instant to = Instant.now().plusSeconds(1);
        AppErrorLog saved = adapter.findPage(new KstDateRange(from, to), null, 50).stream()
                .filter(log -> marker.equals(log.message())).findFirst().orElseThrow();

        inNewTx(() -> adapter.resolve(saved.id()));
        entityManager.clear();

        assertThat(adapter.findPage(new KstDateRange(from, to), null, 50))
                .extracting(AppErrorLog::id).doesNotContain(saved.id());
        assertThat(jdbcTemplate.queryForObject(
                "SELECT count(*) FROM public.app_error_logs WHERE id = ? AND resolved_at IS NOT NULL",
                Integer.class, saved.id())).isEqualTo(1);
    }

    @Test
    @DisplayName("이미 처리된 id 재처리는 NoSuchElementException이고 시각을 덮어쓰지 않는다")
    void resolve_alreadyResolved_throwsNotFound() {
        adapter.save("TypeError", "m", "s", java.util.Map.of());
        AppErrorLog saved = adapter.findPage(new KstDateRange(Instant.now().minusSeconds(60), Instant.now().plusSeconds(1)), null, 50).getFirst();
        inNewTx(() -> adapter.resolve(saved.id()));
        entityManager.clear();

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> adapter.resolve(saved.id()))
                .isInstanceOf(java.util.NoSuchElementException.class);
    }

    // created_at을 지정해 행 삽입 — keyset 경계·동률·미처리 필터 검증용
    private UUID insertAt(String createdAt, boolean resolved) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO public.app_error_logs (id, error_type, created_at, resolved_at) VALUES (?, 'T', ?::timestamptz, ?)",
                id, createdAt, resolved ? java.sql.Timestamp.from(Instant.parse(createdAt)) : null);
        return id;
    }

    @Test
    @DisplayName("findPage() — 처리된 행·기간 밖 행 제외, keyset 두 번째 페이지와 id tie-breaker")
    void findPage_filters_and_keyset() {
        UUID a = insertAt("2026-03-05T00:00:00.123456Z", false);
        UUID b = insertAt("2026-03-05T00:00:00.123456Z", false);
        UUID older = insertAt("2026-03-04T00:00:00Z", false);
        insertAt("2026-03-04T12:00:00Z", true);   // 처리 완료 — 제외
        insertAt("2026-02-01T00:00:00Z", false);  // 기간 밖 — 제외
        KstDateRange range = new KstDateRange(Instant.parse("2026-03-01T00:00:00Z"), Instant.parse("2026-03-06T00:00:00Z"));

        List<AppErrorLog> first = adapter.findPage(range, null, 2);
        AppErrorLog last = first.getLast();
        List<AppErrorLog> second = adapter.findPage(range, new InstantKeyset(last.createdAt(), last.id()), 2);

        UUID hi = a.toString().compareTo(b.toString()) > 0 ? a : b;
        assertThat(first).extracting(AppErrorLog::id).startsWith(hi).containsExactlyInAnyOrder(a, b);
        assertThat(second).extracting(AppErrorLog::id).containsExactly(older);
    }

    // 삭제가 REQUIRES_NEW라 테스트 행도 먼저 커밋한다(정리는 @AfterEach)
    private UUID insertCommitted(String type, Duration createdAgo, Duration resolvedAgo) {
        UUID id = UUID.randomUUID();
        inNewTx(() -> jdbcTemplate.update("INSERT INTO public.app_error_logs (id, error_type, created_at, resolved_at) VALUES (?, ?, ?, ?)",
                id, type, Timestamp.from(NOW.minus(createdAgo)), resolvedAgo == null ? null : Timestamp.from(NOW.minus(resolvedAgo))));
        return id;
    }

    @Test
    @DisplayName("deleteExpired() — 처리 30일·전체 90일이 지난 행만 지우고 유형별 건수를 돌려준다")
    void deleteExpired_boundaries() {
        insertCommitted("Resolved", Duration.ofDays(40), Duration.ofDays(31));
        UUID resolvedRecently = insertCommitted("Resolved", Duration.ofDays(40), Duration.ofDays(29));
        insertCommitted("Old", Duration.ofDays(91), null);
        insertCommitted("Old", Duration.ofDays(91), Duration.ofDays(1)); // 최근에 처리했어도 전체 기한이 지나면 지운다
        UUID unresolved = insertCommitted("Old", Duration.ofDays(89), null);

        var deleted = adapter.deleteExpired(NOW.minus(Duration.ofDays(30)), NOW.minus(Duration.ofDays(90)));

        assertThat(deleted).containsEntry("Resolved", 1L).containsEntry("Old", 2L);
        assertThat(jdbcTemplate.queryForList("SELECT id FROM public.app_error_logs WHERE error_type IN ('Resolved', 'Old')", UUID.class))
                .containsExactlyInAnyOrder(resolvedRecently, unresolved);
    }

    @Test
    @DisplayName("deleteExpired() — 한 번에 지우는 상한(1,000건)을 넘어도 남기지 않는다")
    void deleteExpired_moreThanOneChunk() {
        inNewTx(() -> jdbcTemplate.update("INSERT INTO public.app_error_logs (id, error_type, created_at) "
                + "SELECT gen_random_uuid(), 'Bulk', ? FROM generate_series(1, 1001)", Timestamp.from(NOW.minus(Duration.ofDays(91)))));

        assertThat(adapter.deleteExpired(NOW.minus(Duration.ofDays(30)), NOW.minus(Duration.ofDays(90)))).containsEntry("Bulk", 1001L);
    }
}
