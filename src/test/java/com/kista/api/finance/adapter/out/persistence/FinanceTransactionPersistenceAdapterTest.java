package com.kista.api.finance.adapter.out.persistence;

import com.kista.shared.support.DataJpaTestBase;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.FinanceTransaction;
import com.kista.api.finance.domain.model.FinanceTransactionCursor;
import com.kista.api.finance.domain.model.FinanceTransactionPageQuery;
import com.kista.api.finance.domain.model.FinanceTransactionPageRow;
import com.kista.api.finance.domain.model.FinanceTransactionSort;
import com.kista.api.finance.domain.model.LedgerActivity;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Import({FinanceTransactionPersistenceAdapter.class})
@Execution(ExecutionMode.SAME_THREAD)
class FinanceTransactionPersistenceAdapterTest extends DataJpaTestBase {

    // V13 시드값 — 시스템 카테고리 (EXPENSE L1) 두 개
    private static final UUID CATEGORY_A = UUID.fromString("f1000000-0000-4000-8000-000000000201"); // 주거비
    private static final UUID CATEGORY_B = UUID.fromString("f1000000-0000-4000-8000-000000000202"); // 생활비

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired EntityManager entityManager;
    @Autowired FinanceTransactionPersistenceAdapter adapter;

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

    private FinanceTransaction groupTransaction(UUID categoryId, UUID owner, LocalDate date, long amount) {
        return new FinanceTransaction(null, groupId, categoryId, owner, date, amount, "메모", null);
    }

    private FinanceTransaction personalTransaction(UUID categoryId, UUID owner, LocalDate date, long amount) {
        return new FinanceTransaction(null, null, categoryId, owner, date, amount, "메모", null);
    }

