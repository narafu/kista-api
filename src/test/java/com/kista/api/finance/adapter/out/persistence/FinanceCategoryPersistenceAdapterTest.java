package com.kista.api.finance.adapter.out.persistence;

import com.kista.shared.support.DataJpaTestBase;
import com.kista.api.finance.domain.model.FinanceCategory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// 3-state 소유축(system/personal/group) 조회·소프트삭제 dual-read-mode 검증
@Import({FinanceCategoryPersistenceAdapter.class})
@Execution(ExecutionMode.SAME_THREAD)
class FinanceCategoryPersistenceAdapterTest extends DataJpaTestBase {

    // V13 시드값 — 시스템 카테고리 (EXPENSE L1 '주거비')
    private static final UUID SYSTEM_EXPENSE_L1 = UUID.fromString("f1000000-0000-4000-8000-000000000201");
    // V13 시드값 — 시스템 카테고리 (INCOME L1 '근로소득')
    private static final UUID SYSTEM_INCOME_L1 = UUID.fromString("f1000000-0000-4000-8000-000000000101");

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired FinanceCategoryPersistenceAdapter adapter;

    private UUID userId;
    private UUID otherUserId;
    private UUID groupId;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        otherUserId = UUID.randomUUID();
        groupId = UUID.randomUUID();

