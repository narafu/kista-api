package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.domain.model.FinanceGroup;
import com.kista.api.finance.domain.model.FinanceGroupInvitation;
import com.kista.api.finance.domain.model.FinanceGroupMember;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class FinanceGroupService {

    private final FinanceGroupStore financeGroupStore;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    @Transactional(readOnly = true)
    public List<FinanceGroup> listMyGroups(UUID userId) {
        return financeGroupStore.findByMemberUserId(userId);
    }

    @Transactional(readOnly = true)
    public List<FinanceGroupMember> listMembers(UUID groupId, UUID userId) {
        if (financeGroupStore.findRole(groupId, userId).isEmpty()) {
            throw new SecurityException("그룹 멤버만 멤버 목록을 조회할 수 있습니다");
        }
        return financeGroupStore.findActiveMembers(groupId);
    }

    // 무그룹 유저가 초대하면 그 자리에서 새 그룹을 만들고 본인을 OWNER로 등록한다. 이미 그룹이 있으면
    // 그 그룹의 OWNER만 초대할 수 있다(기존 정책 유지).
    public FinanceGroupInvitation invite(UUID groupId, UUID userId, long expiresInHours) {
        UUID targetGroupId = financeGroupStore.findCurrentGroupId(userId).orElse(null);
        if (targetGroupId == null) {
            // 해체된 그룹에 남은 보이지 않는 멤버십이 1인1그룹 유니크를 막지 않게 먼저 정리한다
            financeGroupStore.releaseMembershipsOfDeletedGroups(userId);
            targetGroupId = financeGroupStore.createGroup();
            financeGroupStore.addMember(targetGroupId, userId, FinanceGroup.MemberRole.OWNER);
        } else {
            // 이미 그룹이 있으면 경로의 그룹이 내 그룹이어야 한다 — 그룹이 없을 때는 새로 만들 그룹이라 경로 값을 쓰지 않는다(UI는 자리표시로 내 ID를 보낸다)
            if (!targetGroupId.equals(groupId)) {
                throw new SecurityException("내 그룹에만 초대할 수 있습니다");
            }
            boolean isOwner = financeGroupStore.findRole(targetGroupId, userId)
                    .filter(role -> role == FinanceGroup.MemberRole.OWNER)
                    .isPresent();
            if (!isOwner) {
                throw new SecurityException("그룹 소유자만 초대할 수 있습니다");
            }
        }
        String code = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        Instant expiresAt = Instant.now(clock).plus(expiresInHours, ChronoUnit.HOURS);
        FinanceGroupInvitation invitation = financeGroupStore.createInvitation(targetGroupId, userId, code, expiresAt);
        log.info("그룹 초대 생성: groupId={}, invitedBy={}", targetGroupId, userId);
        return invitation;
    }

    public FinanceGroupInvitation respondToInvitation(String code, UUID userId, FinanceGroupInvitation.Status status) {
        if (status != FinanceGroupInvitation.Status.ACCEPTED && status != FinanceGroupInvitation.Status.DECLINED) {
            throw new IllegalArgumentException("초대 응답은 수락 또는 거절만 가능합니다.");
        }
        FinanceGroupInvitation invitation = financeGroupStore.findInvitationByCodeOrThrow(code);
        if (invitation.invitedBy().equals(userId)) {
            throw new SecurityException("본인이 발급한 초대 코드는 본인이 수락할 수 없습니다");
        }
        Instant now = Instant.now(clock);
        if (invitation.status() != FinanceGroupInvitation.Status.PENDING || !invitation.expiresAt().isAfter(now)) {
            throw new FinanceGroupInvitation.InvalidInvitationStateException("만료되었거나 이미 처리된 초대입니다");
        }
        if (status == FinanceGroupInvitation.Status.ACCEPTED) {
            // 그룹이 해체됐거나 발급자가 그룹을 떠났으면 쓸 수 없는 초대다 — 받으면 아무도 없는 그룹의 보이지 않는 멤버십이 생긴다
            if (financeGroupStore.findById(invitation.groupId()).isEmpty()
                    || financeGroupStore.findRole(invitation.groupId(), invitation.invitedBy()).isEmpty()) {
                throw new FinanceGroupInvitation.InvalidInvitationStateException("초대한 그룹이 해체됐거나 초대한 사람이 그룹을 떠나 쓸 수 없는 초대입니다");
            }
            // 해체된 그룹에 남은 보이지 않는 멤버십은 정리하고, 1인1그룹 강제 — 이미 다른 그룹에 소속돼 있으면 수락 자체를 거부한다.
            financeGroupStore.releaseMembershipsOfDeletedGroups(userId);
            if (financeGroupStore.findCurrentGroupId(userId).isPresent()) {
                throw new FinanceGroup.MembershipConflictException("이미 다른 그룹에 소속되어 있습니다. 먼저 탈퇴해 주세요.");
            }
        }
        // 대기·만료 전 조건부 갱신을 멤버 추가보다 먼저 — 같은 코드를 동시에 수락하면 한 요청만 통과하고 나머지는 409
        if (!financeGroupStore.respondToPendingInvitation(invitation.id(), status, userId, now)) {
            throw new FinanceGroupInvitation.InvalidInvitationStateException("만료되었거나 이미 처리된 초대입니다");
        }
        if (status == FinanceGroupInvitation.Status.ACCEPTED) {
            financeGroupStore.addMember(invitation.groupId(), userId, FinanceGroup.MemberRole.MEMBER);
        }
        log.info("[userId={}] 그룹 초대 응답: code={}, status={}", userId, code, status);
        return invitation.respondedBy(status, userId);
    }

    // 그룹 이탈 — 리소스(finance_transactions 등)의 group_id는 그대로 유지되고 이관하지 않는다.
    // 나간 사람은 더 이상 멤버가 아니므로 findMyScope에서 그룹 데이터가 자연히 제외되고, 남은 사람은
    // 계속 조회된다. 회원 탈퇴(UserCascadeDeleter)와 달리 그룹 자체는 남길 수 있다.
    @Transactional
    public void leaveGroup(UUID groupId, UUID userId, UUID targetUserId) {
        // 역할을 읽기 전에 잠근다 — 동시에 떠나는 사람을 승계자로 고르면 그룹에 OWNER가 없어진다
        financeGroupStore.lockGroup(groupId);
        boolean isSelf = userId.equals(targetUserId);
        boolean isOwner = financeGroupStore.findRole(groupId, userId)
                .filter(role -> role == FinanceGroup.MemberRole.OWNER)
                .isPresent();
        if (!isSelf && !isOwner) {
            throw new SecurityException("본인 또는 그룹 소유자만 멤버를 제거할 수 있습니다");
        }
        // 마지막 멤버가 나가면 그룹은 아무도 초대할 수 없는 고아 상태가 된다 — 회원 탈퇴 시
        // FinanceUserDataEraseService(탈퇴 cascade)가 적용하는 것과 같은 규칙(활성 멤버 0명 → 그룹도 소프트 삭제, OWNER 승계)을 재사용한다.
        GroupMembershipSupport.removeMemberAndHandleSuccession(financeGroupStore, groupId, targetUserId);
        log.info("그룹 이탈: groupId={}, targetUserId={}, actorUserId={}", groupId, targetUserId, userId);
    }
}
