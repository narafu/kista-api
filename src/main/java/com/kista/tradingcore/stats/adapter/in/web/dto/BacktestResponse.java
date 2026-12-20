package com.kista.tradingcore.stats.adapter.in.web.dto;

import com.kista.shared.kernel.DcaSkipReason;
import com.kista.tradingcore.stats.domain.backtest.BacktestResult;
import com.kista.tradingcore.stats.domain.backtest.DcaBacktestStats;
import com.kista.tradingcore.stats.domain.backtest.DcaCashFlowMode;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.jspecify.annotations.Nullable;

public record BacktestResponse(
        List<Point> points,
        Summary summary,
        @Schema(description = "두 번째 사이클부터 각 사이클이 시작된 날짜(points의 date와 같은 축, 오름차순). "
                + "첫 사이클 시작일(points[0].date)은 포함하지 않는다. 개수 = summary.cycleCount - 1 "
                + "(cycleCount는 진행 중인 마지막 사이클까지 센다). 사이클 전환이 없으면 빈 배열")
        List<LocalDate> cycleStartDates,
        List<String> warnings,
        @Schema(description = "DCA 백테스트 전용 집계 — DCA 요청(POST /api/backtest/dca)에만 있고 다른 전략은 null")
        @Nullable Dca dca) {

    // 필드명은 EquityCurveResponse.Point와 동일 — 프론트 자산 곡선 차트 재사용
    @Schema(name = "BacktestPoint")
    public record Point(LocalDate date, BigDecimal totalAsset, BigDecimal principal) {}

    @Schema(name = "BacktestSummary")
    public record Summary(BigDecimal finalAsset, BigDecimal totalInvested, BigDecimal totalReturnRate,
                          @Nullable BigDecimal cagr, BigDecimal mdd, int tradeCount, int cycleCount) {}

    @Schema(name = "BacktestDcaStats")
    public record Dca(
            @Schema(description = "적용한 현금 흐름 방식 (meta dcaCashFlowModes)")
            DcaCashFlowMode cashFlowMode,
            @Schema(description = "원금 대비 수익률 = (최종 자산 − 원금) ÷ 원금, 비율(0.15 = +15%). 원금이 0이면 null")
            @Nullable BigDecimal principalReturnRate,
            @Schema(description = "회차마다 입금한 금액 합계 (USD, 시작 예수금 제외). 매수 지정가(기준가 1.05배)만큼 모자란 부족분 충전 포함")
            BigDecimal totalDeposited,
            @Schema(description = "마지막 날 남은 현금 (USD) — 조건 미충족 회차 입금·매도 대금이 쌓인 예수금")
            BigDecimal endingCash,
            @Schema(description = "매수 체결 금액 합계 (USD)")
            BigDecimal totalBuyAmount,
            @Schema(description = "매수 체결 수량 합계")
            int totalBuyQuantity,
            @Schema(description = "평균 매입 단가 (USD) — 매수 체결이 없으면 null")
            @Nullable BigDecimal averageBuyPrice,
            @Schema(description = "판정 건수 — 실행일이 된 규칙 수 누계 (주문 + 건너뜀). 같은 날 규칙 2개면 2")
            int roundCount,
            @Schema(description = "낸 주문 수 (규칙 × 실행일)")
            int orderedCount,
            @Schema(description = "체결된 주문 수")
            int filledCount,
            @Schema(description = "기준가 1.05배 지정가를 넘어 체결되지 않은 주문 수")
            int unfilledCount,
            @Schema(description = "건너뜀 사유별 건수 — 건수 있는 사유만 (reason은 meta dcaSkipReasons)")
            List<Skip> skips,
            @Schema(description = "규칙별 집계 — 요청 규칙 순서")
            List<Rule> rules) {

        @Schema(name = "BacktestDcaSkip")
        public record Skip(DcaSkipReason reason, int count) {}

        @Schema(name = "BacktestDcaRule")
        public record Rule(@Schema(description = "요청 규칙 순번 (1부터)") int ruleNumber,
                           int orderedCount, int filledCount, int skippedCount) {}

        static Dca from(DcaBacktestStats stats) {
            return new Dca(stats.cashFlowMode(), stats.principalReturnRate(), stats.totalDeposited(), stats.endingCash(),
                    stats.totalBuyAmount(), stats.totalBuyQuantity(), stats.averageBuyPrice(),
                    stats.roundCount(), stats.orderedCount(), stats.filledCount(), stats.unfilledCount(),
                    stats.skips().stream().map(s -> new Skip(s.reason(), s.count())).toList(),
                    stats.rules().stream().map(r -> new Rule(r.ruleNumber(), r.orderedCount(), r.filledCount(), r.skippedCount())).toList());
        }
    }

    public static BacktestResponse from(BacktestResult result) {
        List<Point> points = result.points().stream()
                .map(p -> new Point(p.date(), p.totalAsset(), p.principal()))
                .toList();
        var s = result.summary();
        Summary summary = new Summary(s.finalAsset(), s.totalInvested(), s.totalReturnRate(), s.cagr(), s.mdd(),
                s.tradeCount(), s.cycleCount());
        Dca dca = result.dca() == null ? null : Dca.from(result.dca()); // DCA 요청만 채워진다
        return new BacktestResponse(points, summary, result.cycleStartDates(), result.warnings(), dca);
    }
}
