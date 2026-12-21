package com.kista.api.finance.domain.model;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;

// 자산 기록 + 표시용 보강(카테고리 경로·계좌) — 목록·내보내기·쓰기 응답·일괄 등록 미리보기가 같은 보강을 쓴다(D3).
// categoryPath는 루트→자신(삭제된 카테고리 포함, 끝까지 거슬러 올라간 사슬), account는 삭제된 계좌도 이름을 보인다.
public record AssetSnapshotView(
        AssetSnapshot snapshot,
        List<FinanceCategory> categoryPath, // 루트→자신, 비어 있지 않다
        @Nullable FinanceAccount account    // 계좌 없는 자산이면 null — 그룹 기록이 다른 멤버 계좌를 가리켜도 채운다
) {
    public AssetSnapshotView {
        categoryPath = List.copyOf(categoryPath);
    }

    public FinanceCategory category() {
        return categoryPath.getLast();
    }

    public FinanceCategory root() {
        return categoryPath.getFirst();
    }

    public UUID rootCategoryId() {
        return root().id();
    }

    public String categoryName() {
        return category().name();
    }

    public @Nullable String accountName() {
        return account == null ? null : account.name();
    }

    public @Nullable String accountInstitution() {
        return account == null ? null : account.institution();
    }

    public @Nullable String accountOwner() {
        return account == null ? null : account.owner();
    }
}
