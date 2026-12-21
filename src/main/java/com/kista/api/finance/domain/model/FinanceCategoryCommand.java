package com.kista.api.finance.domain.model;

import java.util.UUID;

// 등록·수정 공용 — parentId/type은 생성 시에만 사용되고 수정 시엔 무시된다(카테고리 계층·타입은 생성 후 불변).
public record FinanceCategoryCommand(
        UUID parentId,
        FinanceCategory.Type type,
        String name,
        int sortOrder
) {
    // 이름 앞뒤 공백 제거 — "식비"와 "식비 "가 같은 부모 아래 이름 유니크를 피하지 못하게(L13). 웹·일괄 등록 등 입력 경로와 무관한 한 곳
    public FinanceCategoryCommand {
        name = name == null ? null : name.strip();
    }
}
