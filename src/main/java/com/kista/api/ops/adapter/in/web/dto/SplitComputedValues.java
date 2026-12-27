package com.kista.api.ops.adapter.in.web.dto;

import com.kista.tradingcore.trading.domain.model.SplitConversion;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// 분할 비율로 계산한 원장 값
public record SplitComputedValues(
        @Schema(description = "계산한 보유 수량 (정수로 내림)")
        BigDecimal holdings,
        @Schema(description = "계산한 평단가 (USD, 보유가 0이면 null)")
        @Nullable BigDecimal avgPrice,
        @Schema(description = "계산한 종가 (USD, 원장에 종가가 없으면 null)")
        @Nullable BigDecimal closingPrice,
        @Schema(description = "내림으로 남은 1주 미만 수량")
        BigDecimal fraction
) {
    static SplitComputedValues from(SplitConversion computed) {
        return new SplitComputedValues(computed.holdings(), computed.avgPrice(), computed.closingPrice(), computed.fraction());
    }
}
