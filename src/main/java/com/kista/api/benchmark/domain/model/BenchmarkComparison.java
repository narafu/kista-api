package com.kista.api.benchmark.domain.model;

import com.kista.shared.kernel.Currency;

import java.time.LocalDate;
import java.util.List;

public record BenchmarkComparison(
        BenchmarkScope scope,
        StrategyRef strategy,
        Currency investmentCurrency, // 투자 통화 — STRATEGY=전략 계좌 통화, PORTFOLIO=요청 통화
        Benchmark benchmark,
        PerformanceComparisonSummary summary,
        List<BenchmarkPoint> points,
        BenchmarkEmptyReason emptyReason
) {
    private static final String NOTICE_PREFIX = "전략 운용 기록 기반 근사치입니다. ";
    private static final String HOUSING_NOTICE =
            "벤치마크 시점은 KB Land 주간 조사일(매주 월요일) 기준이며, 투자 최대 낙폭도 그 주간 시점으로 계산합니다.";
    private static final String ETF_NOTICE =
            "ETF는 배당을 넣지 않은 종가(분할만 조정) 기준이고, 날짜는 미국 거래일 다음 날(한국 날짜)입니다.";

    public record Benchmark(
            BenchmarkAssetType assetType,
            String regionCode,   // HOUSING 전용, ETF면 null
            String regionName,   // HOUSING 전용, ETF면 null
            String symbol,       // ETF 전용, HOUSING이면 null
            String label,
            LocalDate sourceUpdatedDate
    ) {}

    public Currency benchmarkCurrency() {
        return benchmark.assetType().getCurrency();
    }

    // 비교 방식 안내 — 근사치임, 통화 기준(같으면 "모두 X", 다르면 각각 밝히고 환율 미반영), 자산별 시점·가격 기준
    public String notice() {
        boolean etf = benchmark.assetType() == BenchmarkAssetType.ETF;
        Currency benchmarkCurrency = benchmarkCurrency();
        String currencies = investmentCurrency == benchmarkCurrency
                ? (etf
                        ? "투자와 ETF 벤치마크 모두 USD 기준이며 환율 변수가 없습니다. "
                        : "투자 성과와 아파트 매매가격지수 모두 KRW 기준입니다. ")
                : "투자 성과는 " + investmentCurrency + ", "
                        + (etf ? "ETF 벤치마크는 USD" : "아파트 매매가격지수는 KRW 현지 통화")
                        + " 기준이며 환율은 반영하지 않습니다. ";
        return NOTICE_PREFIX + currencies + (etf ? ETF_NOTICE : HOUSING_NOTICE);
    }
}
