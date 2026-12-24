package com.kista.api.finance.adapter.out.persistence;

import com.kista.api.finance.domain.model.FinanceGroup;
import com.kista.api.finance.domain.model.FinanceGroupInvitation;
import com.kista.api.finance.domain.model.FinanceGroupMember;
import com.kista.api.finance.domain.model.GroupHandover;
import com.kista.shared.platform.persistence.UuidV7;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

// 그룹 + 멤버 + 초대 3테이블을 한 애그리게이트로 덮는 저장소 — 3개 JpaRepository를 내부에서 조율한다.
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class FinanceGroupStore {

    private static final int DELETE_CHUNK = 1_000; // 끝난 초대 정리의 문장당 삭제 상한

    private final FinanceGroupJpaRepository groupJpaRepository;
    private final FinanceGroupMemberJpaRepository memberJpaRepository;
    private final FinanceGroupInvitationJpaRepository invitationJpaRepository;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // 1인1그룹 불변식이므로 결과는 최대 1개. 무그룹 유저는 empty.
    public Optional<UUID> findCurrentGroupId(UUID userId) {
        return groupJpaRepository.findCurrentGroupId(userId);
    }

    // 무그룹 유저가 초대를 발급하는 시점에 새 그룹을 만든다. 생성자는 OWNER로 별도 addMember 호출 필요.
    public UUID createGroup() {
        FinanceGroupEntity entity = FinanceGroupEntity.fromModel(new FinanceGroup(null, null));
        return groupJpaRepository.save(entity).getId();
    }

    // 내가 속한 그룹 전체
    public List<FinanceGroup> findByMemberUserId(UUID userId) {
        return groupJpaRepository.findByMemberUserId(userId).stream()
                .map(FinanceGroupEntity::toDomain)
                .toList();
    }

    public Optional<FinanceGroup> findById(UUID id) {
        return groupJpaRepository.findById(id).map(FinanceGroupEntity::toDomain);
    }

    public FinanceGroup findByIdOrThrow(UUID id) {
        return findById(id).orElseThrow(
                () -> new NoSuchElementException("그룹을 찾을 수 없습니다: " + id));
    }

    // 그룹 행을 트랜잭션 끝까지 잠근다 — 동시 이탈·추방·탈퇴를 줄 세운다. 역할·멤버를 읽기 전에 부른다
    public void lockGroup(UUID groupId) {
        groupJpaRepository.lockById(groupId);
    }

    public List<FinanceGroupMember> findActiveMembers(UUID groupId) {
        return memberJpaRepository.findByGroupId(groupId).stream()
                .map(FinanceGroupMemberEntity::toDomain)
                .toList();
    }

    public Optional<FinanceGroup.MemberRole> findRole(UUID groupId, UUID userId) {
        return memberJpaRepository.findByGroupIdAndUserId(groupId, userId).map(FinanceGroupMemberEntity::getRole);
    }

    // 이미 활성 멤버면 아무 일도 하지 않는다(멱등) — 같은 초대 코드가 동시에 두 번 수락되거나
    // 같은 그룹에 대해 두 개의 PENDING 초대가 각각 수락되는 경쟁을 안전하게 흡수한다.
    public void addMember(UUID groupId, UUID userId, FinanceGroup.MemberRole role) {
        // (group_id, user_id) 중복은 ON CONFLICT DO NOTHING으로 멱등하게 흡수한다 — 같은 초대 코드의 동시
        // 이중 수락, 또는 같은 그룹에 대한 두 개의 PENDING 초대가 각각 수락되는 경쟁 상황이 대상이다.
        // 반면 uq_finance_group_members_one_active_group(user_id 단독, 1인1그룹 불변식)은 insertIfAbsent의
        // ON CONFLICT 대상이 아니라서 위반 시 그대로 예외가 올라온다 — 서로 다른 두 그룹 초대를 동시에
        // 수락하는 TOCTOU 레이스(FinanceGroupService.respondToInvitation의 findCurrentGroupId 사전검증만으론
        // 못 막는 창구)의 최종 방어선. 트랜잭션이 이 지점에서 즉시 abort되므로 다음 문장을 실행하지 않고
        // 곧바로 도메인 예외로 변환해 던진다 — 어차피 join 실패는 전체 트랜잭션 롤백이 맞는 동작이다.
        try {
            memberJpaRepository.insertIfAbsent(UuidV7.next(), groupId, userId, role.name());
        } catch (DataIntegrityViolationException e) {
            throw new FinanceGroup.MembershipConflictException("이미 다른 그룹에 소속되어 있습니다. 먼저 탈퇴해 주세요.", e);
        }
    }

    public void updateMemberRole(UUID groupId, UUID userId, FinanceGroup.MemberRole role) {
        memberJpaRepository.updateRole(groupId, userId, role);
    }

    public void softDeleteMembership(UUID groupId, UUID userId) {
        memberJpaRepository.softDeleteByGroupIdAndUserId(groupId, userId, Instant.now(clock));
    }

    // 이 사용자가 한 번이라도 속했던 그룹(이미 떠난 그룹 포함)마다 구조 데이터를 넘겨받을 현재 OWNER(가장 먼저 합류한 OWNER).
    // 활성 OWNER가 없는(사라진) 그룹은 담지 않는다
    public List<GroupHandover> findHandovers(UUID leaverUserId) {
        return memberJpaRepository.findCurrentOwnersOfGroupsJoinedBy(leaverUserId).stream()
                .map(owner -> new GroupHandover(owner.getGroupId(), leaverUserId, owner.getUserId()))
                .toList();
    }

    // 소프트 삭제된 그룹에 남은 이 사용자의 활성 멤버십을 정리한다 — 1인1그룹 유니크(uq_finance_group_members_one_active_group)가
    // 보이지 않는 멤버십에 막혀 새 그룹 생성·초대 수락이 409로 잠기지 않게. 정리할 행이 없으면 아무것도 하지 않는다
    public void releaseMembershipsOfDeletedGroups(UUID userId) {
        memberJpaRepository.releaseMembershipsOfDeletedGroups(userId, Instant.now(clock));
    }

    public void softDelete(UUID groupId) {
        groupJpaRepository.softDeleteById(groupId, Instant.now(clock));
    }

    public FinanceGroupInvitation createInvitation(UUID groupId, UUID invitedBy, String code, Instant expiresAt) {
        FinanceGroupInvitationEntity invitation = new FinanceGroupInvitationEntity();
        invitation.setGroupId(groupId);
        invitation.setInvitedBy(invitedBy);
        invitation.setCode(code);
        invitation.setStatus(FinanceGroupInvitation.Status.PENDING);
        invitation.setExpiresAt(expiresAt);
        return FinanceGroupInvitationEntity.toDomain(invitationJpaRepository.save(invitation));
    }

    public Optional<FinanceGroupInvitation> findInvitationByCode(String code) {
        return invitationJpaRepository.findByCode(code).map(FinanceGroupInvitationEntity::toDomain);
    }

    public FinanceGroupInvitation findInvitationByCodeOrThrow(String code) {
        return findInvitationByCode(code).orElseThrow(
                () -> new NoSuchElementException("초대를 찾을 수 없습니다: " + code));
    }

    // 대기(PENDING) 중이고 now 기준 만료 전인 초대만 status로 바꾼다(조건부 UPDATE) — 바꿨으면 true.
    // 동시에 같은 코드를 수락하면 한 요청만 true를 받는다
    public boolean respondToPendingInvitation(UUID invitationId, FinanceGroupInvitation.Status status, UUID inviteeUserId, Instant now) {
        return invitationJpaRepository.respondToPending(invitationId, status.name(), inviteeUserId, now) == 1;
    }

    // 그룹의 대기 중 초대를 만료시킨다 — invitedBy가 있으면 그 사람이 발급한 것만(발급자 이탈), null이면 그룹 전체(그룹 삭제)
    public void expirePendingInvitations(UUID groupId, @Nullable UUID invitedBy) {
        invitationJpaRepository.expirePending(groupId, invitedBy, Instant.now(clock));
    }

    // before 전에 만료된 초대(상태 무관)와 before 전에 수락·거절된 초대를 하드 삭제한다 — 반환: 지운 건수. 만료 전인 대기 초대는 남긴다.
    // 한 번에 DELETE_CHUNK건씩 나눠 지운다 — 지울 행이 없을 때까지
    public int deleteFinishedInvitations(Instant before) {
        int total = 0;
        int deleted;
        do {
            deleted = invitationJpaRepository.deleteFinished(before, DELETE_CHUNK);
            total += deleted;
        } while (deleted > 0);
        return total;
    }

    // 탈퇴 30일 뒤 — 그 사람이 보내거나 받은 초대 하드 삭제
    public void deleteInvitationsByUserId(UUID userId) {
        invitationJpaRepository.deleteByUserId(userId);
    }
}
