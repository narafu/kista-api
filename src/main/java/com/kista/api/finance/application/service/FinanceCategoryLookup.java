package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.FinanceCategoryStore;
import com.kista.api.finance.domain.model.FinanceCategory;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// 집계용 카테고리 조회의 요청 단위 메모 — 선택 가능 카테고리로 시드하고, 기록이 가리키는데 목록 밖인 카테고리
// (삭제된 것, 남의 개인 카테고리를 쓴 예전 그룹 기록)는 조상까지 findByIdOrThrow로 보충한다.
// 자산 집계와 수입·소비·저축 집계가 같은 규칙을 쓴다 — 카테고리를 지워도 그 기록은 루트까지 이어져 합계에 남는다.
final class FinanceCategoryLookup {

    private final FinanceCategoryStore categoryStore;
    private final Map<UUID, FinanceCategory> byId = new LinkedHashMap<>(); // 시드 + 보충, 시드 순서 유지

    FinanceCategoryLookup(FinanceCategoryStore categoryStore, Collection<FinanceCategory> selectable) {
        this.categoryStore = categoryStore;
        selectable.forEach(c -> byId.put(c.id(), c));
    }

    // id의 카테고리 — 없으면 보충해 메모한다
    FinanceCategory get(UUID id) {
        FinanceCategory found = byId.get(id);
        if (found == null) {
            found = categoryStore.findByIdOrThrow(id);
            byId.put(id, found);
        }
        return found;
    }

    // id에서 parentId 사슬을 끝까지 올라간 루트 — 지나는 조상도 함께 보충된다
    FinanceCategory rootOf(UUID id) {
        FinanceCategory root = get(id);
        while (root.parentId() != null) {
            root = get(root.parentId());
        }
        return root;
    }

    // 루트→id 경로(조상 포함, 끝까지) — 지나는 조상도 함께 보충된다
    List<FinanceCategory> pathOf(UUID id) {
        LinkedList<FinanceCategory> path = new LinkedList<>();
        for (FinanceCategory c = get(id); ; c = get(c.parentId())) {
            path.addFirst(c);
            if (c.parentId() == null) {
                return List.copyOf(path);
            }
        }
    }

    // 기록들이 가리키는 카테고리와 그 조상을 모두 보충한 뒤의 전체(시드 + 보충)
    List<FinanceCategory> withAncestorsOf(Collection<UUID> referencedIds) {
        referencedIds.forEach(this::rootOf);
        return List.copyOf(byId.values());
    }
}
