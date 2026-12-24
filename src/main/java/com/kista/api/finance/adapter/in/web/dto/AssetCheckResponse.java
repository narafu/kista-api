package com.kista.api.finance.adapter.in.web.dto;

import com.kista.api.finance.domain.model.AssetClass;
import com.kista.api.finance.domain.model.AssetSnapshotAggregates;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

// 월별 기록 점검 응답 — 라벨 조립(계좌 미지정·자산군 라벨)은 UI 몫
public record AssetCheckResponse(
        YearMonth month,
        @Nullable YearMonth previousMonth,
        List<UUID> missingCategoryIds,
        List<MissingAccount> missingAccounts,
        List<DateGroup> dateGroups
) {
    public static AssetCheckResponse from(AssetSnapshotAggregates.AssetCheckResult r) {
        return new AssetCheckResponse(r.month(), r.previousMonth(), r.missingCategoryIds(),
                r.missingAccounts().stream().map(a -> new MissingAccount(a.accountName(), a.accountInstitution(), a.accountOwner(),
                        a.categoryName(), a.assetClass())).toList(),
                r.dateGroups().stream().map(d -> new DateGroup(d.date(), d.count())).toList());
    }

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
}
