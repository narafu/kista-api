package com.kista.api.finance.domain.model;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

// 수입·소비·저축 카테고리 인덱스 — 거래의 유형·루트 판정용(집계·거래 목록 유형 필터 공용).
// 자산(ASSET) 카테고리와, 조상 사슬이 루트까지 이어지지 않는 고아는 담지 않는다(UI는 루트에서 내려가며 인덱싱).
public record FlowCategoryIndex(Map<UUID, Entry> entries) {

    // 인덱스 항목 — 루트 정보는 추이 byCategory 정렬에 쓴다
    public record Entry(FinanceCategory.Type type, UUID rootId, String rootName, int rootSortOrder, String name) {}

    public FlowCategoryIndex {
        entries = Map.copyOf(entries);
    }

    public static FlowCategoryIndex of(Collection<FinanceCategory> categories) {
        Map<UUID, FinanceCategory> byId = categories.stream().filter(c -> c.type() != FinanceCategory.Type.ASSET)
                .collect(Collectors.toMap(FinanceCategory::id, Function.identity()));
        Map<UUID, Entry> index = new HashMap<>();
        byId.values().forEach(c -> {
            FinanceCategory root = c;
            while (root.parentId() != null && byId.containsKey(root.parentId())) {
                root = byId.get(root.parentId());
            }
            // 조상 사슬이 루트까지 이어지지 않는 고아는 제외
            if (root.parentId() != null) return;
            index.put(c.id(), new Entry(c.type(), root.id(), root.name(), root.sortOrder(), c.name()));
        });
        return new FlowCategoryIndex(index);
    }

    public Set<UUID> ids() {
        return entries.keySet();
    }

    public boolean contains(UUID categoryId) {
        return entries.containsKey(categoryId);
    }

    // 없으면 null
    public Entry get(UUID categoryId) {
        return entries.get(categoryId);
    }

    // 인덱스에 있고 그 유형인가
    public boolean isType(UUID categoryId, FinanceCategory.Type type) {
        Entry entry = entries.get(categoryId);
        return entry != null && entry.type() == type;
    }
}
