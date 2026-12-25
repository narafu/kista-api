package com.kista.api.finance.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;

// 일괄 등록 미리보기 — 소스월의 자산·수입·소비·저축을 카테고리 계층 그룹 트리로 묶은 결과(응답 겸용 — UI 상태값 included는 내려주지 않는다)
@NullMarked
@Schema(name = "BulkRegisterPreviewResponse")
public record BulkRegisterPreview(
        List<GroupNode> asset,
        List<GroupNode> income,
        List<GroupNode> expense,
        List<GroupNode> saving,
        @Schema(description = "미리보기에 넣지 못한 거래 수 — 카테고리가 삭제됐거나 공유가 해제돼 새 기록에 쓸 수 없다. 0보다 크면 화면이 알려야 한다")
        int excludedTransactionCount
) {
    // 카테고리 경로 한 단계 — sortOrder는 각 카테고리 자신의 관리자 정렬순서
    public record PathSegment(UUID id, String name, int sortOrder) {}

    // 미리보기 한 행 — id는 소스월 원본(스냅샷/거래) id. 자산 전용 필드는 거래 행에서 null
    public record Item(
            UUID id,
            @Schema(description = "원본 기록의 그룹 ID (개인 기록이면 null) — shareToGroup=true로 확정하면 개인 기록도 그룹 소유로 등록되니 화면이 구분해 보여야 한다")
            @Nullable UUID groupId,
            UUID categoryId,
            String categoryName,            // 리프(자신) 카테고리명
            List<PathSegment> categoryPath, // 루트→자신 전체 경로
            @Nullable String memo,
            long amount,
            @Nullable AssetClass assetClass,
            @Nullable Market market,
            @Nullable String strategy,
            @Nullable UUID accountId,
            @Nullable String accountName,
            @Nullable String accountInstitution,
            @Nullable String accountOwner
    ) {}

    // 카테고리 경로 기준 그룹 노드 — 항목은 마지막 세그먼트 노드의 items에 담긴다
    @Schema(name = "Node")
    public record GroupNode(UUID id, String name, int sortOrder, List<Item> items, List<GroupNode> children) {}
}
