package com.kista.api.finance.domain.model;

import org.jspecify.annotations.Nullable;

import java.util.UUID;

// 요청자의 장부 범위 — 요청마다 한 번 해석한다(application.service.FinanceAccessSupport.scopeOf).
// groupId null이면 무그룹(개인 장부만). 읽기 범위(findMyScope)와 쓰기·참조 검사가 이 한 값을 기준으로 한다.
public record FinanceScope(UUID userId, @Nullable UUID groupId) {

    // 기록(또는 하위 카테고리)이 참조할 카테고리 검사 — "참조 대상도 같은 장부인가"의 단일 지점.
    // 시스템 카테고리는 어디서나 쓴다. 그 외는 이 범위에서 쓸 수 있는 것이어야 하고(SecurityException → 403),
    // 그룹 기록(recordGroupId 있음)은 그 그룹 카테고리만 쓴다(IllegalArgumentException → 400) — 누군가의 개인
    // 카테고리를 붙인 그룹 기록은 그 사람 화면에서만 합계에 잡혀 그룹원마다 합계가 달라진다.
    public void verifyReferable(FinanceCategory category, @Nullable UUID recordGroupId) {
        if (category.isSystem()) {
            return;
        }
        category.verifyWritableIn(this);
        if (recordGroupId != null && !recordGroupId.equals(category.groupId())) {
            throw new IllegalArgumentException("그룹 기록에는 시스템 카테고리나 그 그룹의 카테고리만 쓸 수 있습니다.");
        }
    }

    // 자산 기록이 연결할 계좌 검사 — 이 범위에서 쓸 수 있는 계좌여야 하고(403), 그룹 기록은 그 그룹 계좌나
    // 요청자 본인의 개인 계좌만 연결한다(400). 남의 계좌를 연결하면 그 계좌 정보가 보이고 주인이 계좌를 지우지 못한다.
    // 예외: 이어 등록은 그 그룹의 기록에 이미 연결된 그룹원 계좌면 이 검사를 건너뛴다(AssetSnapshotService.linkedInGroup)
    public void verifyReferable(FinanceAccount account, @Nullable UUID recordGroupId) {
        account.verifyWritableIn(this);
        boolean ownPersonal = account.groupId() == null && account.isOwnedBy(userId);
        if (recordGroupId != null && !recordGroupId.equals(account.groupId()) && !ownPersonal) {
            throw new IllegalArgumentException("그룹 기록에는 그 그룹의 계좌나 본인 계좌만 연결할 수 있습니다.");
        }
    }
}
