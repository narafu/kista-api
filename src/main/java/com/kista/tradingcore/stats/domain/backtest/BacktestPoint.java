package com.kista.tradingcore.stats.domain.backtest;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;

import java.math.BigDecimal;
import java.time.LocalDate;

// 백테스트 일별 자산 곡선 한 점 — 필드명은 EquityPoint와 동일하게 유지(프론트 차트 컴포넌트 재사용)
@Schema(name = "BacktestPoint")
@NullMarked // @Nullable이 아닌 컴포넌트는 OpenAPI required
public record BacktestPoint(
        LocalDate date,        // 거래일
        BigDecimal totalAsset, // 총자산 = 예수금 + 보유분 종가 평가액
        BigDecimal principal   // 원금 = 시드 + 실제 반영된 적립/인출 누계
) {}
