package com.kista.tradingcore.stats.domain.backtest;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// 백테스트 성과 요약 — 수익률 지표는 적립·인출을 뺀 시간가중수익률(TWR, 벤치마크와 같은 정의)
@Schema(name = "BacktestSummary")
@NullMarked // @Nullable이 아닌 컴포넌트는 OpenAPI required
public record BacktestSummary(
        BigDecimal finalAsset,      // 마지막 포인트 총자산
        BigDecimal totalInvested,   // 마지막 포인트 원금(시드 + 시작 보유분 평가금 + 적립/인출 누계) — 정보성 필드, 수익률 계산 미관여
        BigDecimal totalReturnRate, // 누적수익률(TWR) (0.15 = +15%)
        @Nullable BigDecimal cagr,  // 연환산수익률 — 구간이 365일 미만이면 null(짧은 구간 연환산 과대 방지)
        BigDecimal mdd,             // 최대낙폭(투자지수 기준) (-0.30 = -30%)
        int tradeCount,             // 체결 건수 누계
        int cycleCount              // 진행된 사이클 수
) {}
