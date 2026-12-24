package com.kista.api.finance.adapter.out.persistence;

import com.kista.shared.support.DataJpaTestBase;
import com.kista.api.finance.domain.model.FinanceGroup;
import com.kista.api.finance.domain.model.FinanceGroupInvitation;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// 그룹은 초대로만 생성된다(1인1그룹) — personal 자동생성 그룹 개념은 V17에서 폐기됐다.
@Import({FinanceGroupPersistenceAdapter.class})
@Execution(ExecutionMode.SAME_THREAD)
class FinanceGroupPersistenceAdapterTest extends DataJpaTestBase {

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired EntityManager entityManager;
    @Autowired FinanceGroupPersistenceAdapter adapter;

    private UUID userId;

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();

        jdbcTemplate.update(
                "INSERT INTO users (id, kakao_id, status, role, created_at, updated_at) VALUES (?, ?, ?, ?, now(), now())",
                userId, "kakao_" + userId, "ACTIVE", "USER");
    }

    @Test
    void findCurrentGroupId_noMembership_returnsEmpty() {
        assertThat(adapter.findCurrentGroupId(userId)).isEmpty();
    }

    @Test
    void createGroup_thenAddMember_findCurrentGroupIdReturnsIt() {
        UUID groupId = adapter.createGroup();
        adapter.addMember(groupId, userId, FinanceGroup.MemberRole.OWNER);

        assertThat(adapter.findCurrentGroupId(userId)).contains(groupId);
        assertThat(adapter.findByMemberUserId(userId)).extracting(FinanceGroup::id).containsExactly(groupId);
    }

    @Test
    void addMember_calledTwiceForSameGroupAndUser_isIdempotentAndDoesNotPoisonTransaction() {
        UUID groupId = adapter.createGroup();

        // ON CONFLICT DO NOTHING이라 두 번째 호출도 예외 없이 끝나야 한다 — 존재 확인 후
        // catch(DataIntegrityViolationException)로 삼키던 옛 구현은 두 번째 INSERT가 제약을 위반하는 순간
        // 이 트랜잭션 전체를 abort 상태로 만들어, 바로 다음 줄의 DB 호출이 실패했다.
        adapter.addMember(groupId, userId, FinanceGroup.MemberRole.MEMBER);
        adapter.addMember(groupId, userId, FinanceGroup.MemberRole.MEMBER);

        assertThat(adapter.findActiveMembers(groupId)).hasSize(1);
    }

    @Test
    void findRole_activeMember_returnsRole() {
        UUID groupId = adapter.createGroup();
        adapter.addMember(groupId, userId, FinanceGroup.MemberRole.OWNER);

        assertThat(adapter.findRole(groupId, userId)).contains(FinanceGroup.MemberRole.OWNER);
    }

    @Test
    void findRole_softDeletedMembership_returnsEmpty() {
        UUID groupId = adapter.createGroup();
        adapter.addMember(groupId, userId, FinanceGroup.MemberRole.MEMBER);
        adapter.softDeleteMembership(groupId, userId);

        assertThat(adapter.findRole(groupId, userId)).isEmpty();
    }

    @Test
    void updateMemberRole_changesRole() {
        UUID groupId = adapter.createGroup();
        adapter.addMember(groupId, userId, FinanceGroup.MemberRole.MEMBER);

        adapter.updateMemberRole(groupId, userId, FinanceGroup.MemberRole.OWNER);

        assertThat(adapter.findRole(groupId, userId)).contains(FinanceGroup.MemberRole.OWNER);
    }

    @Test
    void softDelete_excludesGroupFromFindById() {
        UUID groupId = adapter.createGroup();

        adapter.softDelete(groupId);
        entityManager.clear();

        assertThat(adapter.findById(groupId)).isEmpty();
    }

    @Test
    void createInvitation_thenFindByCode_roundTrips() {
        UUID groupId = adapter.createGroup();
        String code = "abcd1234efgh5678";
        Instant expiresAt = Instant.now().plus(72, ChronoUnit.HOURS);

        FinanceGroupInvitation created = adapter.createInvitation(groupId, userId, code, expiresAt);

        assertThat(created.status()).isEqualTo(FinanceGroupInvitation.Status.PENDING);
        assertThat(adapter.findInvitationByCode(code)).contains(created);
    }

    @Test
    void respondToPendingInvitation_updatesOnlyPendingNotExpired() {
        UUID groupId = adapter.createGroup();
        UUID inviteeId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, kakao_id, status, role, created_at, updated_at) VALUES (?, ?, ?, ?, now(), now())",
                inviteeId, "kakao_" + inviteeId, "ACTIVE", "USER");
        Instant now = Instant.parse("2026-12-21T00:00:00Z");
        FinanceGroupInvitation invitation = adapter.createInvitation(groupId, userId, "code9999zzzz0000", now.plus(72, ChronoUnit.HOURS));
        FinanceGroupInvitation expired = adapter.createInvitation(groupId, userId, "code9999zzzz0001", now.minusSeconds(1));

        assertThat(adapter.respondToPendingInvitation(invitation.id(), FinanceGroupInvitation.Status.ACCEPTED, inviteeId, now)).isTrue();
        // 두 번째 응답(동시 수락의 진 쪽)과 만료된 초대는 0건
        assertThat(adapter.respondToPendingInvitation(invitation.id(), FinanceGroupInvitation.Status.ACCEPTED, inviteeId, now)).isFalse();
        assertThat(adapter.respondToPendingInvitation(expired.id(), FinanceGroupInvitation.Status.ACCEPTED, inviteeId, now)).isFalse();

        entityManager.clear();
        FinanceGroupInvitation updated = adapter.findInvitationByCode("code9999zzzz0000").orElseThrow();
        assertThat(updated.status()).isEqualTo(FinanceGroupInvitation.Status.ACCEPTED);
        assertThat(updated.inviteeUserId()).isEqualTo(inviteeId);
    }

    @Test
    void expirePendingInvitations_byIssuerOrWholeGroup() {
        UUID groupId = adapter.createGroup();
        UUID otherIssuer = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO users (id, kakao_id, status, role, created_at, updated_at) VALUES (?, ?, ?, ?, now(), now())",
                otherIssuer, "kakao_" + otherIssuer, "ACTIVE", "USER");
        Instant later = Instant.now().plus(72, ChronoUnit.HOURS);
        adapter.createInvitation(groupId, userId, "codeissuer000001", later);
        adapter.createInvitation(groupId, otherIssuer, "codeissuer000002", later);

        adapter.expirePendingInvitations(groupId, userId);
        entityManager.clear();
        assertThat(adapter.findInvitationByCode("codeissuer000001").orElseThrow().status()).isEqualTo(FinanceGroupInvitation.Status.EXPIRED);
        assertThat(adapter.findInvitationByCode("codeissuer000002").orElseThrow().status()).isEqualTo(FinanceGroupInvitation.Status.PENDING);

        adapter.expirePendingInvitations(groupId, null);
        entityManager.clear();
        assertThat(adapter.findInvitationByCode("codeissuer000002").orElseThrow().status()).isEqualTo(FinanceGroupInvitation.Status.EXPIRED);
    }

    @Test
    void releaseMembershipsOfDeletedGroups_freesOneActiveGroupSlot() {
        UUID deletedGroup = adapter.createGroup();
        adapter.addMember(deletedGroup, userId, FinanceGroup.MemberRole.MEMBER);
        adapter.softDelete(deletedGroup);
        entityManager.flush();
        UUID newGroup = adapter.createGroup();
        assertThat(adapter.findCurrentGroupId(userId)).isEmpty(); // 해체된 그룹 멤버십은 현재 그룹으로 안 보인다

        adapter.releaseMembershipsOfDeletedGroups(userId);
        adapter.addMember(newGroup, userId, FinanceGroup.MemberRole.OWNER); // 1인1그룹 유니크에 막히지 않는다

        assertThat(adapter.findCurrentGroupId(userId)).contains(newGroup);
    }

    // 만료 30일이 지났거나(상태 무관) 수락·거절한 지 30일이 지난 초대만 지운다
    @Test
    void deleteFinishedInvitations_onlyLongFinished() {
        UUID groupId = adapter.createGroup();
        entityManager.flush();
        Instant now = Instant.now();
        insertInvitation(groupId, "PENDING", now.minus(31, ChronoUnit.DAYS), now.minus(40, ChronoUnit.DAYS));
        insertInvitation(groupId, "EXPIRED", now.minus(31, ChronoUnit.DAYS), now.minus(40, ChronoUnit.DAYS));
        insertInvitation(groupId, "ACCEPTED", now.plus(1, ChronoUnit.DAYS), now.minus(31, ChronoUnit.DAYS));
        insertInvitation(groupId, "DECLINED", now.plus(1, ChronoUnit.DAYS), now.minus(31, ChronoUnit.DAYS));
        UUID expiredRecently = insertInvitation(groupId, "PENDING", now.minus(29, ChronoUnit.DAYS), now.minus(40, ChronoUnit.DAYS));
        UUID acceptedRecently = insertInvitation(groupId, "ACCEPTED", now.plus(1, ChronoUnit.DAYS), now.minus(29, ChronoUnit.DAYS));
        UUID stillPending = insertInvitation(groupId, "PENDING", now.plus(1, ChronoUnit.DAYS), now.minus(31, ChronoUnit.DAYS));

        adapter.deleteFinishedInvitations(now.minus(30, ChronoUnit.DAYS));

        assertThat(jdbcTemplate.queryForList("SELECT id FROM finance.finance_group_invitations WHERE group_id = ?", UUID.class, groupId))
                .containsExactlyInAnyOrder(expiredRecently, acceptedRecently, stillPending);
    }

    @Test
    void deleteFinishedInvitations_moreThanOneChunk() {
        UUID groupId = adapter.createGroup();
        entityManager.flush();
        jdbcTemplate.update("INSERT INTO finance.finance_group_invitations (group_id, invited_by, code, expires_at) "
                + "SELECT ?, ?, left(gen_random_uuid()::text, 16), now() - interval '31 days' FROM generate_series(1, 1001)", groupId, userId);

        assertThat(adapter.deleteFinishedInvitations(Instant.now().minus(30, ChronoUnit.DAYS))).isGreaterThanOrEqualTo(1001);
    }

    private UUID insertInvitation(UUID groupId, String status, Instant expiresAt, Instant updatedAt) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO finance.finance_group_invitations (id, group_id, invited_by, code, status, expires_at, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, now(), ?)",
                id, groupId, userId, id.toString().substring(0, 16), status, Timestamp.from(expiresAt), Timestamp.from(updatedAt));
        return id;
    }
}
