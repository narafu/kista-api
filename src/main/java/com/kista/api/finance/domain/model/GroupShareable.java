package com.kista.api.finance.domain.model;

import java.util.Objects;
import java.util.UUID;

// 그룹 공유(shareToGroup)/해제(unshare) 대상 애그리게이트 공통 계약.
// FinanceAccount/FinanceBudget/FinanceTransaction/AssetSnapshot/FinanceCategory가 구현 —
// application.service.GroupShareSupport·FinanceAccessSupport가 공용 로직에 사용한다.
public interface GroupShareable<T extends GroupShareable<T>> {
    UUID id();
    UUID userId();
    UUID groupId();

    // 접근 거부 문구의 대상 이름(예: "거래내역") — "{이름}에 대한 접근 권한이 없습니다"
    String kindLabel();

    // 입력자(소유자) 본인인가 — 시스템 카테고리처럼 userId가 null이면 누구의 것도 아니다
    default boolean isOwnedBy(UUID requesterUserId) {
        return Objects.equals(userId(), requesterUserId);
    }

    // 쓰기 권한 검사 — 본인 소유(개인이든 그룹이든) 또는 현재 소속 그룹과 같은 group_id면 통과.
    // 접근 불가 시 SecurityException → 컨트롤러에서 403 매핑
    default void verifyWritableIn(FinanceScope scope) {
        boolean sharedInMyGroup = groupId() != null && groupId().equals(scope.groupId());
        if (!isOwnedBy(scope.userId()) && !sharedInMyGroup) {
            throw new SecurityException(kindLabel() + "에 대한 접근 권한이 없습니다");
        }
    }

    // 다른 필드는 그대로 두고 groupId만 교체한 사본을 만든다.
    T withGroupId(UUID groupId);
}
