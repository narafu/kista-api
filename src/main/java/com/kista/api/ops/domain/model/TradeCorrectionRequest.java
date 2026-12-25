package com.kista.api.ops.domain.model;

import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.ManualTradeCorrectionCommand;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

// 관리자 수동 체결 보정 요청 본문 (fills 배열 순서대로 반영)
@Schema(name = "AdminManualTradeCorrectionRequest")
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record TradeCorrectionRequest(
        @Schema(description = "대상 사용자 ID")
        @NotNull(message = "대상 사용자는 필수입니다.") UUID userId,
        @Schema(description = "대상 계좌 ID")
        @NotNull(message = "대상 계좌는 필수입니다.") UUID accountId,
        @Schema(description = "대상 전략 ID")
        @NotNull(message = "대상 전략은 필수입니다.") UUID strategyId,
        @Schema(description = "반영할 체결 명세 목록 (배열 순서대로 반영)")
        @NotEmpty(message = "체결 내역을 하나 이상 입력해야 합니다.") List<@Valid Fill> fills
) {
    // 개별 체결 명세
    @Schema(name = "FillRequest")
    public record Fill(
            @Schema(description = "체결 거래일 (KST)")
            @NotNull(message = "체결 거래일은 필수입니다.") LocalDate tradeDate,
            @Schema(description = "매매 방향", example = "BUY")
            @NotNull(message = "매매 방향은 필수입니다.") OrderDirection direction,
            @Schema(description = "체결 수량 (정수)")
            @NotNull(message = "체결 수량은 필수입니다.") @Positive(message = "체결 수량은 0보다 커야 합니다.") BigDecimal quantity,
            @Schema(description = "체결 가격")
            @NotNull(message = "체결 가격은 필수입니다.") @Positive(message = "체결 가격은 0보다 커야 합니다.") BigDecimal price,
            @Schema(description = "브로커 측 원본 주문 ID (선택)")
            @Nullable String externalOrderId,
            @Schema(description = "메모 (선택)")
            @Nullable String memo
    ) {}

    // trading-core 서비스 입력으로 변환
    public ManualTradeCorrectionCommand toCommand() {
        return new ManualTradeCorrectionCommand(userId, accountId, strategyId,
                fills.stream()
                        .map(f -> new ManualTradeCorrectionCommand.Fill(f.tradeDate(), f.direction(), f.quantity(),
                                f.price(), f.externalOrderId(), f.memo()))
                        .toList());
    }
}
