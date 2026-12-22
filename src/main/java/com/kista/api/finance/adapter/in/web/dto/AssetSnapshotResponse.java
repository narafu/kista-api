package com.kista.api.finance.adapter.in.web.dto;

import com.kista.api.finance.domain.model.AssetClass;
import com.kista.api.finance.domain.model.AssetSnapshot;
import com.kista.api.finance.domain.model.AssetSnapshotView;
import com.kista.api.finance.domain.model.Market;
import org.jspecify.annotations.Nullable;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.LocalDate;
import java.util.UUID;

// categoryName/accountName/accountInstitution/accountOwner/rootCategoryId는 UI가 카테고리·계좌 목록을 재조회하지 않고 이름 표시·순자산/총부채
// 판정(rootCategoryId == FinanceCategory.SYSTEM_LOAN_ID)을 할 수 있도록 서비스가 보강한 AssetSnapshotView에서 채운다.
public record AssetSnapshotResponse(
        @Schema(description = "자산 기록 고유 ID")
        UUID id,
        @Schema(description = "그룹 ID (없으면 개인 소유)")
        @Nullable UUID groupId,
        @Schema(description = "카테고리 ID")
        UUID categoryId,
        @Schema(description = "최상위(L1) 카테고리 ID — 대출이면 순자산 계산 시 부채로 취급")
        UUID rootCategoryId,
        @Schema(description = "카테고리명")
        String categoryName,
        @Schema(description = "계좌 ID (없으면 null)")
        @Nullable UUID accountId,
        @Schema(description = "계좌명 (없으면 null)")
        @Nullable String accountName,
        @Schema(description = "계좌 기관 (계좌가 없거나 기관 미입력이면 null)")
        @Nullable String accountInstitution,
        @Schema(description = "계좌 소유자 (계좌가 없거나 소유자 미입력이면 null)")
        @Nullable String accountOwner,
        @Schema(description = "기준 날짜", example = "2026-08-01")
        LocalDate entryDate,
        @Schema(description = "자산군", example = "EQUITY")
        AssetClass assetClass,
        @Schema(description = "시장", example = "GLOBAL")
        Market market,
        @Schema(description = "운용전략", example = "VR")
        @Nullable String strategy,
        @Schema(description = "메모")
        @Nullable String memo,
        @Schema(description = "금액 (원화 정수)", example = "1000000")
        long amount
) {
    public static AssetSnapshotResponse from(AssetSnapshotView view) {
        AssetSnapshot s = view.snapshot();
        return new AssetSnapshotResponse(s.id(), s.groupId(), s.categoryId(), view.rootCategoryId(), view.categoryName(),
                s.accountId(), view.accountName(), view.accountInstitution(), view.accountOwner(), s.entryDate(),
                s.assetClass(), s.market(), s.strategy(), s.memo(), s.amount());
    }
}
