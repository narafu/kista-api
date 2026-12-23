package com.kista.api.finance.adapter.in.web.dto;

import org.jspecify.annotations.Nullable;
import com.kista.api.finance.domain.model.AssetClass;
import com.kista.api.finance.domain.model.AssetSnapshotCommand;
import com.kista.api.finance.domain.model.Market;
import io.swagger.v3.oas.annotations.media.Schema;
import com.kista.api.finance.domain.model.FinanceAmount;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.UUID;

// 등록·수정 공용
public record AssetSnapshotRequest(
        @Schema(description = "카테고리 ID (type=ASSET)")
        @NotNull(message = "카테고리는 필수입니다.") UUID categoryId,
        @Schema(description = "계좌 ID (선택 — 전세임차보증금 등 계좌 없는 자산은 null)")
        @Nullable UUID accountId,
        @Schema(description = "기준 날짜 (1900-01-01 ~ 2100-12-31)", example = "2026-08-01")
        @NotNull(message = "기준 날짜는 필수입니다.") @LedgerDate LocalDate entryDate,
        @Schema(description = "자산군", example = "EQUITY")
        @NotNull(message = "자산군은 필수입니다.") AssetClass assetClass,
        @Schema(description = "시장", example = "GLOBAL")
        @NotNull(message = "시장은 필수입니다.") Market market,
        @Schema(description = "운용전략 (자유 입력, 선택, 50자 이내 — 실제 자동매매 전략과 무관한 개인 메모)", example = "VR")
        @Size(max = 50, message = "운용전략은 50자 이내여야 합니다.") @Nullable String strategy,
        @Schema(description = "메모 (선택, 255자 이내)")
        @Size(max = 255, message = "메모는 255자 이내여야 합니다.") @Nullable String memo,
        @Schema(description = "금액 (원화 정수, 0 이상 1조 미만)", example = "1000000")
        @PositiveOrZero(message = "금액은 0 이상이어야 합니다.") @Max(value = FinanceAmount.MAX, message = "금액은 1조 원 미만이어야 합니다.") long amount
) {
    public AssetSnapshotCommand toCommand() {
        return new AssetSnapshotCommand(categoryId, accountId, entryDate, assetClass, market, strategy, memo, amount);
    }
}
