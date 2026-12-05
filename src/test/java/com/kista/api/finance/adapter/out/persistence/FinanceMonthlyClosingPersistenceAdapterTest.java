package com.kista.api.finance.adapter.out.persistence;

import com.kista.shared.support.DataJpaTestBase;
import com.kista.api.finance.domain.model.MonthlyClosing;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// (group_id, month)/(user_id, month) 유니크 partial index 위 네이티브 upsert 검증 — race 없는 in-place 갱신이 핵심
@Import(FinanceMonthlyClosingPersistenceAdapter.class)
@Execution(ExecutionMode.SAME_THREAD)
class FinanceMonthlyClosingPersistenceAdapterTest extends DataJpaTestBase {

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired EntityManager entityManager;
    @Autowired FinanceMonthlyClosingPersistenceAdapter adapter;

    private UUID userId;
    private UUID groupId;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        groupId = UUID.randomUUID();

        jdbcTemplate.update(
                "INSERT INTO users (id, kakao_id, status, role, created_at, updated_at) VALUES (?, ?, ?, ?, now(), now())",
                userId, "kakao_" + userId, "ACTIVE", "USER");
        jdbcTemplate.update(
                "INSERT INTO finance_groups (id, created_at, updated_at) VALUES (?, now(), now())",
                groupId);
    }

    @Test
    void upsert_group_sameGroupAndMonth_updatesInPlace_notDuplicateKey() {
        adapter.upsert(groupId, userId, "2026-08", true);
        adapter.upsert(groupId, userId, "2026-08", false);

        Integer rowCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM finance_monthly_closings WHERE group_id = ? AND month = ?",
                Integer.class, groupId, "2026-08");
        assertThat(rowCount).isEqualTo(1);
    }

    @Test
    void upsert_group_completedTrue_setsClosedAtNotNull_userIdStaysOwner() {
        MonthlyClosing result = adapter.upsert(groupId, userId, "2026-08", true);

        assertThat(result.completed()).isTrue();
        assertThat(result.userId()).isEqualTo(userId); // 소유자 축 — 마감 해제해도 null로 되돌지 않는다
        assertThat(result.closedAt()).isNotNull();
        // native upsert도 DB 기본값(v4) 대신 어댑터가 넘긴 v7 PK로 저장된다
        assertThat(result.id().version()).isEqualTo(7);
    }

    @Test
    void upsert_group_completedFalse_setsClosedAtNull_butKeepsUserId() {
        // 먼저 마감했다가 해제하는 시나리오 — completed=false 전환 시 closed_at은 NULL로 되돌아가지만
        // user_id(소유자 축)는 유지된다(V17 이후 closed_by와 달리 절대 null로 되돌지 않음).
        adapter.upsert(groupId, userId, "2026-08", true);
        entityManager.clear();

        MonthlyClosing result = adapter.upsert(groupId, userId, "2026-08", false);

        assertThat(result.completed()).isFalse();
        assertThat(result.userId()).isEqualTo(userId);
        assertThat(result.closedAt()).isNull();
    }

    // groupId=null(개인 마감) 경로 — 어댑터가 upsertPersonal로 분기해야 한다
    @Test
    void upsert_personal_nullGroupId_updatesInPlace_notDuplicateKey() {
        adapter.upsert(null, userId, "2026-08", true);
        adapter.upsert(null, userId, "2026-08", false);

        Integer rowCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM finance_monthly_closings WHERE user_id = ? AND group_id IS NULL AND month = ?",
                Integer.class, userId, "2026-08");
        assertThat(rowCount).isEqualTo(1);
    }

    @Test
    void upsert_personal_returnsGroupIdNullAndOwnerUserId() {
        MonthlyClosing result = adapter.upsert(null, userId, "2026-08", true);

        assertThat(result.groupId()).isNull();
        assertThat(result.userId()).isEqualTo(userId);
        assertThat(result.completed()).isTrue();
    }

    // 타 유저 개인 행 제외 검증용 유저 삽입
    private UUID insertOtherUser() {
        UUID otherId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, kakao_id, status, role, created_at, updated_at) VALUES (?, ?, ?, ?, now(), now())",
                otherId, "kakao_" + otherId, "ACTIVE", "USER");
        return otherId;
    }

    // 목록은 쓰기 가드와 같은 either/or 범위 — 그룹 소속이면 그룹 행만(개인 행·타 유저 개인 행 제외).
    @Test
    void findActiveScope_withGroup_returnsOnlyGroupRow() {
        adapter.upsert(null, userId, "2026-08", true);
        adapter.upsert(groupId, userId, "2026-08", false);
        adapter.upsert(null, insertOtherUser(), "2026-08", true);

        var result = adapter.findActiveScope(userId, groupId);

        assertThat(result).extracting(MonthlyClosing::groupId).containsExactly(groupId);
    }

    @Test
    void findActiveScope_noGroup_returnsOnlyMyPersonal() {
        adapter.upsert(null, userId, "2026-08", true);
        adapter.upsert(groupId, userId, "2026-08", false);
        adapter.upsert(null, insertOtherUser(), "2026-08", true);

        var result = adapter.findActiveScope(userId, null);

        assertThat(result).extracting(MonthlyClosing::groupId).containsExactly((UUID) null);
        assertThat(result).extracting(MonthlyClosing::userId).containsExactly(userId);
    }

    // ----- isMonthClosed: 현재 그룹 있으면 그룹 마감, 없으면 개인 마감 (either/or) -----

    @Test
    void isMonthClosed_groupScope_completedTrue_returnsTrue() {
        adapter.upsert(groupId, userId, "2026-08", true);

        assertThat(adapter.isMonthClosed(groupId, userId, "2026-08")).isTrue();
    }

    @Test
    void isMonthClosed_personalScope_completedTrue_returnsTrue() {
        adapter.upsert(null, userId, "2026-08", true);

        assertThat(adapter.isMonthClosed(null, userId, "2026-08")).isTrue();
    }

    @Test
    void isMonthClosed_noRow_returnsFalse() {
        assertThat(adapter.isMonthClosed(groupId, userId, "2026-08")).isFalse();
        assertThat(adapter.isMonthClosed(null, userId, "2026-08")).isFalse();
    }

    @Test
    void isMonthClosed_completedFalseRow_returnsFalse() {
        adapter.upsert(groupId, userId, "2026-08", false);
        adapter.upsert(null, userId, "2026-08", false);

        assertThat(adapter.isMonthClosed(groupId, userId, "2026-08")).isFalse();
        assertThat(adapter.isMonthClosed(null, userId, "2026-08")).isFalse();
    }

}
