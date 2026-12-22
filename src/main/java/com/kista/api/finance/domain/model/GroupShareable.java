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

    // 기록이 요청자의 현재 장부에 속하는가 — 개인 기록(groupId null)은 소유자 본인, 그룹 기록은 지금 그 그룹 멤버.
    // 읽기 범위(findMyScope: 내 개인 기록 ∪ 현재 그룹 기록)와 같은 규칙이라, 그룹을 떠난 입력자는 그 그룹 기록을
    // 볼 수도 쓸 수도 없다(그룹 기록은 그룹에 남는다).
    default boolean isInLedgerOf(FinanceScope scope) {
        return groupId() == null ? isOwnedBy(scope.userId()) : groupId().equals(scope.groupId());
    }

    // 쓰기(수정·삭제·복구·공유 전환·해제)와 참조 권한 검사 — 기록이 속한 장부가 요청자의 현재 장부여야 한다.
    // 접근 불가 시 SecurityException → 컨트롤러에서 403 매핑
    default void verifyWritableIn(FinanceScope scope) {
        if (!isInLedgerOf(scope)) {
            throw new SecurityException(kindLabel() + "에 대한 접근 권한이 없습니다");
        }
    }

    // 다른 필드는 그대로 두고 groupId만 교체한 사본을 만든다.
    T withGroupId(UUID groupId);
}
