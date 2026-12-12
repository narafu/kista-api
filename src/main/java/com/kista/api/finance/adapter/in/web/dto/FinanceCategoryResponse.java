package com.kista.api.finance.adapter.in.web.dto;

import org.jspecify.annotations.Nullable;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceCategoryNode;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.UUID;

public record FinanceCategoryResponse(
        @Schema(description = "카테고리 고유 ID")
        UUID id,
        @Schema(description = "그룹 ID (시스템 전역 카테고리면 null)")
        @Nullable UUID groupId,
        @Schema(description = "상위 카테고리 ID (L1이면 null)")
        @Nullable UUID parentId,
        @Schema(description = "카테고리 타입", example = "EXPENSE")
        FinanceCategory.Type type,
        @Schema(description = "카테고리명", example = "식비")
        String name,
        @Schema(description = "정렬 순서", example = "10")
        int sortOrder,
        @Schema(description = "시스템 전역 카테고리 여부 (true면 수정·삭제 불가)")
        boolean system,
        @Schema(description = "하위 카테고리 목록 (임의 depth로 재귀 중첩)")
        List<FinanceCategoryResponse> children
) {
    // 트리 목록: 마디의 하위까지 재귀로 옮긴다(조립은 FinanceCategoryNode.treeOf)
    public static FinanceCategoryResponse from(FinanceCategoryNode node) {
        return from(node.category(), node.children().stream().map(FinanceCategoryResponse::from).toList());
    }

    public static FinanceCategoryResponse from(FinanceCategory c, List<FinanceCategoryResponse> children) {
        return new FinanceCategoryResponse(c.id(), c.groupId(), c.parentId(), c.type(), c.name(), c.sortOrder(),
                c.isSystem(), children);
    }
}
