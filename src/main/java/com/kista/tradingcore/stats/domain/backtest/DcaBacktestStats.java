package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.kernel.DcaSkipReason;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.util.List;

// DCA 백테스트 전용 집계 — 회차·체결·건너뜀과 원금 대비 수익률
@Schema(name = "BacktestDcaStats")
@NullMarked // @Nullable이 아닌 컴포넌트는 OpenAPI required
public record DcaBacktestStats(
        @Schema(description = "적용한 현금 흐름 방식 (meta dcaCashFlowModes)")
        DcaCashFlowMode cashFlowMode,             // 적용한 현금 흐름 방식
        @Schema(description = "원금 대비 수익률 = (최종 자산 − 원금) ÷ 원금, 비율(0.15 = +15%). 원금이 0이면 null")
        @Nullable BigDecimal principalReturnRate, // 원금 대비 수익률 = (최종 자산 − 원금) ÷ 원금 (0.15 = +15%), 원금 0이면 null
        @Schema(description = "회차마다 입금한 금액 합계 (USD, 시작 예수금 제외). 계획 수량 × 기준가에 모자란 부족분 충전 포함")
        BigDecimal totalDeposited,                // 회차마다 입금한 금액 합계 (시작 예수금 제외, 부족분 충전 포함)
        @Schema(description = "마지막 날 남은 현금 (USD) — 조건 미충족 회차 입금·매도 대금이 쌓인 예수금")
        BigDecimal endingCash,                    // 마지막 날 남은 예수금 — 조건 미충족 회차 입금·매도 대금이 쌓인 현금
        @Schema(description = "매수 체결 금액 합계 (USD)")
        BigDecimal totalBuyAmount,                // 매수 체결 금액 합계
        @Schema(description = "매수 체결 수량 합계")
        int totalBuyQuantity,                     // 매수 체결 수량 합계
        @Schema(description = "평균 매입 단가 (USD) — 매수 체결이 없으면 null")
        @Nullable BigDecimal averageBuyPrice,     // 평균 매입 단가 = 매수 금액 ÷ 매수 수량, 매수 없으면 null
        @Schema(description = "판정 건수 — 실행일이 된 규칙 수 누계 (주문 + 건너뜀). 같은 날 규칙 2개면 2")
        int roundCount,                           // 판정 건수 = 실행일이 된 규칙 수 누계 (주문 + 건너뜀)
        @Schema(description = "낸 주문 수 (규칙 × 실행일)")
        int orderedCount,                         // 낸 주문 수
        @Schema(description = "체결된 주문 수")
        int filledCount,                          // 체결된 주문 수
        @Schema(description = "체결 가격이 지정가(기준가 1.05배, 예수금이 모자라면 낮춘 값)를 넘어 체결되지 않은 주문 수")
        int unfilledCount,                        // 체결 가격이 지정가를 넘어 체결되지 않은 주문 수(매수)
        @Schema(description = "건너뜀 사유별 건수 — 건수 있는 사유만 (reason은 meta dcaSkipReasons)")
        List<SkipCount> skips,                    // 건너뜀 사유별 건수 (건수 있는 사유만)
        @Schema(description = "규칙별 집계 — 요청 규칙 순서")
        List<RuleStats> rules                     // 규칙별 집계 (입력 순서)
) {
    public DcaBacktestStats {
        skips = List.copyOf(skips);
        rules = List.copyOf(rules);
    }

    // 건너뜀 사유 1건
    @Schema(name = "BacktestDcaSkip")
    public record SkipCount(DcaSkipReason reason, int count) {}

    // 규칙 1개 집계 — ruleNumber는 요청 규칙 순번(1부터)
    @Schema(name = "BacktestDcaRule")
    public record RuleStats(@Schema(description = "요청 규칙 순번 (1부터)") int ruleNumber, int orderedCount, int filledCount, int skippedCount) {}
}
