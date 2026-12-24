package com.kista.api.finance.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

// 자산 스냅샷 집계 결과 값 모음 — UI aggregate.ts(calc*)와 같은 값을 서버가 계산해 돌려준다.
@NullMarked // 응답으로 그대로 나간다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public final class AssetSnapshotAggregates {

    private AssetSnapshotAggregates() {}

    // 구성비 기준: L1 카테고리(대출 포함) 또는 자산군(대출 제외)
    public enum Basis { CATEGORY, ASSET_CLASS }

    public record CategoryAmount(UUID categoryId, long amount) {}

    public record AssetClassAmount(AssetClass assetClass, long amount) {}

    @Schema(name = "MonthlySummary")
    public record MonthlyAssetSummary(
            YearMonth month,
            long netWorth,                                  // 총자산 - 총부채
            long totalAssets,                               // 대출 제외 합
            long totalLiabilities,                          // 대출 합
            @Nullable AssetClassAmount largestAssetClass,   // 대출 제외 최대 자산군, 없으면 null
            int recordCount,
            List<CategoryAmount> categoryBreakdown,         // 루트별 — 고정 L1 4개 뒤에 그 밖의 루트(사용자 자산 루트 등), 0 포함
            List<AssetClassAmount> assetClassBreakdown      // 부채 제외, enum 순서, 0원 제외
    ) {}

    // 월 요약 응답 — month·current·previous는 기록이 없으면 null
    @Schema(name = "AssetSummaryResponse")
    public record AssetSummaryResult(
            @Nullable YearMonth month,
            List<YearMonth> availableMonths,                // 내림차순
            @Nullable MonthlyAssetSummary current,
            @Nullable MonthlyAssetSummary previous
    ) {}

    @Schema(name = "AssetTrendPoint")
    public record TrendPoint(
            YearMonth month,
            long netWorth,
            long totalAssets,
            List<CategoryAmount> byCategory,                // categoryBreakdown과 같은 루트 순서(대출 포함)
            List<AssetClassAmount> byAssetClass             // 6개 전부(부채 제외)
    ) {}

    // item은 CATEGORY면 루트 카테고리 id(고정 L1 4개 + 사용자 루트), ASSET_CLASS면 자산군 이름
    @Schema(name = "AssetCompositionEntry")
    public record CompositionEntry(String item, long amount, BigDecimal percent) {}

    @Schema(name = "AssetCompositionColumn")
    public record CompositionColumn(YearMonth month, long total, List<CompositionEntry> entries) {}

    public record MissingAccount(
            @Schema(description = "계좌명 (계좌 없는 자산이면 null)")
            @Nullable String accountName,
            @Schema(description = "계좌 기관 (없으면 null) — 이름이 같은 계좌를 구분하는 표시용")
            @Nullable String accountInstitution,
            @Schema(description = "계좌 소유자 (없으면 null) — 이름이 같은 계좌를 구분하는 표시용")
            @Nullable String accountOwner,
            String categoryName,
            AssetClass assetClass
    ) {}

    public record DateGroup(LocalDate date, long count) {}

    // 월별 기록 점검 응답 — 라벨 조립(계좌 미지정·자산군 라벨)은 UI 몫
    @Schema(name = "AssetCheckResponse")
    public record AssetCheckResult(
            YearMonth month,
            @Nullable YearMonth previousMonth,
            List<UUID> missingCategoryIds,
            List<MissingAccount> missingAccounts,
            List<DateGroup> dateGroups
    ) {}
}
