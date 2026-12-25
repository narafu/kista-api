package com.kista.tradingcore.trading.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;

import java.math.BigDecimal;

// 미리보기 시 계좌 실제 보유(판매 가능) 수량 대비 오늘 SELL 경고 — (계좌, 종목) 단위·조회 시점 추정, 매매 판정에는 쓰지 않는다. 다음 주문 응답의 accountHoldingsCheck로 그대로 나간다
@Schema(name = "AccountHoldingsCheckSummary")
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record AccountHoldingsCheckPreview(
        @Schema(description = "증권사 판매 가능 수량 (조회 시점, 미체결 매도 차감 전 보유 수량)")
        BigDecimal availableQuantity,
        @Schema(description = "종목 전체 오늘 SELL 필요 수량 (PLANNED·SUBMITTING·PLACED SELL + 신규 SELL) — 판매 가능 수량이 미체결 매도를 차감하기 전 보유 수량이라 접수 완료(PLACED) SELL도 포함한다. 장중 일부 체결된 PLACED SELL은 주문 수량 전체로 세므로 보수적으로(부족 쪽으로) 표시될 수 있다")
        BigDecimal requiredSellQuantity,
        @Schema(description = "false면 배치 접수 시 증권사가 SELL을 거절할 수 있다")
        boolean sufficient
) {}
