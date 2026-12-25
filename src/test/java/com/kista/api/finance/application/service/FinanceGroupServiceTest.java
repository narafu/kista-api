package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.domain.model.FinanceGroup;
import com.kista.api.finance.domain.model.FinanceGroupInvitation;
import com.kista.api.finance.domain.model.FinanceGroupMember;
import com.kista.shared.support.FixedClockTestConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

// 그룹은 초대로만 생성된다(1인1그룹) — personal 자동생성 그룹·reassignGroup 이관 개념은 V17에서 폐기됐다.
// 리소스(finance_transactions 등)의 group_id는 탈퇴해도 그대로 유지되고 이관하지 않는다.
@ExtendWith(MockitoExtension.class)
@DisplayName("FinanceGroupService 단위 테스트")
class FinanceGroupServiceTest {

    @Mock FinanceGroupStore financeGroupStore;
    private static final Clock CLOCK = FixedClockTestConfig.FIXED;
    FinanceGroupService financeGroupService;

    @BeforeEach
    void setUp() {
        financeGroupService = new FinanceGroupService(financeGroupStore, CLOCK);
    }

    private final UUID groupId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID(); // 호출 주체(actor)
    private final UUID targetUserId = UUID.randomUUID(); // 대상(target)

    // ----- invite -----

