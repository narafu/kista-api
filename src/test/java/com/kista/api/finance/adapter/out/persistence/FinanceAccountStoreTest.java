package com.kista.api.finance.adapter.out.persistence;

import com.kista.api.finance.domain.model.FinanceAccount;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.shared.platform.crypto.AccountNoHasher;
import com.kista.shared.support.DataJpaTestBase;
import com.kista.api.finance.domain.model.GroupHandover;
import org.junit.jupiter.api.BeforeEach;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// accountNo AES-256 암/복호화 round-trip 검증이 핵심 — 평문이 컬럼에 그대로 저장되면 안 된다
@Import({FinanceAccountStore.class, AccountNoHasher.class})
@Execution(ExecutionMode.SAME_THREAD)
class FinanceAccountStoreTest extends DataJpaTestBase {

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired EntityManager entityManager;
    @Autowired FinanceAccountStore adapter;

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

    private FinanceAccount groupAccount(String name, String accountNo) {
        return new FinanceAccount(null, groupId, userId, FinanceAccount.Type.SECURITIES, name, accountNo, null, null, null, null);
    }

    private FinanceAccount personalAccount(UUID owner, String name, String accountNo) {
        return new FinanceAccount(null, null, owner, FinanceAccount.Type.SECURITIES, name, accountNo, null, null, null, null);
    }

    @Test
    void save_encryptsAccountNoAtRest_andDecryptsOnRead() {
        String plainAccountNo = "110-123-456789";
        FinanceAccount saved = adapter.save(groupAccount("토스증권 일반계좌", plainAccountNo));

        String rawColumnValue = jdbcTemplate.queryForObject(
                "SELECT account_no FROM finance_accounts WHERE id = ?", String.class, saved.id());
        assertThat(rawColumnValue).isNotEqualTo(plainAccountNo);

        FinanceAccount found = adapter.findById(saved.id()).orElseThrow();
        assertThat(found.accountNo()).isEqualTo(plainAccountNo);
    }

    // V16에서 uq_finance_accounts_group_name을 DROP — 같은 그룹 안에서도 계좌명 중복이 허용된다.
    @Test
    void save_duplicateNameSameGroup_allowsBothAccounts() {
        FinanceAccount first = adapter.save(groupAccount("중복계좌명", "111"));
        FinanceAccount second = adapter.save(groupAccount("중복계좌명", "222"));

        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(adapter.findMyScope(new FinanceScope(userId, groupId)))
                .extracting(FinanceAccount::name)
                .containsExactlyInAnyOrder("중복계좌명", "중복계좌명");
    }

    @Test
    void save_nullAccountNo_savesAndLoadsWithoutCrashing() {
        FinanceAccount saved = adapter.save(groupAccount("계좌번호없는계좌", null));

        FinanceAccount found = adapter.findById(saved.id()).orElseThrow();
        assertThat(found.accountNo()).isNull();
    }

    // 운영 장애 재현(2026-08-19): 삭제된 계좌를 여전히 참조하는 자산 스냅샷이 있으면 enrich()가
    // findByIdOrThrow로 계좌명을 조회하는데, 클래스 레벨 @SQLRestriction이 있으면 여기서 404가 나
    // 목록 조회 전체가 깨진다. findById는 삭제된 계좌도 찾아야 하고, findMyScope는 계속 제외해야 한다.
    @Test
    void softDeletedAccount_stillFindableById_butExcludedFromMyScope() {
        FinanceAccount saved = adapter.save(groupAccount("삭제예정계좌", null));

        adapter.softDelete(saved.id());
        entityManager.clear(); // 1차 캐시가 아니라 DB에서 다시 읽어야 삭제 행 조회를 검증한다

        assertThat(adapter.findById(saved.id())).isPresent();
        assertThat(adapter.findActiveById(saved.id())).isEmpty();
        assertThat(adapter.findMyScope(new FinanceScope(userId, groupId))).isEmpty();
    }

    // 회귀(플랜 항목 4): findMyScope는 (내 개인) ∪ (내 그룹)만 반환 — 타인의 개인 계좌는 유출되면 안 된다.
    @Test
    void findMyScope_returnsPersonalUnionGroup_excludingOthersPersonalData() {
        FinanceAccount myPersonal = adapter.save(personalAccount(userId, "내개인계좌", null));
        FinanceAccount myGroup = adapter.save(groupAccount("내그룹계좌", null));
        FinanceAccount othersPersonal = adapter.save(personalAccount(otherUserId, "타인개인계좌", null));

        var result = adapter.findMyScope(new FinanceScope(userId, groupId));

        assertThat(result).extracting(FinanceAccount::id)
                .contains(myPersonal.id(), myGroup.id())
                .doesNotContain(othersPersonal.id());
    }