        jdbcTemplate.update(
                "INSERT INTO users (id, kakao_id, status, role, created_at, updated_at) VALUES (?, ?, ?, ?, now(), now())",
                userId, "kakao_" + userId, "ACTIVE", "USER");
        jdbcTemplate.update(
                "INSERT INTO users (id, kakao_id, status, role, created_at, updated_at) VALUES (?, ?, ?, ?, now(), now())",
                otherUserId, "kakao_" + otherUserId, "ACTIVE", "USER");
        jdbcTemplate.update(
                "INSERT INTO finance_groups (id, created_at, updated_at) VALUES (?, now(), now())",
                groupId);
    }

    private FinanceCategory personalCategory(UUID owner, FinanceCategory.Type type, String name) {
        return new FinanceCategory(null, null, null, owner, type, name, 0, null);
    }

    private FinanceCategory groupCategory(UUID parentId, FinanceCategory.Type type, String name) {
        return new FinanceCategory(null, groupId, parentId, userId, type, name, 0, null);
    }

    @Test
    void findSelectable_returnsSystemUnionMyPersonalUnionMyGroup_excludingSoftDeleted() {
        FinanceCategory personal = adapter.save(personalCategory(userId, FinanceCategory.Type.EXPENSE, "개인카테고리"));
        // PK는 JPA가 시간순 UUID v7로 생성한다
        assertThat(personal.id().version()).isEqualTo(7);
        FinanceCategory group = adapter.save(groupCategory(null, FinanceCategory.Type.EXPENSE, "그룹카테고리"));
        FinanceCategory toDelete = adapter.save(personalCategory(userId, FinanceCategory.Type.EXPENSE, "삭제될카테고리"));
        adapter.softDeleteWithChildren(toDelete.id());

        var result = adapter.findSelectable(userId, groupId, null);

        assertThat(result).extracting(FinanceCategory::id)
                .contains(SYSTEM_EXPENSE_L1, SYSTEM_INCOME_L1, personal.id(), group.id())
                .doesNotContain(toDelete.id());
    }

    // 회귀 방지: 타 사용자의 개인 카테고리(userId=B, groupId=null)가 findSelectable(A, ...)에 유출되면 안 된다.
    // "(group_id IS NULL OR group_id = :groupId)" 형태의 쿼리는 이 유출을 일으키므로 3-way 쿼리를 강제한다.
    @Test
    void findSelectable_doesNotLeakOtherUsersPersonalCategories() {
        FinanceCategory otherPersonal = adapter.save(personalCategory(otherUserId, FinanceCategory.Type.EXPENSE, "타인개인카테고리"));

        var result = adapter.findSelectable(userId, null, null);

        assertThat(result).extracting(FinanceCategory::id).doesNotContain(otherPersonal.id());
    }

    @Test
    void findSelectable_withType_filtersByType() {
        FinanceCategory expenseCategory = adapter.save(groupCategory(null, FinanceCategory.Type.EXPENSE, "소비카테고리"));
        FinanceCategory incomeCategory = adapter.save(groupCategory(null, FinanceCategory.Type.INCOME, "수입카테고리"));

        var result = adapter.findSelectable(userId, groupId, FinanceCategory.Type.EXPENSE);

        assertThat(result).extracting(FinanceCategory::id)
                .contains(SYSTEM_EXPENSE_L1, expenseCategory.id())
                .doesNotContain(SYSTEM_INCOME_L1, incomeCategory.id());
        assertThat(result).allSatisfy(c -> assertThat(c.type()).isEqualTo(FinanceCategory.Type.EXPENSE));
    }

    @Test
    void findSelectable_withNullUserAndGroup_returnsOnlySystemCategories() {
        adapter.save(personalCategory(userId, FinanceCategory.Type.EXPENSE, "개인전용카테고리"));

        var result = adapter.findSelectable(null, null, null);

        assertThat(result).extracting(FinanceCategory::id).contains(SYSTEM_EXPENSE_L1, SYSTEM_INCOME_L1);
        assertThat(result).allSatisfy(c -> assertThat(c.userId()).isNull());
    }

    @Test
    void findById_onSoftDeletedCategory_stillReturnsIt() {
        // §4.2 — 클래스 레벨 @SQLRestriction을 의도적으로 붙이지 않은 설계의 핵심 회귀 테스트.
        // 미래에 누군가 FinanceCategoryEntity에 @SQLRestriction("deleted_at IS NULL")을 추가하면
        // 이 테스트가 즉시 실패해 과거 거래/자산 렌더링이 깨지는 것을 막는다.
        FinanceCategory saved = adapter.save(groupCategory(null, FinanceCategory.Type.EXPENSE, "삭제예정카테고리"));

        adapter.softDeleteWithChildren(saved.id());

        var found = adapter.findById(saved.id());
        assertThat(found).isPresent();
        assertThat(found.get().id()).isEqualTo(saved.id());
        assertThat(found.get().groupId()).isEqualTo(groupId);
        assertThat(found.get().name()).isEqualTo("삭제예정카테고리");

        var deletedAt = jdbcTemplate.queryForObject(
                "SELECT deleted_at FROM finance_categories WHERE id = ?", java.sql.Timestamp.class, saved.id());
        assertThat(deletedAt).isNotNull();
    }

    @Test
    void findActiveById_onSoftDeletedCategory_returnsEmpty() {
        FinanceCategory saved = adapter.save(groupCategory(null, FinanceCategory.Type.EXPENSE, "삭제예정카테고리"));

        adapter.softDeleteWithChildren(saved.id());

        assertThat(adapter.findActiveById(saved.id())).isEmpty();
        assertThat(adapter.findById(saved.id())).isPresent();
    }

    @Test
    void softDeleteWithChildren_cascadesThroughArbitraryDepth() {
        FinanceCategory l1 = adapter.save(groupCategory(null, FinanceCategory.Type.EXPENSE, "L1카테고리"));
        FinanceCategory l2 = adapter.save(groupCategory(l1.id(), FinanceCategory.Type.EXPENSE, "L2카테고리"));
        FinanceCategory l3 = adapter.save(groupCategory(l2.id(), FinanceCategory.Type.EXPENSE, "L3카테고리"));

        adapter.softDeleteWithChildren(l1.id());

        Integer deletedCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM finance_categories WHERE id IN (?, ?, ?) AND deleted_at IS NOT NULL",
                Integer.class, l1.id(), l2.id(), l3.id());
        assertThat(deletedCount).isEqualTo(3);
    }

    @Test
    void shareToGroupWithChildren_cascadesThroughArbitraryDepth() {
        FinanceCategory l1 = adapter.save(personalCategory(userId, FinanceCategory.Type.EXPENSE, "L1카테고리"));
        FinanceCategory l2 = adapter.save(new FinanceCategory(null, null, l1.id(), userId, FinanceCategory.Type.EXPENSE, "L2카테고리", 0, null));
        FinanceCategory l3 = adapter.save(new FinanceCategory(null, null, l2.id(), userId, FinanceCategory.Type.EXPENSE, "L3카테고리", 0, null));

        adapter.shareToGroupWithChildren(l1, groupId);

        Integer sharedCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM finance_categories WHERE id IN (?, ?, ?) AND group_id = ?",
                Integer.class, l1.id(), l2.id(), l3.id(), groupId);
        assertThat(sharedCount).isEqualTo(3);
    }

    @Test
    void unshareWithChildren_cascadesThroughArbitraryDepth() {
        FinanceCategory l1 = adapter.save(groupCategory(null, FinanceCategory.Type.EXPENSE, "L1카테고리"));
        FinanceCategory l2 = adapter.save(groupCategory(l1.id(), FinanceCategory.Type.EXPENSE, "L2카테고리"));
        FinanceCategory l3 = adapter.save(groupCategory(l2.id(), FinanceCategory.Type.EXPENSE, "L3카테고리"));

        adapter.unshareWithChildren(l1);

        Integer nullGroupCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM finance_categories WHERE id IN (?, ?, ?) AND group_id IS NULL",
                Integer.class, l1.id(), l2.id(), l3.id());
        assertThat(nullGroupCount).isEqualTo(3);
    }

    @Test
    void save_systemCategory_userIdNull_persists() {
        FinanceCategory systemCategory = new FinanceCategory(null, null, null, null,
                FinanceCategory.Type.EXPENSE, "새시스템카테고리", 50, null);

        FinanceCategory saved = adapter.save(systemCategory);

        assertThat(saved.groupId()).isNull();
        assertThat(saved.userId()).isNull();
        FinanceCategory found = adapter.findById(saved.id()).orElseThrow();
        assertThat(found.groupId()).isNull();
        assertThat(found.name()).isEqualTo("새시스템카테고리");
    }

    @Test
    void save_personalCategory_groupIdNullUserIdSet_persists() {
        FinanceCategory saved = adapter.save(personalCategory(userId, FinanceCategory.Type.EXPENSE, "개인카테고리"));

        assertThat(saved.groupId()).isNull();
        assertThat(saved.userId()).isEqualTo(userId);
    }

    @Test
    void softDeleteByUserId_softDeletesOnlyThatUsersOwnedCategories() {
        FinanceCategory mine = adapter.save(personalCategory(userId, FinanceCategory.Type.EXPENSE, "내카테고리"));
        FinanceCategory others = adapter.save(personalCategory(otherUserId, FinanceCategory.Type.EXPENSE, "타인카테고리"));

        adapter.softDeleteByUserId(userId);

        assertThat(adapter.findActiveById(mine.id())).isEmpty();
        assertThat(adapter.findActiveById(others.id())).isPresent();
    }

    private boolean isDeleted(UUID id) {
        return jdbcTemplate.queryForObject("SELECT deleted_at IS NOT NULL FROM finance_categories WHERE id = ?", Boolean.class, id);
    }

    @Test
    void restoreWithChildren_revivesParentAndChildrenDeletedTogether() {
        FinanceCategory l1 = adapter.save(groupCategory(null, FinanceCategory.Type.EXPENSE, "L1"));
        FinanceCategory l2 = adapter.save(groupCategory(l1.id(), FinanceCategory.Type.EXPENSE, "L2"));
        adapter.softDeleteWithChildren(l1.id());
        assertThat(isDeleted(l1.id())).isTrue();
        assertThat(isDeleted(l2.id())).isTrue();

        adapter.restoreWithChildren(l1);

        assertThat(isDeleted(l1.id())).isFalse();
        assertThat(isDeleted(l2.id())).isFalse();
    }

    // 고정 Clock이라 연속 삭제의 deleted_at이 같아져 "먼저 따로 삭제" 상황을 SQL로 하루 앞당겨 재현한다
    @Test
    void restoreWithChildren_keepsChildDeletedSeparatelyBeforeParentDeletion() {
        FinanceCategory l1 = adapter.save(groupCategory(null, FinanceCategory.Type.EXPENSE, "L1"));
        FinanceCategory early = adapter.save(groupCategory(l1.id(), FinanceCategory.Type.EXPENSE, "먼저삭제"));
        FinanceCategory late = adapter.save(groupCategory(l1.id(), FinanceCategory.Type.EXPENSE, "함께삭제"));
        adapter.softDeleteWithChildren(early.id());
        jdbcTemplate.update("UPDATE finance_categories SET deleted_at = deleted_at - interval '1 day' WHERE id = ?", early.id());

        adapter.softDeleteWithChildren(l1.id());
        // 이미 삭제된 하위의 시각은 덮어쓰지 않는다
        Boolean earlyKeptOlder = jdbcTemplate.queryForObject(
                "SELECT e.deleted_at < p.deleted_at FROM finance_categories e, finance_categories p WHERE e.id = ? AND p.id = ?",
                Boolean.class, early.id(), l1.id());
        assertThat(earlyKeptOlder).isTrue();

        adapter.restoreWithChildren(l1);

        assertThat(isDeleted(l1.id())).isFalse();
        assertThat(isDeleted(late.id())).isFalse();
        assertThat(isDeleted(early.id())).isTrue();
    }

    @Test
    void restoreWithChildren_activeTarget_isNoOp() {
        FinanceCategory l1 = adapter.save(groupCategory(null, FinanceCategory.Type.EXPENSE, "L1"));
        FinanceCategory l2 = adapter.save(groupCategory(l1.id(), FinanceCategory.Type.EXPENSE, "L2"));
        adapter.softDeleteWithChildren(l2.id());

        adapter.restoreWithChildren(l1);

        assertThat(isDeleted(l1.id())).isFalse();
        assertThat(isDeleted(l2.id())).isTrue();
    }

    @Test
    void restoreWithChildren_sameParentSameNameActive_throwsDuplicateName() {
        FinanceCategory old = adapter.save(personalCategory(userId, FinanceCategory.Type.EXPENSE, "중복이름"));
        adapter.softDeleteWithChildren(old.id());
        adapter.save(personalCategory(userId, FinanceCategory.Type.EXPENSE, "중복이름"));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> adapter.restoreWithChildren(old))
                .isInstanceOf(FinanceCategory.DuplicateNameException.class);
    }

    // ----- L6·L7: 연쇄 변경은 같은 장부의 활성 하위만, 이름 충돌은 미리 찾고 경쟁은 409로 -----

    @Test
    void cascades_followOnlySameLedgerActiveChildren() {
        FinanceCategory root = adapter.save(groupCategory(null, FinanceCategory.Type.EXPENSE, "공동"));
        FinanceCategory groupChild = adapter.save(new FinanceCategory(null, groupId, root.id(), otherUserId, FinanceCategory.Type.EXPENSE, "그룹하위", 0, null));
        // 하위 소유 강제 이전 데이터 — 그룹 부모 아래 다른 사람의 개인 하위와 그 아래 손자
        FinanceCategory foreign = adapter.save(new FinanceCategory(null, null, root.id(), otherUserId, FinanceCategory.Type.EXPENSE, "남의하위", 0, null));
        FinanceCategory foreignGrandchild = adapter.save(new FinanceCategory(null, null, foreign.id(), otherUserId, FinanceCategory.Type.EXPENSE, "남의손자", 0, null));

        assertThat(adapter.findActiveDescendants(root.id())).extracting(FinanceCategory::id)
                .containsExactlyInAnyOrder(groupChild.id(), foreign.id(), foreignGrandchild.id());

        adapter.softDeleteWithChildren(root.id());

        assertThat(isDeleted(root.id())).isTrue();
        assertThat(isDeleted(groupChild.id())).isTrue();
        assertThat(isDeleted(foreign.id())).isFalse();
        assertThat(isDeleted(foreignGrandchild.id())).isFalse();
        assertThat(adapter.findActiveDescendants(root.id())).extracting(FinanceCategory::id)
                .containsExactlyInAnyOrder(foreign.id(), foreignGrandchild.id()); // 삭제된 행 아래로 내려가지 않음
    }

    @Test
    void share_skipsDeletedAndOtherOwnersChildren_unshare_skipsOtherMembersChildren() {
        FinanceCategory root = adapter.save(personalCategory(userId, FinanceCategory.Type.EXPENSE, "내루트"));
        FinanceCategory mine = adapter.save(new FinanceCategory(null, null, root.id(), userId, FinanceCategory.Type.EXPENSE, "내하위", 0, null));
        FinanceCategory deleted = adapter.save(new FinanceCategory(null, null, root.id(), userId, FinanceCategory.Type.EXPENSE, "지운하위", 0, null));
        adapter.softDeleteWithChildren(deleted.id());
        FinanceCategory foreign = adapter.save(new FinanceCategory(null, null, root.id(), otherUserId, FinanceCategory.Type.EXPENSE, "남의하위", 0, null));

        adapter.shareToGroupWithChildren(root, groupId);

        assertThat(groupOf(root.id())).isEqualTo(groupId);
        assertThat(groupOf(mine.id())).isEqualTo(groupId);
        assertThat(groupOf(deleted.id())).isNull();
        assertThat(groupOf(foreign.id())).isNull();

        FinanceCategory otherMembers = adapter.save(new FinanceCategory(null, groupId, root.id(), otherUserId, FinanceCategory.Type.EXPENSE, "그룹원하위", 0, null));
        adapter.unshareWithChildren(root);

        assertThat(groupOf(root.id())).isNull();
        assertThat(groupOf(mine.id())).isNull();
        assertThat(groupOf(otherMembers.id())).isEqualTo(groupId);
    }

    @Test
    void findNameConflicts_matchesTargetLedgerSameParentSameName() {
        adapter.save(groupCategory(null, FinanceCategory.Type.EXPENSE, "식비X"));
        FinanceCategory mine = adapter.save(personalCategory(userId, FinanceCategory.Type.EXPENSE, "식비X"));
        FinanceCategory unique = adapter.save(personalCategory(userId, FinanceCategory.Type.EXPENSE, "나만"));
        FinanceCategory sharedChild = adapter.save(groupCategory(mine.id(), FinanceCategory.Type.EXPENSE, "하위"));
        adapter.save(new FinanceCategory(null, null, mine.id(), userId, FinanceCategory.Type.EXPENSE, "하위", 0, null));

        assertThat(adapter.findNameConflicts(java.util.List.of(mine.id(), unique.id()), groupId)).containsExactly("식비X");
        // 공유 해제: 입력자 개인 장부의 같은 부모·같은 이름
        assertThat(adapter.findNameConflicts(java.util.List.of(sharedChild.id()), null)).containsExactly("하위");
        assertThat(adapter.findNameConflicts(java.util.List.of(), groupId)).isEmpty();
    }

    @Test
    void shareToGroupWithChildren_uniqueViolation_throwsDuplicateName() {
        adapter.save(groupCategory(null, FinanceCategory.Type.EXPENSE, "식비X"));
        FinanceCategory mine = adapter.save(personalCategory(userId, FinanceCategory.Type.EXPENSE, "식비X"));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> adapter.shareToGroupWithChildren(mine, groupId))
                .isInstanceOf(FinanceCategory.DuplicateNameException.class)
                .hasMessageContaining("식비X");
    }

    private UUID groupOf(UUID id) {
        return jdbcTemplate.queryForObject("SELECT group_id FROM finance_categories WHERE id = ?", UUID.class, id);
    }
}