    @Test
    void amountMaxCheck_rejectsOverLimit_andIsValidatedOnAllThreeTables() {
        // 요청 @Max와 같은 상한의 DB CHECK — 기존 행까지 검사된 상태다
        assertThat(jdbcTemplate.queryForList("SELECT conname FROM pg_constraint WHERE convalidated AND conname IN "
                        + "('finance_transactions_amount_max_check', 'finance_asset_snapshots_amount_max_check', 'finance_budgets_amount_max_check')",
                String.class)).hasSize(3);
        jdbcTemplate.update("INSERT INTO finance_transactions (id, category_id, user_id, transaction_date, amount) VALUES (?, ?, ?, ?, ?)",
                UUID.randomUUID(), CATEGORY_A, userId, LocalDate.of(2026, 8, 1), 999_999_999_999L);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> jdbcTemplate.update(
                        "INSERT INTO finance_transactions (id, category_id, user_id, transaction_date, amount) VALUES (?, ?, ?, ?, ?)",
                        UUID.randomUUID(), CATEGORY_A, userId, LocalDate.of(2026, 8, 1), 1_000_000_000_000L))
                .isInstanceOf(org.springframework.dao.DataIntegrityViolationException.class)
                .hasMessageContaining("finance_transactions_amount_max_check"); // 위반 뒤 트랜잭션은 중단 — 마지막에 둔다
    }

    @Test
    void ledgerActivity_scopeIsPersonalAndCurrentGroupAndGroupMembersPersonal() {
        // 가계부 사용자 판정은 내 개인 ∪ 현재 그룹, 이번 달 등록 판정은 현재 그룹원 개인 기록까지(거래·자산 합산). 남의 개인·삭제 기록은 세지 않는다
        LocalDate from = LocalDate.of(2026, 8, 1);
        LocalDate to = LocalDate.of(2026, 8, 31);
        UUID stranger = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO users (id, kakao_id, status, role, created_at, updated_at) VALUES (?, ?, 'ACTIVE', 'USER', now(), now())",
                stranger, "kakao_" + stranger);
        assertThat(adapter.ledgerActivity(new FinanceScope(userId, null), from, to)).isEqualTo(new LedgerActivity(false, false));

        // 남의 개인 기록과 삭제된 내 기록은 세지 않는다
        adapter.save(personalTransaction(CATEGORY_A, stranger, LocalDate.of(2026, 8, 3), 1_000L));
        adapter.softDelete(adapter.save(personalTransaction(CATEGORY_A, userId, LocalDate.of(2026, 8, 3), 1_000L)).id());
        assertThat(adapter.ledgerActivity(new FinanceScope(userId, null), from, to)).isEqualTo(new LedgerActivity(false, false));

        // 지난달 내 개인 자산 기록 — 가계부는 쓰지만 이번 달 기록은 없다
        jdbcTemplate.update("INSERT INTO finance_asset_snapshots (id, category_id, user_id, entry_date, asset_class, market, amount) "
                + "VALUES (?, 'f1000000-0000-4000-8000-000000000401', ?, ?, 'CASH', 'DOMESTIC', 1)", UUID.randomUUID(), userId, LocalDate.of(2026, 7, 31));
        assertThat(adapter.ledgerActivity(new FinanceScope(userId, null), from, to)).isEqualTo(new LedgerActivity(true, false));

        // 같은 그룹원(otherUserId)의 이번 달 개인 거래 — "그룹 내 누구든 등록했으면 스킵"
        jdbcTemplate.update("INSERT INTO finance_group_members (id, group_id, user_id, role) VALUES (?, ?, ?, 'OWNER'), (?, ?, ?, 'MEMBER')",
                UUID.randomUUID(), groupId, userId, UUID.randomUUID(), groupId, otherUserId);
        adapter.save(personalTransaction(CATEGORY_A, otherUserId, LocalDate.of(2026, 8, 20), 1_000L));
        assertThat(adapter.ledgerActivity(new FinanceScope(userId, groupId), from, to)).isEqualTo(new LedgerActivity(true, true));
        assertThat(adapter.ledgerActivity(new FinanceScope(userId, null), from, to)).isEqualTo(new LedgerActivity(true, false)); // 무그룹이면 개인만
    }

    @Test
    void ledgerActivity_membersPersonalRecordAlone_doesNotMakeMeALedgerUser() {
        jdbcTemplate.update("INSERT INTO finance_group_members (id, group_id, user_id, role) VALUES (?, ?, ?, 'OWNER'), (?, ?, ?, 'MEMBER')",
                UUID.randomUUID(), groupId, userId, UUID.randomUUID(), groupId, otherUserId);
        adapter.save(personalTransaction(CATEGORY_A, otherUserId, LocalDate.of(2026, 7, 20), 1_000L));
        LocalDate from = LocalDate.of(2026, 8, 1);
        LocalDate to = LocalDate.of(2026, 8, 31);

        assertThat(adapter.ledgerActivity(new FinanceScope(userId, groupId), from, to).needsReminder()).isFalse(); // 나는 가계부를 쓴 적이 없다
        assertThat(adapter.ledgerActivity(new FinanceScope(otherUserId, groupId), from, to).needsReminder()).isTrue();
    }

    @Test
    void ledgerActivity_groupRecordCountsForEveryMember() {
        adapter.save(groupTransaction(CATEGORY_A, otherUserId, LocalDate.of(2026, 8, 31), 1_000L));

        assertThat(adapter.ledgerActivity(new FinanceScope(userId, groupId), LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31)))
                .isEqualTo(new LedgerActivity(true, true));
    }

    @Test
    void save_andFindById_roundTrips() {
        FinanceTransaction saved = adapter.save(groupTransaction(CATEGORY_A, userId, LocalDate.of(2026, 8, 1), 15_000L));

        FinanceTransaction found = adapter.findById(saved.id()).orElseThrow();

        assertThat(found.groupId()).isEqualTo(groupId);
        assertThat(found.categoryId()).isEqualTo(CATEGORY_A);
        assertThat(found.userId()).isEqualTo(userId);
        assertThat(found.transactionDate()).isEqualTo(LocalDate.of(2026, 8, 1));
        assertThat(found.amount()).isEqualTo(15_000L);
        assertThat(found.memo()).isEqualTo("메모");
    }

    @Test
    void softDelete_setsDeletedAt_andExcludesFromFindById() {
        FinanceTransaction saved = adapter.save(groupTransaction(CATEGORY_A, userId, LocalDate.now(), 1_000L));

        adapter.softDelete(saved.id());
        entityManager.clear();

        assertThat(adapter.findById(saved.id())).isEmpty();
        var deletedAt = jdbcTemplate.queryForObject(
                "SELECT deleted_at FROM finance_transactions WHERE id = ?", java.sql.Timestamp.class, saved.id());
        assertThat(deletedAt).isNotNull();
    }

    @Test
    void findMyScope_dateRange_includesBothEndsOnly() {
        FinanceTransaction first = adapter.save(groupTransaction(CATEGORY_A, userId, LocalDate.of(2026, 6, 1), 10_000L));
        FinanceTransaction last = adapter.save(groupTransaction(CATEGORY_B, otherUserId, LocalDate.of(2026, 6, 30), 20_000L));
        adapter.save(groupTransaction(CATEGORY_A, userId, LocalDate.of(2026, 5, 31), 30_000L)); // 하한 밖
        adapter.save(groupTransaction(CATEGORY_A, userId, LocalDate.of(2026, 7, 1), 40_000L));  // 상한 밖

        var result = adapter.findMyScope(new FinanceScope(userId, groupId), LocalDate.of(2026, 6, 1), LocalDate.of(2026, 6, 30));

        assertThat(result).extracting(FinanceTransaction::id).containsExactlyInAnyOrder(first.id(), last.id());
    }

    @Test
    void findMyScope_nullFilters_returnAllActiveInGroup() {
        adapter.save(groupTransaction(CATEGORY_A, userId, LocalDate.of(2026, 1, 1), 1_000L));
        adapter.save(groupTransaction(CATEGORY_B, otherUserId, LocalDate.of(2026, 2, 1), 2_000L));

        var result = adapter.findMyScope(new FinanceScope(userId, groupId), null, null);

        assertThat(result).hasSize(2);
    }

    // 회귀(플랜 항목 4): findMyScope는 (내 개인 데이터) ∪ (내 그룹 데이터)만 반환해야 하고, 무그룹 유저는
    // currentGroupId=null이라 개인 데이터만 조회돼야 한다 — 다른 사용자의 개인 데이터는 절대 섞이면 안 된다.
    @Test
    void findMyScope_returnsPersonalUnionGroup_excludingOthersPersonalData() {
        FinanceTransaction myPersonal = adapter.save(personalTransaction(CATEGORY_A, userId, LocalDate.of(2026, 5, 1), 1_000L));
        FinanceTransaction myGroup = adapter.save(groupTransaction(CATEGORY_A, userId, LocalDate.of(2026, 5, 2), 2_000L));
        FinanceTransaction othersPersonal = adapter.save(personalTransaction(CATEGORY_A, otherUserId, LocalDate.of(2026, 5, 3), 3_000L));

        var result = adapter.findMyScope(new FinanceScope(userId, groupId), null, null);

        assertThat(result).extracting(FinanceTransaction::id)
                .contains(myPersonal.id(), myGroup.id())
                .doesNotContain(othersPersonal.id());
    }

    @Test
    void findMyScope_noGroup_returnsOnlyPersonalData() {
        FinanceTransaction myPersonal = adapter.save(personalTransaction(CATEGORY_A, userId, LocalDate.of(2026, 5, 1), 1_000L));
        FinanceTransaction myGroup = adapter.save(groupTransaction(CATEGORY_A, userId, LocalDate.of(2026, 5, 2), 2_000L));

        var result = adapter.findMyScope(new FinanceScope(userId, null), null, null);

        assertThat(result).extracting(FinanceTransaction::id)
                .contains(myPersonal.id())
                .doesNotContain(myGroup.id());
    }

    // ===== findPage =====

    // 같은 이름("교통") 카테고리 둘 — 소유자만 다르다
    private UUID insertCategory(UUID owner, String name) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO finance_categories (id, user_id, type, name, sort_order, created_at, updated_at) "
                + "VALUES (?, ?, 'EXPENSE', ?, 0, now(), now())", id, owner, name);
        return id;
    }

    private FinanceTransaction tx(UUID categoryId, UUID owner, String date, long amount, String memo) {
        return adapter.save(new FinanceTransaction(null, null, categoryId, owner, LocalDate.parse(date), amount, memo, null));
    }

    private FinanceTransactionPageQuery pageQuery(FinanceTransactionSort sort, FinanceTransactionCursor cursor, int limit) {
        return new FinanceTransactionPageQuery(userId, null, null, null, null, null, null, null, sort, cursor, limit);
    }

    private static String sortValue(FinanceTransactionSort.Key key, FinanceTransactionPageRow r) {
        FinanceTransaction t = r.transaction();
        return switch (key) {
            case TRANSACTION_DATE -> t.transactionDate().toString();
            case AMOUNT -> String.valueOf(t.amount());
            case MEMO -> t.memo() == null || t.memo().isEmpty() ? null : t.memo();
            case CATEGORY -> r.categoryName();
        };
    }

    @Test
    void findPage_keysetBoundaries_everySortKeyAndDirection() {
        UUID traffic1 = insertCategory(userId, "교통");
        UUID traffic2 = insertCategory(otherUserId, "교통");
        // 같은 날짜·같은 금액·같은 카테고리 이름·null/빈 메모가 섞인 데이터
        tx(CATEGORY_A, userId, "2026-08-01", 1000, "a");
        tx(CATEGORY_A, userId, "2026-08-01", 1000, null);
        tx(CATEGORY_B, userId, "2026-08-01", 2000, "");
        tx(traffic1, userId, "2026-08-02", 2000, "b");
        tx(traffic2, userId, "2026-08-02", 3000, "a");
        tx(traffic1, userId, "2026-08-03", 3000, null);
        tx(CATEGORY_B, userId, "2026-08-03", 500, "c");
        tx(CATEGORY_A, userId, "2026-08-04", 500, "");
        tx(traffic2, userId, "2026-08-04", 500, "b");
        tx(CATEGORY_B, userId, "2026-08-05", 1000, null);
        entityManager.flush();
        entityManager.clear();

        for (FinanceTransactionSort.Key key : FinanceTransactionSort.Key.values()) {
            for (boolean asc : new boolean[]{true, false}) {
                FinanceTransactionSort sort = new FinanceTransactionSort(key, asc);
                // 전체 기대 순서 — 값 없음 맨 뒤, 동순위는 id를 같은 방향
                List<FinanceTransactionPageRow> all = adapter.findPage(pageQuery(sort, null, 100));
                Comparator<FinanceTransactionPageRow> byValue = Comparator.comparing(r -> sortValue(key, r),
                        Comparator.nullsLast(key == FinanceTransactionSort.Key.AMOUNT
                                ? Comparator.comparing(Long::parseLong) : Comparator.<String>naturalOrder()));
                Comparator<FinanceTransactionPageRow> byId = Comparator.comparing(r -> r.transaction().id().toString());
                Comparator<FinanceTransactionPageRow> expected = (a, b) -> {
                    boolean aNull = sortValue(key, a) == null;
                    boolean bNull = sortValue(key, b) == null;
                    if (aNull != bNull) return aNull ? 1 : -1;
                    int c = aNull ? 0 : byValue.compare(a, b) * (asc ? 1 : -1);
                    return c != 0 ? c : byId.compare(a, b) * (asc ? 1 : -1);
                };
                assertThat(all).hasSize(10).isSortedAccordingTo(expected);

                // size 2로 끝까지 — 중복·누락 없이 같은 순서여야 한다
                List<UUID> paged = new ArrayList<>();
                FinanceTransactionCursor cursor = null;
                while (true) {
                    List<FinanceTransactionPageRow> fetched = adapter.findPage(pageQuery(sort, cursor, 3));
                    List<FinanceTransactionPageRow> page = fetched.subList(0, Math.min(2, fetched.size()));
                    page.forEach(r -> paged.add(r.transaction().id()));
                    if (fetched.size() <= 2) break;
                    FinanceTransactionPageRow last = page.getLast();
                    cursor = new FinanceTransactionCursor(sort, sortValue(key, last), last.transaction().id());
                }
                assertThat(paged).as(sort.wire()).hasSize(10).doesNotHaveDuplicates()
                        .containsExactlyElementsOf(all.stream().map(r -> r.transaction().id()).toList());
            }
        }
    }

    @Test
    void findPage_filters() {
        FinanceTransaction personal = tx(CATEGORY_A, userId, "2026-08-10", 100, "Lunch Box");
        FinanceTransaction other = tx(CATEGORY_B, otherUserId, "2026-08-20", 200, "dinner");
        FinanceTransaction grouped = adapter.save(new FinanceTransaction(null, groupId, CATEGORY_B, otherUserId,
                LocalDate.of(2026, 9, 1), 300, "group", null));
        tx(CATEGORY_A, otherUserId, "2026-08-11", 400, "invisible"); // 남의 개인 거래
        entityManager.flush();
        entityManager.clear();
        FinanceTransactionSort sort = FinanceTransactionSort.DEFAULT;

        // 스코프: 개인 ∪ 그룹(그룹 없으면 개인만)
        assertThat(adapter.findPage(new FinanceTransactionPageQuery(userId, groupId, null, null, null, null, null, null, sort, null, 10)))
                .extracting(r -> r.transaction().id()).containsExactlyInAnyOrder(personal.id(), grouped.id());
        assertThat(adapter.findPage(pageQuery(sort, null, 10))).extracting(r -> r.transaction().id()).containsExactly(personal.id());

        // 그룹 스코프에서 from/to
        FinanceTransactionPageQuery scoped = new FinanceTransactionPageQuery(userId, groupId, LocalDate.of(2026, 8, 1),
                LocalDate.of(2026, 8, 31), null, null, null, null, sort, null, 10);
        assertThat(adapter.findPage(scoped)).extracting(r -> r.transaction().id()).containsExactly(personal.id());

        // categoryIds / filterUserId / memo(대소문자 무시)
        assertThat(adapter.findPage(new FinanceTransactionPageQuery(userId, groupId, null, null, Set.of(CATEGORY_B), null, null, null, sort, null, 10)))
                .extracting(r -> r.transaction().id()).containsExactly(grouped.id());
        assertThat(adapter.findPage(new FinanceTransactionPageQuery(userId, groupId, null, null, null, null, otherUserId, null, sort, null, 10)))
                .extracting(r -> r.transaction().id()).containsExactly(grouped.id());
        assertThat(adapter.findPage(new FinanceTransactionPageQuery(userId, groupId, null, null, null, null, null, "LUNCH b", sort, null, 10)))
                .extracting(r -> r.transaction().id()).containsExactly(personal.id());
        // categoryType — 거래 카테고리(삭제 여부 무관)의 유형
        assertThat(adapter.findPage(new FinanceTransactionPageQuery(userId, groupId, null, null, null, FinanceCategory.Type.EXPENSE, null, null, sort, null, 10)))
                .extracting(r -> r.transaction().id()).containsExactlyInAnyOrder(personal.id(), grouped.id());
        assertThat(adapter.findPage(new FinanceTransactionPageQuery(userId, groupId, null, null, null, FinanceCategory.Type.INCOME, null, null, sort, null, 10)))
                .isEmpty();
        assertThat(other.id()).isNotNull();
    }

    @Test
    void softDelete_excludedFromScope_restoreBringsBack_findIncludingDeletedSeesDeleted() {
        FinanceTransaction saved = adapter.save(personalTransaction(CATEGORY_A, userId, LocalDate.of(2026, 5, 1), 1_000L));
        entityManager.flush();

        adapter.softDelete(saved.id());
        entityManager.clear();

        // 집계가 쓰는 findMyScope에서 빠지고, 삭제 행 조회는 가능
        assertThat(adapter.findMyScope(new FinanceScope(userId, null), null, null)).extracting(FinanceTransaction::id).doesNotContain(saved.id());
        assertThat(adapter.findIncludingDeleted(saved.id())).isPresent();

        adapter.restore(saved.id());
        entityManager.clear();

        assertThat(adapter.findMyScope(new FinanceScope(userId, null), null, null)).extracting(FinanceTransaction::id).contains(saved.id());
        assertThat(adapter.findById(saved.id())).isPresent();
    }

    @Test
    void findIncludingDeleted_unknownId_returnsEmpty() {
        assertThat(adapter.findIncludingDeleted(UUID.randomUUID())).isEmpty();
    }

    @Test
    void findPage_fillsCategoryNameAndType() {
        tx(CATEGORY_A, userId, "2026-08-10", 100, "m");
        entityManager.flush();
        entityManager.clear();

        var rows = adapter.findPage(pageQuery(FinanceTransactionSort.DEFAULT, null, 10));

        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).categoryName()).isEqualTo("주거비");
        assertThat(rows.get(0).categoryType()).isEqualTo(com.kista.api.finance.domain.model.FinanceCategory.Type.EXPENSE);
    }
}
