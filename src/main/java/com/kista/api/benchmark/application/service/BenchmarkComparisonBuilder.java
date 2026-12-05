package com.kista.api.benchmark.application.service;

import com.kista.api.benchmark.domain.model.BenchmarkScope;
import com.kista.api.benchmark.domain.model.BenchmarkComparison;
import com.kista.api.benchmark.domain.model.BenchmarkPoint;
import com.kista.api.benchmark.domain.model.InvestmentPoint;
import com.kista.api.benchmark.domain.model.PerformanceComparisonSummary;
import com.kista.api.benchmark.domain.model.StrategyRef;

import com.kista.shared.kernel.Currency;

import static com.kista.tradingcore.stats.domain.model.ReturnMetrics.annualizedReturn;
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
    private static final double DAYS_PER_YEAR = 365.0;
    private static final int MIN_ANNUALIZED_DAYS = 365; // 이보다 짧은 구간은 연환산이 과대·과소 표시되므로 null (백테스트 CAGR과 동일 기준)

    BenchmarkComparison build(
            BenchmarkScope scope,
            StrategyRef strategy,
            Currency investmentCurrency,
            BenchmarkComparison.Benchmark benchmark,
            List<InvestmentPoint> investmentPoints,
            Map<LocalDate, BigDecimal> benchmarkPrices) {
        if (investmentPoints.isEmpty()) {
            return empty(scope, strategy, investmentCurrency, benchmark, "NO_INVESTMENT_DATA");
        }

        Map<LocalDate, InvestmentPoint> investmentByDate = investmentPoints.stream()
                .collect(Collectors.toMap(
                        InvestmentPoint::baseDate, Function.identity(), (left, right) -> right));
        TreeSet<LocalDate> commonDates = new TreeSet<>(investmentByDate.keySet());
        commonDates.retainAll(benchmarkPrices.entrySet().stream()
                .filter(entry -> entry.getValue() != null && entry.getValue().signum() > 0)
                .map(Map.Entry::getKey)
                .collect(Collectors.toSet()));

        if (commonDates.size() < 2) {
            return empty(scope, strategy, investmentCurrency, benchmark, "INSUFFICIENT_COMMON_MONTHS");
        }

        LocalDate firstDate = commonDates.getFirst();
        BigDecimal firstInvestmentIndex = investmentByDate.get(firstDate).investmentIndex();
        BigDecimal firstBenchmarkPrice = benchmarkPrices.get(firstDate);
        if (firstInvestmentIndex == null || firstInvestmentIndex.signum() <= 0) {
            return empty(scope, strategy, investmentCurrency, benchmark, "INSUFFICIENT_COMMON_MONTHS");
        }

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
        // 1년 미만 구간은 연환산을 null로 억제한다
        long periodDays = ChronoUnit.DAYS.between(firstDate, points.getLast().baseDate());
        boolean suppressAnnualized = periodDays < MIN_ANNUALIZED_DAYS;
        double periodsPerYear = DAYS_PER_YEAR / periodDays;
        PerformanceComparisonSummary summary = new PerformanceComparisonSummary(
                investmentCumulativeReturn,
                benchmarkCumulativeReturn,
                investmentCumulativeReturn.subtract(benchmarkCumulativeReturn).setScale(SCALE, HALF_UP),
                suppressAnnualized ? null : annualizedReturn(lastInvestmentIndex, periodsPerYear),
                suppressAnnualized ? null : annualizedReturn(lastBenchmarkIndex, periodsPerYear),
                maxDrawdown(points.stream().map(BenchmarkPoint::investmentIndex).toList()),
                maxDrawdown(points.stream().map(BenchmarkPoint::benchmarkIndex).toList()));

        return new BenchmarkComparison(
                scope,
                strategy,
                investmentCurrency,
                benchmark,
                new BenchmarkComparison.Period(
                        firstDate, points.getLast().baseDate(), points.size()),
                summary,
                List.copyOf(points),
                null,
                null);
    }

    private static BenchmarkComparison empty(
            BenchmarkScope scope,
            StrategyRef strategy,
            Currency investmentCurrency,
            BenchmarkComparison.Benchmark benchmark,
            String reason) {
        return new BenchmarkComparison(
                scope, strategy, investmentCurrency, benchmark,
                new BenchmarkComparison.Period(null, null, 0),
                null, List.of(), null, reason);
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
