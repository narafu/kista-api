package com.kista.tradingcore.stats.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;

import java.math.BigDecimal;
import java.time.LocalDate;

// 일별 전략 운용 자산 스냅샷 합산 (KST 거래일 기준)
@Schema(name = "EquityCurvePoint")
@NullMarked // @Nullable이 아닌 컴포넌트는 OpenAPI required
public record EquityPoint(LocalDate date, BigDecimal totalAsset, BigDecimal principal) {}
