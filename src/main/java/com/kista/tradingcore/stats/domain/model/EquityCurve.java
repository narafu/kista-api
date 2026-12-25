package com.kista.tradingcore.stats.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;

import java.util.List;

// 누적 자산 곡선 — 이 record가 그대로 응답이라 필드를 바꾸면 API가 바뀐다
@Schema(name = "EquityCurveResponse")
@NullMarked // @Nullable이 아닌 컴포넌트는 OpenAPI required
public record EquityCurve(List<EquityPoint> points) {}
