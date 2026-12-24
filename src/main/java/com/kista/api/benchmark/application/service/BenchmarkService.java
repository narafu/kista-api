package com.kista.api.benchmark.application.service;

import com.kista.api.benchmark.adapter.out.persistence.housingbenchmark.HousingBenchmarkPriceStore;
import com.kista.api.benchmark.adapter.out.persistence.housingbenchmark.HousingPriceIndexStore;
import com.kista.api.benchmark.adapter.out.persistence.marketindex.MarketIndexPriceStore;
import com.kista.shared.platform.cache.TtlResultCache;
import com.kista.api.benchmark.domain.model.*;
import com.kista.tradingcore.stats.application.service.InvestmentPointsQueryService;
import com.kista.tradingcore.stats.domain.model.InvestmentPointsScope;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Duration;
import java.util.*;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class BenchmarkService {

    private static final String SEOUL_REGION_CODE = "1100000000";
    // 실제 KB Land 데이터는 2008-12부터 존재 — 여유 있는 안전 하한
    private static final LocalDate EARLIEST_BENCHMARK_DATE = LocalDate.of(2000, 1, 1);
    // 벤치마크 비교 결과 캐시 TTL — 체결·투자금 변경 후 최대 10분 늦게 반영된다(무효화 없이 TTL로만 수렴, decisions.md)
    private static final Duration BENCHMARK_CACHE_TTL = Duration.ofMinutes(10);

    private final InvestmentPointsQueryService investmentPointsQueryService; // trading-core 투자 성과 시리즈 조회(in-process)
    private final HousingBenchmarkPriceStore housingBenchmarkPriceStore;
    private final HousingPriceIndexStore housingPriceIndexStore;
    private final MarketIndexPriceStore marketIndexPriceStore;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입
    private final TtlResultCache comparisonCache; // 키 = BenchmarkComparisonCommand
    private final BenchmarkComparisonBuilder comparisonBuilder =
            new BenchmarkComparisonBuilder();

    BenchmarkService(InvestmentPointsQueryService investmentPointsQueryService, HousingBenchmarkPriceStore housingBenchmarkPriceStore,
                     HousingPriceIndexStore housingPriceIndexStore,
                     MarketIndexPriceStore marketIndexPriceStore, Clock clock) {
        this.investmentPointsQueryService = investmentPointsQueryService;
        this.housingBenchmarkPriceStore = housingBenchmarkPriceStore;
        this.housingPriceIndexStore = housingPriceIndexStore;
        this.marketIndexPriceStore = marketIndexPriceStore;
        this.clock = clock;
        this.comparisonCache = new TtlResultCache(clock);
    }

    // 투자 성과 대비 벤치마크 비교 — 요청 검증은 command 생성 시 끝났다. STRATEGY 소유권 검증은
    // investmentPointsQueryService.fetch() 내부(trading-core)에서 일어나 벤치마크 시세 조회보다 먼저 실패한다.
    public BenchmarkComparison compare(BenchmarkComparisonCommand command) {
        return comparisonCache.getOrCompute(command, BENCHMARK_CACHE_TTL, () -> computeComparison(command));
    }

    private BenchmarkComparison computeComparison(BenchmarkComparisonCommand command) {
        InvestmentSeries series = fetchInvestmentSeries(command);
        return switch (command.target()) {
            case BenchmarkTarget.Housing housing -> compareHousing(command.scope(), series, housing.regionCode());
            case BenchmarkTarget.Etf etf -> compareEtf(command.scope(), series, etf.symbol());
        };
    }

    private BenchmarkComparison compareHousing(BenchmarkScope scope, InvestmentSeries series, String regionCode) {
        List<HousingPriceIndex> indexRows = housingPriceIndexStore.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX, regionCode,
                series.effectiveFrom(), series.effectiveTo());
        NavigableMap<LocalDate, BigDecimal> indexByDate = indexRows.stream()
                .collect(Collectors.toMap(HousingPriceIndex::baseDate, HousingPriceIndex::indexValue,
                        (left, right) -> right, TreeMap::new));

        // 투자 일별 지수를 KB 주간 조사일에 as-of(그 날짜 이하 최근값)로 스냅한다 — 조사일과
        // 투자 평가일이 어긋나는 날(미국 휴일, KB 결측 주)이 정확한 날짜 일치 교집합에서 조용히
        // 사라지는 것을 방지한다. 그래서 투자 최대 낙폭도 주간 시점 기준이다(notice에 밝힌다).
        NavigableMap<LocalDate, InvestmentPoint> investmentByDate = series.points().stream()
                .collect(Collectors.toMap(InvestmentPoint::baseDate, Function.identity(),
                        (left, right) -> right, TreeMap::new));
        List<InvestmentPoint> snappedPoints = new ArrayList<>();
        for (LocalDate surveyDate : indexByDate.keySet()) {
            // 투자 종료(마지막 스냅샷) 이후 조사일은 스킵 — floorEntry가 마지막 값을 그대로
            // 반환해 투자지수가 고정된 채 벤치마크만 계속 움직이는 착시를 방지한다.
            if (!investmentByDate.isEmpty() && surveyDate.isAfter(investmentByDate.lastKey())) continue;
            var asOf = investmentByDate.floorEntry(surveyDate);
            if (asOf == null) continue; // 투자 시작 전 조사일은 스킵
            snappedPoints.add(new InvestmentPoint(surveyDate, asOf.getValue().investmentIndex(), null));
        }

        // 라벨은 구간 마지막 행(가장 최근 이름) — KB가 지역명을 바꿔도 옛 이름이 보이지 않게. 행이 없으면 카탈로그 지역명
        String regionName = indexRows.isEmpty() ? catalogRegionName(regionCode) : indexRows.getLast().regionName();
        LocalDate sourceUpdatedDate = indexRows.stream()
                .map(HousingPriceIndex::sourceUpdatedDate)
                .filter(Objects::nonNull)
                .max(LocalDate::compareTo)
                .orElse(null);

        BenchmarkComparison.Benchmark benchmark = new BenchmarkComparison.Benchmark(
                BenchmarkAssetType.HOUSING, regionCode, regionName, null,
                (regionName != null ? regionName : regionCode) + " 아파트 매매가격지수", sourceUpdatedDate);

        // 스냅 결과가 비어도 원본 투자 데이터가 있으면 builder가 겹침 부족으로 판정한다
        return comparisonBuilder.build(scope, series.selectedStrategy(), series.currency(), benchmark,
                !series.points().isEmpty(), snappedPoints, indexByDate);
    }

    private BenchmarkComparison compareEtf(BenchmarkScope scope, InvestmentSeries series, EtfBenchmarkSymbol symbol) {
        // ETF는 다운샘플링 없이 거래일별 종가를 그대로 벤치마크 가격으로 사용한다.
        // IndexPrice.tradeDate는 US 거래일 원본(KST 변환은 소비처 책임 — IndexPrice 문서 참고) —
        // KST 투자지수 날짜와 매칭하려면 +1일 보정이 필요하다. KST 거래일(정산 아침)은 항상 US 거래일
        // 다음날이라는 규칙은 UsTradeDates.toKstTradeDate와 동일하나, 그 클래스는 어댑터 전용이라
        // 여기서는 같은 규칙을 직접 적용한다. 그래서 조회 하한도 하루 앞당겨야 첫 KST 일자가 매칭된다.
        List<IndexPrice> dailyPrices = marketIndexPriceStore.findBySymbolAndRange(
                symbol.name(), series.effectiveFrom().minusDays(1), series.effectiveTo());
        Map<LocalDate, BigDecimal> prices = dailyPrices.stream()
                .collect(Collectors.toMap(
                        price -> price.tradeDate().plusDays(1), IndexPrice::close, (left, right) -> right, TreeMap::new));
        LocalDate sourceUpdatedDate = dailyPrices.stream().map(IndexPrice::tradeDate)
                .max(LocalDate::compareTo).map(date -> date.plusDays(1)).orElse(null);

        BenchmarkComparison.Benchmark benchmark = new BenchmarkComparison.Benchmark(
                BenchmarkAssetType.ETF, null, null, symbol.name(),
                symbol.name(), sourceUpdatedDate); // 라벨은 티커만 — UI가 정식 명칭을 보이지 않는다

        return comparisonBuilder.build(scope, series.selectedStrategy(), series.currency(), benchmark, series.points(), prices);
    }

    // from/to null 허용 (null이면 전체 구간). regionCode null이면 서울 기본값. 투자 데이터와 무관한 원본 5분위 시계열
    public HousingQuintileSeries getHousingBenchmarkSeries(LocalDate from, LocalDate to, String regionCode) {
        EffectiveRange range = EffectiveRange.of(from, to, LocalDate.now(clock));
        return HousingQuintileSeries.of(housingBenchmarkPriceStore.findByMetricCodeAndRegionCodeAndBaseMonthBetween(
                HousingBenchmarkPrice.METRIC_APT_QTE_SALE_PRICE, regionOrSeoul(regionCode), range.from(), range.to()));
    }

    // from/to null 허용 (null이면 전체 구간). regionCode null이면 서울 기본값. 투자 데이터와 무관한 원본 주간 매매가격지수 시계열
    public HousingPriceIndexSeries getHousingPriceIndexSeries(LocalDate from, LocalDate to, String regionCode) {
        EffectiveRange range = EffectiveRange.of(from, to, LocalDate.now(clock));
        return HousingPriceIndexSeries.of(housingPriceIndexStore.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX, regionOrSeoul(regionCode), range.from(), range.to()));
    }

    // from/to null 허용 (null이면 전체 구간). symbol은 필수. 투자 데이터와 무관한 원본 일별 종가 시계열
    public EtfPriceSeries getEtfPriceSeries(LocalDate from, LocalDate to, EtfBenchmarkSymbol symbol) {
        EffectiveRange range = EffectiveRange.of(from, to, LocalDate.now(clock));
        return EtfPriceSeries.of(marketIndexPriceStore.findBySymbolAndRange(symbol.name(), range.from(), range.to()));
    }

    // 시계열 조회에 사용 가능한 지역 카탈로그 (KB Land 제공 지역 그대로, 하드코딩 아님)
    public List<HousingBenchmarkRegion> getHousingBenchmarkRegions() {
        return housingPriceIndexStore.findDistinctRegions(HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX);
    }

    // ── private 헬퍼 ─────────────────────────────────────────────────────────

    // from/to 기본값 적용 — from>to면 예외(데이터 조회 전), 미지정 시 [EARLIEST_BENCHMARK_DATE, 오늘 KST]로 채운다
    private record EffectiveRange(LocalDate from, LocalDate to) {
        static EffectiveRange of(LocalDate from, LocalDate to, LocalDate today) {
            if (from != null && to != null && from.isAfter(to)) {
                throw new IllegalArgumentException("시작일은 종료일 이후일 수 없습니다.");
            }
            return new EffectiveRange(
                    from != null ? from : EARLIEST_BENCHMARK_DATE,
                    to != null ? to : today);
        }
    }

    // 지역 미지정 시 서울 기본값 — KB Land 지역 카탈로그는 DB 동적 조회 대상이라 하드코딩 enum 아님
    private static String regionOrSeoul(String regionCode) {
        return regionCode != null && !regionCode.isBlank() ? regionCode : SEOUL_REGION_CODE;
    }

    private String catalogRegionName(String regionCode) {
        return getHousingBenchmarkRegions().stream()
                .filter(region -> region.regionCode().equals(regionCode))
                .map(HousingBenchmarkRegion::regionName)
                .findFirst()
                .orElse(null);
    }

    // trading-core 조회(소유권 검증 포함) 결과를 benchmark 모델로 변환 — scope는 이름이 같은 enum으로 옮긴다.
    // 투자 시리즈는 일별이라 clamp 없이 요청값 그대로, to 미지정이면 오늘(KST)
    private InvestmentSeries fetchInvestmentSeries(BenchmarkComparisonCommand command) {
        LocalDate to = command.to() != null ? command.to() : LocalDate.now(clock);
        return InvestmentSeries.from(investmentPointsQueryService.fetch(
                command.userId(), InvestmentPointsScope.valueOf(command.scope().name()), command.strategyId(),
                command.currency(), command.from(), to));
    }
}