    @Test
    @DisplayName("무그룹 유저가 초대하면 새 그룹을 만들고 본인을 OWNER로 등록한 뒤 초대를 발급한다")
    void invite_noCurrentGroup_createsGroupAndAddsSelfAsOwner() {
        when(financeGroupStore.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        when(financeGroupStore.createGroup()).thenReturn(groupId);
        FinanceGroupInvitation invitation = new FinanceGroupInvitation(UUID.randomUUID(), groupId, userId, null,
                "code1234abcd5678", FinanceGroupInvitation.Status.PENDING, Instant.now(CLOCK).plus(72, ChronoUnit.HOURS), null);
        when(financeGroupStore.createInvitation(eq(groupId), eq(userId), anyString(), any(Instant.class)))
                .thenReturn(invitation);

        FinanceGroupInvitation result = financeGroupService.invite(groupId, userId, 72);

        assertThat(result).isEqualTo(invitation);
        InOrder order = inOrder(financeGroupStore);
        order.verify(financeGroupStore).releaseMembershipsOfDeletedGroups(userId); // 해체된 그룹의 보이지 않는 멤버십 정리
        order.verify(financeGroupStore).createGroup();
        order.verify(financeGroupStore).addMember(groupId, userId, FinanceGroup.MemberRole.OWNER);
    }

    @Test
    @DisplayName("이미 그룹이 있고 OWNER면 초대 성공")
    void invite_hasGroup_owner_succeeds() {
        when(financeGroupStore.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(financeGroupStore.findRole(groupId, userId)).thenReturn(Optional.of(FinanceGroup.MemberRole.OWNER));
        FinanceGroupInvitation invitation = new FinanceGroupInvitation(UUID.randomUUID(), groupId, userId, null,
                "code1234abcd5678", FinanceGroupInvitation.Status.PENDING, Instant.now(CLOCK).plus(72, ChronoUnit.HOURS), null);
        when(financeGroupStore.createInvitation(eq(groupId), eq(userId), anyString(), any(Instant.class)))
                .thenReturn(invitation);

        FinanceGroupInvitation result = financeGroupService.invite(groupId, userId, 72);

        assertThat(result).isEqualTo(invitation);
        verify(financeGroupStore, never()).createGroup();
    }

    @Test
    @DisplayName("이미 그룹이 있고 MEMBER(OWNER 아님)면 SecurityException")
    void invite_hasGroup_member_throwsSecurityException() {
        when(financeGroupStore.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(financeGroupStore.findRole(groupId, userId)).thenReturn(Optional.of(FinanceGroup.MemberRole.MEMBER));

        assertThatThrownBy(() -> financeGroupService.invite(groupId, userId, 72))
                .isInstanceOf(SecurityException.class);

        verify(financeGroupStore, never()).createInvitation(any(), any(), any(), any());
    }

    @Test
    @DisplayName("이미 그룹이 있는데 경로의 그룹이 내 그룹이 아니면 SecurityException")
    void invite_hasGroup_otherGroupId_throwsSecurityException() {
        when(financeGroupStore.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));

        assertThatThrownBy(() -> financeGroupService.invite(UUID.randomUUID(), userId, 72))
                .isInstanceOf(SecurityException.class);

        verify(financeGroupStore, never()).createInvitation(any(), any(), any(), any());
    }

    // ----- respondToInvitation -----

    private FinanceGroupInvitation pendingInvitation(Instant expiresAt) {
        return new FinanceGroupInvitation(UUID.randomUUID(), groupId, userId, null,
                "codeabcd12345678", FinanceGroupInvitation.Status.PENDING, expiresAt, null);
    }

    // 초대한 그룹이 살아 있고 발급자가 아직 그 그룹 멤버인 상태
    private void liveGroupWithIssuer() {
        when(financeGroupStore.findById(groupId)).thenReturn(Optional.of(new FinanceGroup(groupId, null)));
        when(financeGroupStore.findRole(groupId, userId)).thenReturn(Optional.of(FinanceGroup.MemberRole.OWNER));
    }

    @Test
    @DisplayName("PENDING + 미만료 + ACCEPTED + 무그룹 유저 → 해체 그룹 멤버십 정리, 조건부 상태 갱신 후 addMember 순서로 호출")
    void respond_pendingNotExpiredAccepted_noCurrentGroup_updatesStatusThenAddsMember() {
        FinanceGroupInvitation invitation = pendingInvitation(Instant.now(CLOCK).plus(1, ChronoUnit.HOURS));
        when(financeGroupStore.findInvitationByCodeOrThrow(invitation.code())).thenReturn(invitation);
        liveGroupWithIssuer();
        when(financeGroupStore.findCurrentGroupId(targetUserId)).thenReturn(Optional.empty());
        when(financeGroupStore.respondToPendingInvitation(invitation.id(), FinanceGroupInvitation.Status.ACCEPTED, targetUserId, Instant.now(CLOCK)))
                .thenReturn(true);

        FinanceGroupInvitation result = financeGroupService.respondToInvitation(invitation.code(), targetUserId, FinanceGroupInvitation.Status.ACCEPTED);

        assertThat(result.status()).isEqualTo(FinanceGroupInvitation.Status.ACCEPTED);
        assertThat(result.inviteeUserId()).isEqualTo(targetUserId);
        InOrder inOrder = inOrder(financeGroupStore);
        inOrder.verify(financeGroupStore).releaseMembershipsOfDeletedGroups(targetUserId);
        inOrder.verify(financeGroupStore).respondToPendingInvitation(invitation.id(), FinanceGroupInvitation.Status.ACCEPTED, targetUserId, Instant.now(CLOCK));
        inOrder.verify(financeGroupStore).addMember(invitation.groupId(), targetUserId, FinanceGroup.MemberRole.MEMBER);
    }

    @Test
    @DisplayName("조건부 갱신이 0건(동시 수락·그새 만료)이면 InvalidInvitationStateException, addMember 호출 안 됨")
    void respond_conditionalUpdateLost_throwsInvalidState() {
        FinanceGroupInvitation invitation = pendingInvitation(Instant.now(CLOCK).plus(1, ChronoUnit.HOURS));
        when(financeGroupStore.findInvitationByCodeOrThrow(invitation.code())).thenReturn(invitation);
        liveGroupWithIssuer();
        when(financeGroupStore.findCurrentGroupId(targetUserId)).thenReturn(Optional.empty());
        when(financeGroupStore.respondToPendingInvitation(any(), any(), any(), any())).thenReturn(false);

        assertThatThrownBy(() -> financeGroupService.respondToInvitation(invitation.code(), targetUserId, FinanceGroupInvitation.Status.ACCEPTED))
                .isInstanceOf(FinanceGroupInvitation.InvalidInvitationStateException.class);
        verify(financeGroupStore, never()).addMember(any(), any(), any());
    }

    @Test
    @DisplayName("초대한 그룹이 해체됐거나 발급자가 그룹을 떠났으면 수락은 InvalidInvitationStateException")
    void respond_accepted_groupGoneOrIssuerLeft_throwsInvalidState() {
        FinanceGroupInvitation invitation = pendingInvitation(Instant.now(CLOCK).plus(1, ChronoUnit.HOURS));
        when(financeGroupStore.findInvitationByCodeOrThrow(invitation.code())).thenReturn(invitation);
        when(financeGroupStore.findById(groupId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> financeGroupService.respondToInvitation(invitation.code(), targetUserId, FinanceGroupInvitation.Status.ACCEPTED))
                .isInstanceOf(FinanceGroupInvitation.InvalidInvitationStateException.class)
                .hasMessageContaining("해체");

        when(financeGroupStore.findById(groupId)).thenReturn(Optional.of(new FinanceGroup(groupId, null)));
        when(financeGroupStore.findRole(groupId, userId)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> financeGroupService.respondToInvitation(invitation.code(), targetUserId, FinanceGroupInvitation.Status.ACCEPTED))
                .isInstanceOf(FinanceGroupInvitation.InvalidInvitationStateException.class);

        verify(financeGroupStore, never()).respondToPendingInvitation(any(), any(), any(), any());
        verify(financeGroupStore, never()).addMember(any(), any(), any());
    }

    // 회귀(플랜 항목 7): 1인1그룹 강제 — 이미 다른 그룹에 소속된 사용자가 초대를 수락하려 하면 거부돼야 한다.
    @Test
    @DisplayName("이미 다른 그룹에 소속된 유저가 ACCEPTED 응답하면 MembershipConflictException(409), addMember 호출 안 됨")
    void respond_accepted_alreadyBelongsToAnotherGroup_rejected() {
        FinanceGroupInvitation invitation = pendingInvitation(Instant.now(CLOCK).plus(1, ChronoUnit.HOURS));
        when(financeGroupStore.findInvitationByCodeOrThrow(invitation.code())).thenReturn(invitation);
        liveGroupWithIssuer();
        when(financeGroupStore.findCurrentGroupId(targetUserId)).thenReturn(Optional.of(UUID.randomUUID()));

        assertThatThrownBy(() -> financeGroupService.respondToInvitation(
                invitation.code(), targetUserId, FinanceGroupInvitation.Status.ACCEPTED))
                .isInstanceOf(FinanceGroup.MembershipConflictException.class);

        verify(financeGroupStore, never()).addMember(any(), any(), any());
        verify(financeGroupStore, never()).respondToPendingInvitation(any(), any(), any(), any());
    }

    @Test
    @DisplayName("PENDING + 미만료 + DECLINED → 조건부 상태 갱신만 호출, addMember는 호출 안 됨")
    void respond_pendingNotExpiredDeclined_callsOnlyUpdateStatus() {
        FinanceGroupInvitation invitation = pendingInvitation(Instant.now(CLOCK).plus(1, ChronoUnit.HOURS));
        when(financeGroupStore.findInvitationByCodeOrThrow(invitation.code())).thenReturn(invitation);
        when(financeGroupStore.respondToPendingInvitation(invitation.id(), FinanceGroupInvitation.Status.DECLINED, targetUserId, Instant.now(CLOCK)))
                .thenReturn(true);

        financeGroupService.respondToInvitation(invitation.code(), targetUserId, FinanceGroupInvitation.Status.DECLINED);

        verify(financeGroupStore, never()).addMember(any(), any(), any());
        verify(financeGroupStore).respondToPendingInvitation(invitation.id(), FinanceGroupInvitation.Status.DECLINED, targetUserId, Instant.now(CLOCK));
        verify(financeGroupStore, never()).findCurrentGroupId(any());
    }

    @Test
    @DisplayName("이미 ACCEPTED인 초대에 응답하면 InvalidInvitationStateException")
    void respond_alreadyAccepted_throwsInvalidState() {
        FinanceGroupInvitation invitation = new FinanceGroupInvitation(UUID.randomUUID(), groupId, userId, targetUserId,
                "codeaccepted1234", FinanceGroupInvitation.Status.ACCEPTED, Instant.now(CLOCK).plus(1, ChronoUnit.HOURS), null);
        when(financeGroupStore.findInvitationByCodeOrThrow(invitation.code())).thenReturn(invitation);

        assertThatThrownBy(() -> financeGroupService.respondToInvitation(invitation.code(), targetUserId, FinanceGroupInvitation.Status.ACCEPTED))
                .isInstanceOf(FinanceGroupInvitation.InvalidInvitationStateException.class);

        verify(financeGroupStore, never()).addMember(any(), any(), any());
        verify(financeGroupStore, never()).respondToPendingInvitation(any(), any(), any(), any());
    }

    @Test
    @DisplayName("발급자 본인이 자기 초대 코드를 수락하면 SecurityException")
    void respond_selfAccept_throwsSecurityException() {
        FinanceGroupInvitation invitation = pendingInvitation(Instant.now(CLOCK).plus(1, ChronoUnit.HOURS));
        when(financeGroupStore.findInvitationByCodeOrThrow(invitation.code())).thenReturn(invitation);

        assertThatThrownBy(() -> financeGroupService.respondToInvitation(invitation.code(), userId, FinanceGroupInvitation.Status.ACCEPTED))
                .isInstanceOf(SecurityException.class);

        verify(financeGroupStore, never()).addMember(any(), any(), any());
        verify(financeGroupStore, never()).respondToPendingInvitation(any(), any(), any(), any());
    }

    @Test
    @DisplayName("만료된 초대는 status가 여전히 PENDING이어도 InvalidInvitationStateException")
    void respond_expiredButStillPending_throwsInvalidState() {
        FinanceGroupInvitation invitation = pendingInvitation(Instant.now(CLOCK).minus(1, ChronoUnit.HOURS));
        when(financeGroupStore.findInvitationByCodeOrThrow(invitation.code())).thenReturn(invitation);

        assertThatThrownBy(() -> financeGroupService.respondToInvitation(invitation.code(), targetUserId, FinanceGroupInvitation.Status.ACCEPTED))
                .isInstanceOf(FinanceGroupInvitation.InvalidInvitationStateException.class);

        verify(financeGroupStore, never()).addMember(any(), any(), any());
        verify(financeGroupStore, never()).respondToPendingInvitation(any(), any(), any(), any());
    }

    // ----- leaveGroup -----

    @Test
    @DisplayName("본인 탈퇴(self-leave)는 OWNER 여부와 무관하게 성공하고, 남은 OWNER가 있으면 그룹은 유지된다")
    void leaveGroup_selfLeave_remainingOwner_succeeds() {
        when(financeGroupStore.findRole(groupId, userId)).thenReturn(Optional.of(FinanceGroup.MemberRole.MEMBER));
        when(financeGroupStore.findActiveMembers(groupId)).thenReturn(List.of(
                new FinanceGroupMember(UUID.randomUUID(), groupId, userId, FinanceGroup.MemberRole.MEMBER, Instant.now(CLOCK), null),
                new FinanceGroupMember(UUID.randomUUID(), groupId, targetUserId, FinanceGroup.MemberRole.OWNER, Instant.now(CLOCK), null)));

        financeGroupService.leaveGroup(groupId, userId, userId);

        verify(financeGroupStore).softDeleteMembership(groupId, userId);
        verify(financeGroupStore, never()).softDelete(any());
        verify(financeGroupStore, never()).updateMemberRole(any(), any(), any());
    }

    @Test
    @DisplayName("타인 대상 + 호출자 OWNER면 성공 (타인 제거)")
    void leaveGroup_ownerRemovesOther_succeeds() {
        when(financeGroupStore.findRole(groupId, userId)).thenReturn(Optional.of(FinanceGroup.MemberRole.OWNER));
        when(financeGroupStore.findActiveMembers(groupId)).thenReturn(List.of(
                new FinanceGroupMember(UUID.randomUUID(), groupId, userId, FinanceGroup.MemberRole.OWNER, Instant.now(CLOCK), null)));

        financeGroupService.leaveGroup(groupId, userId, targetUserId);

        verify(financeGroupStore).softDeleteMembership(groupId, targetUserId);
        verify(financeGroupStore, never()).softDelete(any());
        verify(financeGroupStore, never()).updateMemberRole(any(), any(), any());
    }

    @Test
    @DisplayName("타인 대상 + 호출자가 일반 MEMBER면 SecurityException")
    void leaveGroup_plainMemberRemovesOther_throws() {
        when(financeGroupStore.findRole(groupId, userId)).thenReturn(Optional.of(FinanceGroup.MemberRole.MEMBER));

        assertThatThrownBy(() -> financeGroupService.leaveGroup(groupId, userId, targetUserId))
                .isInstanceOf(SecurityException.class);

        verify(financeGroupStore, never()).softDeleteMembership(any(), any());
    }

    @Test
    @DisplayName("마지막 멤버가 나가면(남은 활성 멤버 0명) 그룹도 소프트 삭제된다")
    void leaveGroup_lastMemberLeaves_softDeletesGroup() {
        when(financeGroupStore.findRole(groupId, userId)).thenReturn(Optional.of(FinanceGroup.MemberRole.OWNER));
        when(financeGroupStore.findActiveMembers(groupId)).thenReturn(List.of()); // 이탈자 본인 외 아무도 없음

        financeGroupService.leaveGroup(groupId, userId, userId);

        verify(financeGroupStore).softDelete(groupId);
        verify(financeGroupStore).expirePendingInvitations(groupId, null); // 그룹이 사라지면 그 그룹의 대기 초대 전부 만료
        verify(financeGroupStore, never()).updateMemberRole(any(), any(), any());
    }

    @Test
    @DisplayName("OWNER가 나가고 남은 멤버 중 OWNER가 없으면 가장 먼저 합류한 멤버가 새 OWNER로 승격된다")
    void leaveGroup_ownerLeavesWithNoOwnerRemaining_promotesEarliestMember() {
        when(financeGroupStore.findRole(groupId, userId)).thenReturn(Optional.of(FinanceGroup.MemberRole.OWNER));
        UUID laterMemberId = UUID.randomUUID();
        Instant earlier = Instant.now(CLOCK).minus(10, ChronoUnit.HOURS);
        Instant later = Instant.now(CLOCK);
        when(financeGroupStore.findActiveMembers(groupId)).thenReturn(List.of(
                new FinanceGroupMember(UUID.randomUUID(), groupId, laterMemberId, FinanceGroup.MemberRole.MEMBER, later, null),
                new FinanceGroupMember(UUID.randomUUID(), groupId, targetUserId, FinanceGroup.MemberRole.MEMBER, earlier, null)));

        financeGroupService.leaveGroup(groupId, userId, userId);

        verify(financeGroupStore).updateMemberRole(groupId, targetUserId, FinanceGroup.MemberRole.OWNER);
        verify(financeGroupStore, never()).softDelete(any());
    }

    // 회귀(플랜 항목 6): 그룹 탈퇴 후 리소스의 group_id는 그대로 유지되고 이관하지 않는다 — leaveGroup()이
    // 카테고리/거래/예산/자산/계좌 Store를 전혀 건드리지 않는지(즉 데이터 이관 로직이 없는지) 검증한다.
    @Test
    @DisplayName("탈퇴는 멤버십만 소프트 삭제할 뿐 다른 어떤 리소스 Store도 건드리지 않는다")
    void leaveGroup_doesNotTouchAnyResourceData() {
        when(financeGroupStore.findRole(groupId, userId)).thenReturn(Optional.of(FinanceGroup.MemberRole.MEMBER));
        when(financeGroupStore.findActiveMembers(groupId)).thenReturn(List.of(
                new FinanceGroupMember(UUID.randomUUID(), groupId, targetUserId, FinanceGroup.MemberRole.OWNER, Instant.now(CLOCK), null)));

        financeGroupService.leaveGroup(groupId, userId, userId);

        verify(financeGroupStore).lockGroup(groupId); // 동시 이탈을 줄 세운다
        verify(financeGroupStore).softDeleteMembership(groupId, userId);
        verify(financeGroupStore).expirePendingInvitations(groupId, userId); // 떠난 사람이 발급한 대기 초대 만료
        verifyNoMoreInteractions(financeGroupStore);
    }

    // ----- listMyGroups / listMembers -----

    @Test
    @DisplayName("listMyGroups는 findByMemberUserId 결과를 그대로 반환")
    void listMyGroups_delegatesToStore() {
        FinanceGroup group = new FinanceGroup(groupId, null);
        when(financeGroupStore.findByMemberUserId(userId)).thenReturn(List.of(group));

        assertThat(financeGroupService.listMyGroups(userId)).containsExactly(group);
    }

    @Test
    @DisplayName("listMembers는 호출자가 멤버가 아니면 SecurityException")
    void listMembers_notAMember_throwsSecurityException() {
        when(financeGroupStore.findRole(groupId, userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> financeGroupService.listMembers(groupId, userId))
                .isInstanceOf(SecurityException.class);
    }
}
