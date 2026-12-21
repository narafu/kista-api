package com.kista.api.finance.domain.model;

import org.jspecify.annotations.Nullable;

import java.util.UUID;

// 요청자의 장부 범위 — 요청마다 한 번 해석한다(application.service.FinanceAccessSupport.scopeOf).
// groupId null이면 무그룹(개인 장부만). 읽기 범위(findMyScope)와 쓰기·참조 검사가 이 한 값을 기준으로 한다.
public record FinanceScope(UUID userId, @Nullable UUID groupId) {

    // 기록이 참조할 카테고리 검사 — 시스템 카테고리는 누구나, 그 외는 이 범위에서 쓸 수 있는 것만
    public void verifyReferable(FinanceCategory category) {
        if (!category.isSystem()) {
            category.verifyWritableIn(this);
        }
    }
}
