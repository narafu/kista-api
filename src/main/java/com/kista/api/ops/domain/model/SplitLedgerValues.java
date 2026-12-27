package com.kista.api.ops.domain.model;

import com.kista.tradingcore.trading.domain.model.SplitValues;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// 분할 반영 전후를 비교하는 원장 값 — 응답의 before를 반영 요청의 expectedBefore로 그대로 되돌려 받는다
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다
public record SplitLedgerValues(
        @Schema(description = "보유 수량")
        @NotNull(message = "보유 수량은 필수입니다.") BigDecimal holdings,
        @Schema(description = "평단가 (USD, 보유가 없으면 null)")
        @Nullable BigDecimal avgPrice,
        @Schema(description = "종가 (USD, 기록이 없으면 null)")
        @Nullable BigDecimal closingPrice
) {
    public static SplitLedgerValues from(SplitValues values) {
        return new SplitLedgerValues(values.holdings(), values.avgPrice(), values.closingPrice());
    }

    SplitValues toValues() {
        return new SplitValues(holdings, avgPrice, closingPrice);
    }
}