    @Test
    void findMyScope_noGroup_returnsOnlyPersonalAccounts() {
        FinanceAccount myPersonal = adapter.save(personalAccount(userId, "내개인계좌", null));
        FinanceAccount myGroup = adapter.save(groupAccount("내그룹계좌", null));

        var result = adapter.findMyScope(new FinanceScope(userId, null));

        assertThat(result).extracting(FinanceAccount::id)
                .contains(myPersonal.id())
                .doesNotContain(myGroup.id());
    }

    @Test
    void existsByAccountNo_activeDuplicate_inSameGroupLedgerOnly() {
        adapter.save(groupAccount("토스증권 일반계좌", "999888777"));

        assertThat(adapter.existsByAccountNo("999888777", otherUserId, groupId, null)).isTrue(); // 같은 그룹 장부 — 누가 넣든
        assertThat(adapter.existsByAccountNo("000000000", userId, groupId, null)).isFalse();
        assertThat(adapter.existsByAccountNo("999888777", userId, null, null)).isFalse();       // 내 개인 장부는 다른 장부
    }

    @Test
    void existsByAccountNo_personalLedger_isPerUser() {
        adapter.save(personalAccount(userId, "내 통장", "123456"));

        assertThat(adapter.existsByAccountNo("123456", userId, null, null)).isTrue();
        assertThat(adapter.existsByAccountNo("123456", otherUserId, null, null)).isFalse(); // 다른 사용자는 모른다
        assertThat(adapter.existsByAccountNo("123456", userId, groupId, null)).isFalse();
    }

    @Test
    void existsByAccountNo_excludesGivenId_forSelfUpdate() {
        FinanceAccount saved = adapter.save(groupAccount("토스증권 일반계좌", "999888777"));

        assertThat(adapter.existsByAccountNo("999888777", userId, groupId, saved.id())).isFalse();
        assertThat(adapter.existsByAccountNo("999888777", userId, groupId, UUID.randomUUID())).isTrue();
    }

    @Test
    void existsByAccountNo_softDeletedAccount_isExcluded() {
        FinanceAccount saved = adapter.save(groupAccount("토스증권 일반계좌", "999888777"));
        adapter.softDelete(saved.id());

        assertThat(adapter.existsByAccountNo("999888777", userId, groupId, null)).isFalse();
    }

    @Test
    void save_sameAccountNoInOtherLedger_allowed_sameLedger_conflict409() {
        // 유니크는 장부 범위 — 다른 사용자 개인 장부·그룹 장부의 같은 번호는 저장되고, 같은 장부 중복은 409 도메인 예외(500 아님)
        adapter.save(personalAccount(userId, "내 통장", "123456"));
        adapter.save(personalAccount(otherUserId, "배우자 통장", "123456"));
        adapter.save(groupAccount("가족 통장", "123456"));

        assertThatThrownBy(() -> adapter.save(personalAccount(userId, "같은 통장", "123456")))
                .isInstanceOf(FinanceAccount.DuplicateAccountNoException.class);
    }

    @Test
    void save_sameAccountNoInSameGroupLedger_conflict409() {
        adapter.save(groupAccount("가족 통장", "123456"));

        assertThatThrownBy(() -> adapter.save(groupAccount("가족 통장2", "123456")))
                .isInstanceOf(FinanceAccount.DuplicateAccountNoException.class);
    }

    @Test
    void softDeleteByUserId_softDeletesOnlyThatUsersOwnedAccounts() {
        FinanceAccount mine = adapter.save(personalAccount(userId, "내계좌", null));
        FinanceAccount others = adapter.save(personalAccount(otherUserId, "타인계좌", null));

        adapter.softDeleteByUserId(userId);

        assertThat(adapter.findActiveById(mine.id())).isEmpty();
        assertThat(adapter.findActiveById(others.id())).isPresent();
    }

