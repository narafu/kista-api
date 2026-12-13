package com.kista.api.finance.application.service;

import com.kista.api.finance.domain.model.FinanceGroup;
import com.kista.api.finance.domain.model.GroupShareable;
import lombok.extern.slf4j.Slf4j;

import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;

// shareToGroup/unshare 공용 로직(13 U6: 공유 전환 한 곳) — FinanceAccount/FinanceBudget/FinanceTransaction/
// AssetSnapshot/FinanceCategory 5개 서비스가 재사용한다. 그룹 필수 검증(requireCurrentGroup/requireGroupIfSharing)은
// BulkFinanceRegisterService도 재사용.
@Slf4j
final class GroupShareSupport {

    private GroupShareSupport() {
    }

    // "소속된 그룹이 없습니다" 메시지의 단일 소유자 — 그룹 필수 검증이 필요한 모든 호출부가 이 메서드를 거친다.
    static UUID requireCurrentGroup(Optional<UUID> currentGroupId) {
        return currentGroupId.orElseThrow(() -> new IllegalStateException("소속된 그룹이 없습니다."));
    }

    // shareToGroup=true로 신규 생성할 때만 그룹이 필수 — false면 개인 소유라 그룹 없어도 무방.
    static void requireGroupIfSharing(boolean shareToGroup, UUID currentGroupId) {
        if (shareToGroup) {
            requireCurrentGroup(Optional.ofNullable(currentGroupId));
        }
    }

    // 공유 전환 공용 흐름: 소유자 검증 → 그룹 필수 → 멱등 판정 → withGroupId → 저장 → 로그.
    // 서비스는 자기 가드(마감월·시스템 카테고리)를 먼저 부르고, 저장 방법(persist)만 넘긴다.
    // 이미 같은 그룹에 공유된 상태면 저장 없이 existing을 그대로 돌려준다(멱등).
    static <T extends GroupShareable<T>> T share(T existing, UUID userId, UUID currentGroupId,
                                                 String notOwnerMessage, String label, UnaryOperator<T> persist) {
        if (!existing.userId().equals(userId)) {
            throw new SecurityException(notOwnerMessage);
        }
        UUID groupId = requireCurrentGroup(Optional.ofNullable(currentGroupId));
        if (groupId.equals(existing.groupId())) {
            return existing; // 이미 같은 그룹에 공유된 상태
        }
        if (existing.groupId() != null) {
            throw new FinanceGroup.MembershipConflictException("이미 다른 그룹에 공유된 항목입니다.");
        }
        T saved = persist.apply(existing.withGroupId(groupId));
        log.info("[userId={}] {} 그룹 공유 전환: id={}, groupId={}", userId, label, existing.id(), saved.groupId());
        return saved;
    }

    // 공유 해제 공용 흐름 — 그룹 멤버 누구나 가능(소유자 한정 아님): verifyAccessibleBy가 owned/sharedInMyGroup 둘 다 허용.
    // 이미 개인 소유면 저장 없이 existing을 그대로 돌려준다(멱등).
    static <T extends GroupShareable<T>> T unshare(T existing, UUID userId, UUID currentGroupId,
                                                   String label, UnaryOperator<T> persist) {
        existing.verifyAccessibleBy(userId, currentGroupId);
        if (existing.groupId() == null) {
            return existing;
        }
        T saved = persist.apply(existing.withGroupId(null));
        log.info("[userId={}] {} 그룹 공유 해제: id={}", userId, label, existing.id());
        return saved;
    }
}
