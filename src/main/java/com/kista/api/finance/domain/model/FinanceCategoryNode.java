package com.kista.api.finance.domain.model;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

// 카테고리 트리 한 마디 — 사용자 목록(FinanceCategoryController)과 시스템 목록(AdminFinanceCategoryController)이
// 같은 조립을 쓴다(13 U6: 트리 조립 한 곳).
public record FinanceCategoryNode(FinanceCategory category, List<FinanceCategoryNode> children) {

    // 평면 목록을 parentId로 엮어 임의 depth 트리로 만든다. 루트(parentId null)와 형제 순서는 입력 순서를 따르고,
    // 부모가 목록에 없는 항목은 어느 트리에도 붙지 않는다.
    public static List<FinanceCategoryNode> treeOf(List<FinanceCategory> flat) {
        Map<UUID, List<FinanceCategory>> byParent = flat.stream()
                .filter(c -> c.parentId() != null)
                .collect(Collectors.groupingBy(FinanceCategory::parentId));
        return flat.stream()
                .filter(c -> c.parentId() == null)
                .map(root -> nodeOf(root, byParent))
                .toList();
    }

    private static FinanceCategoryNode nodeOf(FinanceCategory category, Map<UUID, List<FinanceCategory>> byParent) {
        List<FinanceCategoryNode> children = byParent.getOrDefault(category.id(), List.of()).stream()
                .map(child -> nodeOf(child, byParent))
                .toList();
        return new FinanceCategoryNode(category, children);
    }
}