    // 탈퇴 정리는 계좌번호·해시를 비운다 — 탈퇴 전에 따로 지운 계좌도 포함하고, 그 삭제 시각은 바꾸지 않는다
    @Test
    void softDeleteByUserId_clearsAccountNo_includingAlreadyDeleted() {
        FinanceAccount active = adapter.save(personalAccount(userId, "내계좌", "111"));
        FinanceAccount deletedBefore = adapter.save(personalAccount(userId, "지운계좌", "222"));
        FinanceAccount others = adapter.save(personalAccount(otherUserId, "타인계좌", "333"));
        jdbcTemplate.update("UPDATE finance_accounts SET deleted_at = '2026-01-01T00:00:00Z' WHERE id = ?", deletedBefore.id());

        adapter.softDeleteByUserId(userId);

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM finance_accounts WHERE user_id = ? AND deleted_at IS NOT NULL "
                + "AND account_no IS NULL AND account_no_hash IS NULL", Integer.class, userId)).isEqualTo(2);
        assertThat(jdbcTemplate.queryForObject("SELECT deleted_at = '2026-01-01T00:00:00Z' FROM finance_accounts WHERE id = ?",
                Boolean.class, deletedBefore.id())).isTrue();
        assertThat(adapter.findActiveById(active.id())).isEmpty();
        assertThat(adapter.findActiveById(others.id()).orElseThrow().accountNo()).isEqualTo("333");
    }

    // 단건 삭제는 실행 취소가 있어 계좌번호를 남긴다
    @Test
    void softDelete_keepsAccountNoForRestore() {
        FinanceAccount saved = adapter.save(personalAccount(userId, "내계좌", "111"));

        adapter.softDelete(saved.id());
        adapter.restore(saved.id());

        assertThat(adapter.findActiveById(saved.id()).orElseThrow().accountNo()).isEqualTo("111");
    }

    @Test
    void restore_bringsSoftDeletedAccountBackIntoMyScope() {
        FinanceAccount saved = adapter.save(groupAccount("삭제예정계좌", null));
        adapter.softDelete(saved.id());
        assertThat(adapter.findMyScope(new FinanceScope(userId, groupId))).isEmpty();

        adapter.restore(saved.id());

        assertThat(adapter.findMyScope(new FinanceScope(userId, groupId))).extracting(FinanceAccount::id).containsExactly(saved.id());
        assertThat(adapter.findActiveById(saved.id())).isPresent();
    }

    // 탈퇴자가 등록한 공유 계좌는 쓰고 있는 것도 지운 것도 개인정보를 비우고 넘긴다. 남이 등록한 계좌와 개인 계좌는 그대로다
    @Test
    void reassignGroupOwned_blanksPersonalDataOfAccountsLeaverRegistered() {
        UUID deleted = accountRow(groupId, userId, true);
        UUID active = accountRow(groupId, userId, false);
        UUID othersActive = accountRow(groupId, otherUserId, false);
        UUID othersDeleted = accountRow(groupId, otherUserId, true);
        UUID personalDeleted = accountRow(null, userId, true);

        adapter.reassignGroupOwned(new GroupHandover(groupId, userId, otherUserId));

        String personal = "SELECT account_no, account_no_hash, owner, memo FROM finance.finance_accounts WHERE id = ?";
        assertThat(jdbcTemplate.queryForMap(personal, deleted).values()).containsOnlyNulls();
        assertThat(jdbcTemplate.queryForMap(personal, active).values()).containsOnlyNulls();
        assertThat(adapter.findActiveById(active).orElseThrow().name()).isEqualTo("통장"); // 계좌 자체와 이름은 남는다
        assertThat(jdbcTemplate.queryForMap(personal, othersActive).values()).doesNotContainNull();
        assertThat(jdbcTemplate.queryForMap(personal, othersDeleted).values()).doesNotContainNull();
        assertThat(jdbcTemplate.queryForMap(personal, personalDeleted).values()).doesNotContainNull();
        assertThat(jdbcTemplate.queryForList("SELECT DISTINCT user_id FROM finance.finance_accounts WHERE group_id = ?", UUID.class, groupId))
                .containsExactly(otherUserId);
    }

    // 지운 지 기한이 지난 계좌는 계좌번호와 해시만 비운다 — 명의·메모·이름은 본인의 과거 기록 표시에 쓰인다
    @Test
    void blankAccountNoDeletedBefore_blanksOnlyAccountNoOfRowsDeletedBeforeThreshold() {
        Instant before = Instant.parse("2026-01-31T00:00:00Z");
        UUID expired = accountRow(null, userId, true);
        UUID atThreshold = accountRow(null, userId, true);
        UUID active = accountRow(null, userId, false);
        deletedAt(expired, before.minusSeconds(1));
        deletedAt(atThreshold, before);

        assertThat(adapter.blankAccountNoDeletedBefore(before)).isEqualTo(1);

        String accountNo = "SELECT account_no, account_no_hash FROM finance.finance_accounts WHERE id = ?";
        assertThat(jdbcTemplate.queryForMap(accountNo, expired).values()).containsOnlyNulls();
        assertThat(jdbcTemplate.queryForMap("SELECT owner, memo, name FROM finance.finance_accounts WHERE id = ?", expired).values()).doesNotContainNull();
        assertThat(jdbcTemplate.queryForMap(accountNo, atThreshold).values()).doesNotContainNull();
        assertThat(jdbcTemplate.queryForMap(accountNo, active).values()).doesNotContainNull();
        assertThat(adapter.blankAccountNoDeletedBefore(before)).isZero(); // 이미 비운 행은 다시 세지 않는다
    }

    private void deletedAt(UUID id, Instant at) {
        jdbcTemplate.update("UPDATE finance.finance_accounts SET deleted_at = ? WHERE id = ?", Timestamp.from(at), id);
    }

    private UUID accountRow(UUID group, UUID owner, boolean deleted) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO finance.finance_accounts (id, group_id, user_id, account_type, name, account_no, account_no_hash, owner, memo, deleted_at) "
                + "VALUES (?, ?, ?, 'BANK', '통장', 'enc', ?, '홍길동', '메모', " + (deleted ? "now()" : "NULL") + ")", id, group, owner, "hash-" + id);
        return id;
    }
}
