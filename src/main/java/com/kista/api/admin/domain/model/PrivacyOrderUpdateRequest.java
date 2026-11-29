package com.kista.api.admin.domain.model;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import com.kista.tradingcore.privacy.domain.model.PrivacyOrderUpdateCommand;

import java.math.BigDecimal;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

// 관리자 PRIVACY 주문 명세 수동 보정 — PATCH /api/admin/privacy-trade-bases/{baseId}/orders/{orderId} body (가격·수량만 교체)
@NullMarked // 패키지에 @NullMarked가 없어 타입에 직접 달아 OpenAPI required·nullable 도출을 유지한다
public record PrivacyOrderUpdateRequest(
        @NotNull(message = "주문 가격은 필수입니다.") @Positive(message = "주문 가격은 0보다 커야 합니다.") BigDecimal price,  // 주문 가격
        @Positive(message = "주문 수량은 0보다 커야 합니다.") @Nullable Integer quantity            // 주문 수량 (nullable, 값이 있으면 양수) — BUY 주문의 null 여부는 서버가 대상 주문 방향으로 검증
) {
    // trading-core 서비스 입력으로 변환
    public PrivacyOrderUpdateCommand toCommand() {
        return new PrivacyOrderUpdateCommand(price, quantity);
    }
}
