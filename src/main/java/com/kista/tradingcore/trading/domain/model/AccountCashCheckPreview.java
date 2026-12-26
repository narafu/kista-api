package com.kista.tradingcore.trading.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;

import java.math.BigDecimal;

// 미리보기 시 계좌 실제 주문가능 USD 대비 오늘 BUY 경고 — 계좌 단위·조회 시점 추정, 매매 판정에는 쓰지 않는다. 다음 주문 응답의 accountCashCheck로 그대로 나간다
@Schema(name = "AccountCashCheckSummary")
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record AccountCashCheckPreview(
        @Schema(description = "증권사 USD 주문가능금액 (조회 시점, 접수 완료 주문은 증권사가 차감)")
        BigDecimal availableUsd,
        @Schema(description = "계좌 전체 오늘 BUY 필요 금액 (PLANNED·SUBMITTING BUY + 전략별 원장 반영 후 신규 BUY, USD) — SUBMITTING은 증권사 차감 여부가 불확실해 보수적으로 포함")
        BigDecimal requiredBuyUsd,
        @Schema(description = "requiredBuyUsd 중 INFINITE 보정 주문(LOC 1주) 지정가 합계 — 보정 제외 금액은 requiredBuyUsd − correctionBuyUsd. 접수 시에는 지정가 전체가 주문가능금액에서 묶이지만 실제 체결은 전략별 단위금액 안에서 끝난다. 보정 주문이 없으면 0")
        BigDecimal correctionBuyUsd,
        @Schema(description = "false면 배치 접수 시 증권사가 BUY를 거절할 수 있다")
        boolean sufficient
) {}
