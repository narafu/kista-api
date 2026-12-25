package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.domain.model.FinanceGroup;
import com.kista.api.finance.domain.model.FinanceGroupMember;
import lombok.extern.slf4j.Slf4j;

import java.util.Comparator;
import java.util.UUID;

// 그룹 멤버십 제거 공용 로직 — FinanceGroupService.leaveGroup(그룹 이탈)과
// FinanceUserDataEraseService.eraseUserData(회원 탈퇴 cascade)가 재사용한다.
// 규칙: 나간 사람이 발급한 대기 중 초대는 만료, 마지막 멤버가 나가면 그룹도 소프트 삭제하고 그 그룹의 대기 중 초대를 모두 만료,
// OWNER가 나갔는데 남은 멤버 중 OWNER가 없으면 가장 먼저 합류한 멤버를 새 OWNER로 승격.
// 호출자가 역할을 읽기 전에 FinanceGroupStore.lockGroup으로 그룹을 잠가야 한다.
@Slf4j
final class GroupMembershipSupport {

    private GroupMembershipSupport() {
    }

    static void removeMemberAndHandleSuccession(FinanceGroupStore financeGroupStore, UUID groupId, UUID targetUserId) {
        boolean wasOwner = financeGroupStore.findRole(groupId, targetUserId)
                .filter(role -> role == FinanceGroup.MemberRole.OWNER)
                .isPresent();
        financeGroupStore.softDeleteMembership(groupId, targetUserId);
        // 떠난 사람이 발급한 초대로 들어오면 발급자 없는 그룹에 합류하게 된다
        financeGroupStore.expirePendingInvitations(groupId, targetUserId);

        // findActiveMembers가 방금 소프트 삭제한 멤버십을 아직 반영하지 않았을 수 있어 방어적으로 재필터링
        var remaining = financeGroupStore.findActiveMembers(groupId).stream()
                .filter(m -> !m.userId().equals(targetUserId))
                .toList();
        if (remaining.isEmpty()) {
            financeGroupStore.softDelete(groupId);
            financeGroupStore.expirePendingInvitations(groupId, null);
        } else if (wasOwner && remaining.stream().noneMatch(m -> m.role() == FinanceGroup.MemberRole.OWNER)) {
            FinanceGroupMember successor = remaining.stream()
                    .min(Comparator.comparing(FinanceGroupMember::joinedAt))
                    .orElseThrow();
            financeGroupStore.updateMemberRole(groupId, successor.userId(), FinanceGroup.MemberRole.OWNER);
            log.info("그룹 OWNER 승격: groupId={}, newOwner={}", groupId, successor.userId());
        }
    }
}
