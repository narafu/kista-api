package com.kista.api.finance.application.port.output;

import com.kista.api.finance.domain.model.FinanceGroup;
import com.kista.api.finance.domain.model.FinanceGroupInvitation;
import com.kista.api.finance.domain.model.FinanceGroupMember;
import com.kista.api.finance.domain.model.GroupHandover;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

// 그룹 + 멤버 + 초대 3테이블을 한 애그리게이트로 덮는다 (테이블당 포트 1개는 과잉).
public interface FinanceGroupPort {

    // 1인1그룹 불변식이므로 결과는 최대 1개. 무그룹 유저는 empty.
    Optional<UUID> findCurrentGroupId(UUID userId);

    // 무그룹 유저가 초대를 발급하는 시점에 새 그룹을 만든다. 생성자는 OWNER로 별도 addMember 호출 필요.
    UUID createGroup();

    List<FinanceGroup> findByMemberUserId(UUID userId); // 내가 속한 그룹 전체

    Optional<FinanceGroup> findById(UUID id);

    default FinanceGroup findByIdOrThrow(UUID id) {
        return findById(id).orElseThrow(
                () -> new NoSuchElementException("그룹을 찾을 수 없습니다: " + id));
    }

    List<FinanceGroupMember> findActiveMembers(UUID groupId);

    Optional<FinanceGroup.MemberRole> findRole(UUID groupId, UUID userId);

    // 이미 활성 멤버면 아무 일도 하지 않는다(멱등) — 같은 초대 코드가 동시에 두 번 수락되거나
    // 같은 그룹에 대해 두 개의 PENDING 초대가 각각 수락되는 경쟁을 안전하게 흡수한다.
    void addMember(UUID groupId, UUID userId, FinanceGroup.MemberRole role);

    void updateMemberRole(UUID groupId, UUID userId, FinanceGroup.MemberRole role);

    void softDeleteMembership(UUID groupId, UUID userId);

    // 소프트 삭제된 그룹에 남은 이 사용자의 활성 멤버십을 정리한다 — 1인1그룹 유니크(uq_finance_group_members_one_active_group)가
    // 보이지 않는 멤버십에 막혀 새 그룹 생성·초대 수락이 409로 잠기지 않게. 정리할 행이 없으면 아무것도 하지 않는다
    void releaseMembershipsOfDeletedGroups(UUID userId);

    // 이 사용자가 한 번이라도 속했던 그룹(이미 떠난 그룹 포함)마다 구조 데이터를 넘겨받을 현재 OWNER(가장 먼저 합류한 OWNER).
    // 활성 OWNER가 없는(사라진) 그룹은 담지 않는다
    List<GroupHandover> findHandovers(UUID leaverUserId);

    void softDelete(UUID groupId);

    FinanceGroupInvitation createInvitation(UUID groupId, UUID invitedBy, String code, Instant expiresAt);

    Optional<FinanceGroupInvitation> findInvitationByCode(String code);

    default FinanceGroupInvitation findInvitationByCodeOrThrow(String code) {
        return findInvitationByCode(code).orElseThrow(
                () -> new NoSuchElementException("초대를 찾을 수 없습니다: " + code));
    }

    // 대기(PENDING) 중이고 now 기준 만료 전인 초대만 status로 바꾼다(조건부 UPDATE) — 바꿨으면 true.
    // 동시에 같은 코드를 수락하면 한 요청만 true를 받는다
    boolean respondToPendingInvitation(UUID invitationId, FinanceGroupInvitation.Status status, UUID inviteeUserId, Instant now);

    // 그룹의 대기 중 초대를 만료시킨다 — invitedBy가 있으면 그 사람이 발급한 것만(발급자 이탈), null이면 그룹 전체(그룹 삭제)
    void expirePendingInvitations(UUID groupId, @Nullable UUID invitedBy);

    // before 전에 만료된 초대(상태 무관)와 before 전에 수락·거절된 초대를 하드 삭제한다 — 반환: 지운 건수.
    // 만료 전인 대기 초대는 남긴다
    int deleteFinishedInvitations(Instant before);

    void deleteInvitationsByUserId(UUID userId); // 탈퇴 30일 뒤 — 그 사람이 보내거나 받은 초대 하드 삭제
}
