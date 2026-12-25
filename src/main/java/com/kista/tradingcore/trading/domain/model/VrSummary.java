package com.kista.tradingcore.trading.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;

// VR 전략 조회 요약 — StrategyVrDetail + StrategyCycleVrDetail 합산. 이 record가 그대로 응답(TradingCycleResponse.vr)이라 필드를 바꾸면 API가 바뀐다
@NullMarked // 응답으로 그대로 나간다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record VrSummary(
        @Schema(description = "V값 (실력 기준선)")
        BigDecimal value,
        @Schema(description = "밴드 폭 (%)", example = "15.00")
        BigDecimal bandWidth,
        @Schema(description = "리밸런싱 주기 (주 단위)", example = "4")
        int intervalWeeks,
        @Schema(description = "주기당 추가 예수금 (USD, 음수=인출)", example = "0")
        int recurringAmount,
        @Schema(description = "pool 상한 금액 (USD)")
        BigDecimal poolLimit,
        @Schema(description = "현재 pool(예수금, USD) — 최신 포지션 기준, 개장값(initialDeposit)과 다름")
        @Nullable BigDecimal currentPool,
        @Schema(description = "pool 상한 비율(0~1) — 현재 사이클 고정 스냅샷", example = "0.75")
        BigDecimal poolLimitRate,
        @Schema(description = "실력공식 경사 계수 (G) — 현재 사이클 고정 스냅샷", example = "10")
        int gradient,
        @Schema(description = "램프 시작 시점(경과 0주) gradient(G) 값", example = "10")
        int initialGradient,
        @Schema(description = "gradient 램프 시작 전 유예 주수", example = "52")
        int gGraceWeeks,
        @Schema(description = "gradient가 한 단계 상승하는 주기 (주 단위)", example = "26")
        int gStepWeeks,
        @Schema(description = "gradient 램프 상한값", example = "20")
        int gMax,
        @Schema(description = "램프 시작 시점(경과 0주) poolLimitRate 값", example = "0.75")
        BigDecimal initialPoolLimitRate,
        @Schema(description = "poolLimitRate 램프 시작 전 유예 주수", example = "52")
        int pGraceWeeks,
        @Schema(description = "poolLimitRate가 한 단계 하강하는 주기 (주 단위)", example = "26")
        int pStepWeeks,
        @Schema(description = "poolLimitRate 램프 하한값", example = "0.50")
        BigDecimal poolLimitFloor,
        @Schema(description = "다음 리밸런싱(롤오버) 예정일 = 사이클 시작일 + 주기, 그날이 비거래일(KST 일·월, 미국 휴장)이면 그 직전 거래일. 장기 정지 등으로 여러 번 지났으면 가장 최근에 지난 롤오버일이고, 재개하면 그 날짜로 한 번에 교체된다(적립·인출 1회). 이 날 마감 리포트에서 이 날 종가로 평가해 교체된다. 종가가 없으면 다음 매매일에 재시도하므로 교체 전까지 지난 날짜일 수 있다. 종료된 전략·종료 사이클이면 null", example = "2026-12-24")
        @Nullable LocalDate nextRolloverDate,
        @Schema(description = "다음 롤오버(nextRolloverDate) 시점에 적용될 gradient — 램프 재계산 예정값(현재 사이클에 저장된 램프 주수 + nextRolloverDate까지 지난 주기 기준, 휴장으로 앞당겨도 같다). nextRolloverDate가 null이면 null", example = "12")
        @Nullable Integer nextGradient,
        @Schema(description = "다음 롤오버(nextRolloverDate) 시점에 적용될 pool 상한 비율(0~1) — 램프 재계산 예정값(현재 사이클에 저장된 램프 주수 + nextRolloverDate까지 지난 주기 기준, 휴장으로 앞당겨도 같다). nextRolloverDate가 null이면 null", example = "0.65")
        @Nullable BigDecimal nextPoolLimitRate
) {}
