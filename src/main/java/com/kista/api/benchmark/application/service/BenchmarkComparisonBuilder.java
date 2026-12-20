package com.kista.api.benchmark.application.service;

import com.kista.api.benchmark.domain.model.BenchmarkScope;
import com.kista.api.benchmark.domain.model.BenchmarkComparison;
import com.kista.api.benchmark.domain.model.BenchmarkEmptyReason;
import com.kista.api.benchmark.domain.model.BenchmarkPoint;
import com.kista.api.benchmark.domain.model.InvestmentPoint;
import com.kista.api.benchmark.domain.model.PerformanceComparisonSummary;
import com.kista.api.benchmark.domain.model.StrategyRef;

import com.kista.shared.kernel.Currency;

import static com.kista.tradingcore.stats.domain.model.ReturnMetrics.annualizedReturnOverDays;
import static com.kista.tradingcore.stats.domain.model.ReturnMetrics.cumulativeReturn;
import static com.kista.tradingcore.stats.domain.model.ReturnMetrics.maxDrawdown;
import static com.kista.tradingcore.stats.domain.model.ReturnMetrics.normalize;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Function;
import java.util.stream.Collectors;

final class BenchmarkComparisonBuilder {

    private static final int SCALE = 10;
    private static final RoundingMode HALF_UP = RoundingMode.HALF_UP;

    BenchmarkComparison build(
            BenchmarkScope scope,
            StrategyRef strategy,
            Currency investmentCurrency,
            BenchmarkComparison.Benchmark benchmark,
            List<InvestmentPoint> investmentPoints,
            Map<LocalDate, BigDecimal> benchmarkPrices) {
        return build(scope, strategy, investmentCurrency, benchmark, !investmentPoints.isEmpty(), investmentPoints, benchmarkPrices);
    }

    // hasInvestmentData: 원본 투자 시리즈에 포인트가 있었는지. 아파트는 투자 지수를 조사일로 스냅한 뒤 넘기므로
    // 스냅 결과가 비어도 원본이 있으면 "투자 데이터 없음"이 아니라 겹침 부족이다
    BenchmarkComparison build(
            BenchmarkScope scope,
            StrategyRef strategy,
            Currency investmentCurrency,
            BenchmarkComparison.Benchmark benchmark,
            boolean hasInvestmentData,
            List<InvestmentPoint> investmentPoints,
            Map<LocalDate, BigDecimal> benchmarkPrices) {
        if (!hasInvestmentData) {
            return empty(scope, strategy, investmentCurrency, benchmark, BenchmarkEmptyReason.NO_INVESTMENT_DATA);
        }

        // 투자·벤치마크 모두 양수 값이 있는 날만 공통 시점이다(0 이하·null은 정규화 기준이 될 수 없다)
        Map<LocalDate, InvestmentPoint> investmentByDate = investmentPoints.stream()
                .filter(point -> isPositive(point.investmentIndex()))
                .collect(Collectors.toMap(
                        InvestmentPoint::baseDate, Function.identity(), (left, right) -> right));
        TreeSet<LocalDate> commonDates = new TreeSet<>(investmentByDate.keySet());
        commonDates.retainAll(benchmarkPrices.entrySet().stream()
                .filter(entry -> isPositive(entry.getValue()))
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet()));

        if (commonDates.size() < 2) {
            return empty(scope, strategy, investmentCurrency, benchmark, BenchmarkEmptyReason.INSUFFICIENT_OVERLAP);
        }

        LocalDate firstDate = commonDates.getFirst();
        BigDecimal firstInvestmentIndex = investmentByDate.get(firstDate).investmentIndex();
        BigDecimal firstBenchmarkPrice = benchmarkPrices.get(firstDate);

        List<BenchmarkPoint> points = new ArrayList<>();
        LocalDate previousDate = null;
        BigDecimal previousInvestmentIndex = null;
        BigDecimal previousBenchmarkIndex = null;
        for (LocalDate date : commonDates) {
            BigDecimal investmentIndex = normalize(
                    investmentByDate.get(date).investmentIndex(), firstInvestmentIndex);
            BigDecimal benchmarkIndex = normalize(benchmarkPrices.get(date), firstBenchmarkPrice);
            // commonDates 자체가 실제 관측 포인트 교집합이라 인접 검사 없이 직전 포인트 대비로 계산한다
            boolean computeReturn = previousDate != null;
            points.add(new BenchmarkPoint(
                    date,
                    investmentIndex,
                    benchmarkIndex,
                    computeReturn ? periodReturn(investmentIndex, previousInvestmentIndex) : null,
                    computeReturn ? periodReturn(benchmarkIndex, previousBenchmarkIndex) : null));
            previousDate = date;
            previousInvestmentIndex = investmentIndex;
            previousBenchmarkIndex = benchmarkIndex;
        }

        BigDecimal lastInvestmentIndex = points.getLast().investmentIndex();
        BigDecimal lastBenchmarkIndex = points.getLast().benchmarkIndex();
        BigDecimal investmentCumulativeReturn = cumulativeReturn(lastInvestmentIndex);
        BigDecimal benchmarkCumulativeReturn = cumulativeReturn(lastBenchmarkIndex);
        // 1년 미만 구간은 연환산이 null이다(ReturnMetrics 연환산 정책 — 백테스트·원본 시세 배지와 같은 기준)
        long periodDays = ChronoUnit.DAYS.between(firstDate, points.getLast().baseDate());
        PerformanceComparisonSummary summary = new PerformanceComparisonSummary(
                investmentCumulativeReturn,
                benchmarkCumulativeReturn,
                investmentCumulativeReturn.subtract(benchmarkCumulativeReturn).setScale(SCALE, HALF_UP),
                annualizedReturnOverDays(lastInvestmentIndex, periodDays),
                annualizedReturnOverDays(lastBenchmarkIndex, periodDays),
                maxDrawdown(points.stream().map(BenchmarkPoint::investmentIndex).toList()),
                maxDrawdown(points.stream().map(BenchmarkPoint::benchmarkIndex).toList()));

        return new BenchmarkComparison(
                scope,
                strategy,
                investmentCurrency,
                benchmark,
                summary,
                List.copyOf(points),
                null);
    }

    private static BenchmarkComparison empty(
            BenchmarkScope scope,
            StrategyRef strategy,
            Currency investmentCurrency,
            BenchmarkComparison.Benchmark benchmark,
            BenchmarkEmptyReason reason) {
        return new BenchmarkComparison(
                scope, strategy, investmentCurrency, benchmark, null, List.of(), reason);
    }

    private static boolean isPositive(BigDecimal value) {
        return value != null && value.signum() > 0;
    }

    private static BigDecimal periodReturn(BigDecimal current, BigDecimal previous) {
        if (previous == null || previous.signum() <= 0) {
            return null;
        }
        return current.divide(previous, SCALE, HALF_UP)
                .subtract(BigDecimal.ONE)
                .setScale(SCALE, HALF_UP);
    }
}
