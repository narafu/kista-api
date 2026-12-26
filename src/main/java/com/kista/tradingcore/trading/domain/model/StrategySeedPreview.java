package com.kista.tradingcore.trading.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// 전략 등록/수정 폼의 최소시드·기준가 미리보기 — 도메인 계산 결과가 그대로 응답이라 필드를 바꾸면 API가 바뀐다
// skipReason: 계산 불가 사유 (예: "NO_PRIVACY_BASE" — 기준매매표 미수신). 정상이면 null
@Schema(name = "StrategySeedPreviewResponse")
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record StrategySeedPreview(
        @Schema(description = "거래 종목", example = "SOXL")
        String ticker,
        @Schema(description = "기준가 (계산 불가 시 null)")
        @Nullable BigDecimal basePrice,
        @Schema(description = "최소 필요 투자금 (계산 불가 시 null)")
        @Nullable BigDecimal minSeed,
        @Schema(description = "계산 불가 사유 (정상이면 null)", example = "NO_PRIVACY_BASE")
        @Nullable String skipReason,
        @Schema(description = "가용 예수금(계좌 통화 USD) = 주문 가능 현금(증권사 매수가능금액) − 계좌 전략 원장 예수금 합 (모의계좌·조회 실패면 null). 입력 예수금이 넘으면 경고만 한다")
        @Nullable BigDecimal availableCash
) {}
