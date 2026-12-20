package com.kista.tradingcore.stats.application.service;

import com.kista.tradingcore.stats.domain.backtest.BacktestEngine;
import com.kista.tradingcore.stats.domain.backtest.BacktestPoint;
import com.kista.tradingcore.stats.domain.backtest.BacktestSummary;
import com.kista.tradingcore.stats.domain.model.ReturnMetrics;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

// 백테스트 성과 요약 공용 계산 — BacktestService(시드 전략)·DcaBacktestService(DCA)가 같은 정의를 쓴다
final class BacktestSummaries {

    static final String COST_WARNING =
            "수수료·세금·환전 비용과 배당금은 반영하지 않아 실제 수익보다 높거나 낮게 보일 수 있습니다.";
    private static final int MIN_CAGR_DAYS = 365; // 이보다 짧은 구간은 연환산하면 과대·과소 표시되므로 CAGR을 내지 않는다
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100); // 투자지수 기준값

    private BacktestSummaries() {}

    // 종료일 클램프 안내 — 요청 종료일의 일봉이 아직 확정되지 않아 마지막 확정 일봉까지만 계산했다
    static String endDateClampWarning(LocalDate requestedTo, LocalDate lastCandle) {
        return "종료일 " + requestedTo + "의 일봉은 아직 확정되지 않아 " + lastCandle + "까지 계산했습니다.";
    }

    // 수익률 지표는 적립·인출을 뺀 시간가중수익률(TWR) — 벤치마크 화면(InvestmentIndexCalculator)과 같은 정의
    static BacktestSummary summarize(BacktestEngine.Output output) {
        List<BacktestPoint> points = output.points();
        if (points.isEmpty()) throw new IllegalStateException("백테스트 구간에 시뮬레이션 가능한 거래일이 없습니다.");
        List<BigDecimal> indices = investmentIndices(points);

        BigDecimal lastIndex = indices.getLast(); // 100 기준 지수
        BigDecimal mdd = ReturnMetrics.maxDrawdown(indices);

        long days = ChronoUnit.DAYS.between(points.getFirst().date(), points.getLast().date());
        BigDecimal cagr = days < MIN_CAGR_DAYS ? null : ReturnMetrics.annualizedReturn(lastIndex, 365.0 / days);

        return new BacktestSummary(points.getLast().totalAsset(), points.getLast().principal(),
                ReturnMetrics.cumulativeReturn(lastIndex), cagr, mdd,
                output.tradeCount(), output.cycleCount());
    }

    // 100 기준 투자지수(연쇄 시간가중) — 하루 수익률 = 자산(D+1) ÷ (자산(D) + 흐름)을 이어 곱한다. 흐름이 없으면 끝 ÷ 첫과 같다
    // 엔진은 롤오버·회차 날 D 포인트를 기록한 뒤 적립·인출·입금을 반영하므로 흐름(principal 증감)은 D+1 포인트에서 처음 보인다
    // (InvestmentIndexCalculator의 장 마감 흐름 규칙). 흐름 직후 자산이 0 이하인 날은 수익률을 정의할 수 없어 지수를 그대로 둔다
    // — 그래서 시드 0에서 입금으로 시작하는 DCA도, 자산 0 뒤 적립도 지수가 튀지 않는다
    static List<BigDecimal> investmentIndices(List<BacktestPoint> points) {
        List<BigDecimal> indices = new ArrayList<>();
        BigDecimal index = HUNDRED; // 반올림 전 누적 지수
        for (int i = 0; i < points.size(); i++) {
            if (i > 0) {
                BacktestPoint previous = points.get(i - 1);
                BacktestPoint point = points.get(i);
                BigDecimal postFlowAsset = previous.totalAsset().add(point.principal().subtract(previous.principal()));
                if (postFlowAsset.signum() > 0) {
                    index = index.multiply(point.totalAsset()).divide(postFlowAsset, MathContext.DECIMAL128);
                }
            }
            indices.add(ReturnMetrics.normalize(index, HUNDRED));
        }
        return indices;
    }
}
