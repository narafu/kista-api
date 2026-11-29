package com.kista.api.benchmark.application.service;

import com.kista.shared.platform.cache.TtlResultCache;
import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.broker.adapter.out.marketdata.FrankfurterExchangeRateClient;
import com.kista.tradingcore.broker.domain.model.ReferenceExchangeRate;
import com.kista.api.benchmark.domain.model.*;
import com.kista.api.benchmark.application.port.output.*;
import com.kista.tradingcore.stats.application.service.InvestmentPointsQueryService;
import com.kista.tradingcore.stats.domain.model.InvestmentPointsScope;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.Duration;
import java.util.*;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

@Slf4j
@Service
public class BenchmarkService {

    private static final String SEOUL_REGION_CODE = "1100000000";
    // 실제 KB Land 데이터는 2008-12부터 존재 — 여유 있는 안전 하한
    private static final LocalDate EARLIEST_BENCHMARK_DATE = LocalDate.of(2000, 1, 1);
    // 벤치마크 비교 본체(사이클·포지션·벤치마크 시세 DB 조회) 캐시 TTL — 환율은 이 캐시 제외(클라이언트가 1시간 캐시)
    private static final Duration BENCHMARK_CACHE_TTL = Duration.ofMinutes(10);

    private final InvestmentPointsQueryService investmentPointsQueryService; // trading-core 투자 성과 시리즈 조회(in-process)
    private final HousingBenchmarkPricePort housingBenchmarkPricePort;
    private final HousingPriceIndexPort housingPriceIndexPort;
    private final FrankfurterExchangeRateClient exchangeRateClient; // 공용 USD/KRW 참고 환율(in-process)
    private final IndexPricePort indexPricePort;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입
    private final TtlResultCache statsResultCache; // 비교 본체 결과 캐시
    private final BenchmarkComparisonBuilder comparisonBuilder =
            new BenchmarkComparisonBuilder();

    BenchmarkService(InvestmentPointsQueryService investmentPointsQueryService, HousingBenchmarkPricePort housingBenchmarkPricePort,
                     HousingPriceIndexPort housingPriceIndexPort, FrankfurterExchangeRateClient exchangeRateClient,
                     IndexPricePort indexPricePort, Clock clock) {
        this.investmentPointsQueryService = investmentPointsQueryService;
        this.housingBenchmarkPricePort = housingBenchmarkPricePort;
        this.housingPriceIndexPort = housingPriceIndexPort;
        this.exchangeRateClient = exchangeRateClient;
        this.indexPricePort = indexPricePort;
        this.clock = clock;
        this.statsResultCache = new TtlResultCache(clock);
    }

    // 벤치마크 비교 캐시 키 — HOUSING(regionCode 사용, symbol=null) / ETF(symbol 사용, regionCode=null) 공용
    private record BenchmarkComparisonKey(
            UUID userId, BenchmarkAssetType assetType, BenchmarkScope scope, UUID strategyId, Currency currency,
            String regionCode, String symbol, LocalDate from, LocalDate to) {}

    // 체결 발생 시 해당 사용자의 벤치마크 비교 캐시만 비운다 (trade.event 구독자가 호출)
    public void invalidateUserCache(UUID userId) {
        statsResultCache.invalidateIf(key -> key instanceof BenchmarkComparisonKey k && k.userId().equals(userId));
    }

    public BenchmarkComparison getHousingBenchmarkComparison(
            UUID userId, BenchmarkScope scope, UUID strategyId, Currency currency,
            String regionCode, LocalDate from, LocalDate to) {
        validateComparisonRequest(scope, strategyId, regionCode, from, to);
        BenchmarkComparisonKey key = new BenchmarkComparisonKey(
                userId, BenchmarkAssetType.HOUSING, scope, strategyId, currency, regionCode, null, from, to);
        return comparisonWithExchangeRate(key,
                () -> computeHousingComparisonBody(userId, scope, strategyId, currency, regionCode, from, to));
    }

    private BenchmarkComparison computeHousingComparisonBody(
            UUID userId, BenchmarkScope scope, UUID strategyId, Currency currency, String regionCode, LocalDate from, LocalDate to) {
        InvestmentSeries ctx = fetchInvestmentSeries(userId, scope, strategyId, currency, from, to);

        List<HousingPriceIndex> indexRows = housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX, regionCode,
                ctx.effectiveFrom(), ctx.effectiveTo());
        NavigableMap<LocalDate, BigDecimal> indexByDate = indexRows.stream()
                .collect(Collectors.toMap(HousingPriceIndex::baseDate, HousingPriceIndex::indexValue,
                        (left, right) -> right, TreeMap::new));

        // 투자 일별 지수를 KB 주간 조사일에 as-of(그 날짜 이하 최근값)로 스냅한다 — 조사일과
        // 투자 평가일이 어긋나는 날(미국 휴일, KB 결측 주)이 정확한 날짜 일치 교집합에서 조용히
        // 사라지는 것을 방지한다.
        NavigableMap<LocalDate, InvestmentPoint> investmentByDate = ctx.points().stream()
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

        String regionName = indexRows.stream().findFirst().map(HousingPriceIndex::regionName).orElse(null);
        LocalDate sourceUpdatedDate = indexRows.stream()
                .map(HousingPriceIndex::sourceUpdatedDate)
                .filter(Objects::nonNull)
                .max(LocalDate::compareTo)
                .orElse(null);

        BenchmarkComparison.Benchmark benchmark = new BenchmarkComparison.Benchmark(
                BenchmarkAssetType.HOUSING, regionCode, regionName, null,
                (regionName != null ? regionName : regionCode) + " 아파트 매매가격지수", sourceUpdatedDate);

        return comparisonBuilder.build(
                scope, ctx.selectedStrategy(), ctx.currency(), benchmark, snappedPoints, indexByDate);
    }

    // ETF(SPY/QQQ/QLD/IBIT/ETHA) 벤치마크 비교 — 계산 로직은 getHousingBenchmarkComparison과 공유
    public BenchmarkComparison getEtfBenchmarkComparison(
            UUID userId, BenchmarkScope scope, UUID strategyId, Currency currency,
            EtfBenchmarkSymbol symbol, LocalDate from, LocalDate to) {
        // 데이터 조회 전 fast-fail — 검증 로직·예외 타입은 HOUSING과 동일하게 재사용
        validateScopeAndRange(scope, strategyId, from, to);
        BenchmarkComparisonKey key = new BenchmarkComparisonKey(
                userId, BenchmarkAssetType.ETF, scope, strategyId, currency, null, symbol.name(), from, to);
        return comparisonWithExchangeRate(key,
                () -> computeEtfComparisonBody(userId, scope, strategyId, currency, symbol, from, to));
    }

    private BenchmarkComparison computeEtfComparisonBody(
            UUID userId, BenchmarkScope scope, UUID strategyId, Currency currency, EtfBenchmarkSymbol symbol, LocalDate from, LocalDate to) {
        InvestmentSeries ctx = fetchInvestmentSeries(userId, scope, strategyId, currency, from, to);

        // ETF는 다운샘플링 없이 거래일별 종가를 그대로 벤치마크 가격으로 사용한다.
        // IndexPrice.tradeDate는 US 거래일 원본(KST 변환은 소비처 책임 — IndexPrice 문서 참고) —
        // KST 투자지수 날짜와 매칭하려면 +1일 보정이 필요하다. KST 거래일(정산 아침)은 항상 US 거래일
        // 다음날이라는 규칙은 UsTradeDates.toKstTradeDate와 동일하나, 그 클래스는 어댑터 전용이라
        // 여기서는 같은 규칙을 직접 적용한다. 그래서 조회 하한도 하루 앞당겨야 첫 KST 일자가 매칭된다.
        List<IndexPrice> dailyPrices = indexPricePort.findBySymbolAndRange(
                symbol.name(), ctx.effectiveFrom().minusDays(1), ctx.effectiveTo());
        Map<LocalDate, BigDecimal> prices = dailyPrices.stream()
                .collect(Collectors.toMap(
                        price -> price.tradeDate().plusDays(1), IndexPrice::close, (left, right) -> right, TreeMap::new));
        LocalDate sourceUpdatedDate = dailyPrices.stream().map(IndexPrice::tradeDate)
                .max(LocalDate::compareTo).map(date -> date.plusDays(1)).orElse(null);

        BenchmarkComparison.Benchmark benchmark = new BenchmarkComparison.Benchmark(
                BenchmarkAssetType.ETF, null, null, symbol.name(),
                symbol.name() + " (" + symbol.description() + ")", sourceUpdatedDate);

        return comparisonBuilder.build(scope, ctx.selectedStrategy(), ctx.currency(), benchmark, ctx.points(), prices);
    }

    // 본체(캐시 대상)를 먼저 구한 뒤 환율을 후결합 — 본체 실패(소유권 등) 시 환율 조회를 하지 않는다
    private BenchmarkComparison comparisonWithExchangeRate(
            BenchmarkComparisonKey key, Supplier<BenchmarkComparison> bodyLoader) {
        BenchmarkComparison body = statsResultCache.getOrCompute(key, BENCHMARK_CACHE_TTL, bodyLoader);
        return body.withCurrentExchangeRate(fetchCurrentExchangeRate());
    }

    // from/to null 허용 (null이면 전체 구간). regionCode null이면 서울 기본값. 투자 데이터와 무관한 원본 시계열
    public List<HousingBenchmarkPrice> getHousingBenchmarkSeries(LocalDate from, LocalDate to, String regionCode) {
        EffectiveRange range = EffectiveRange.of(from, to, LocalDate.now(clock));
        // 지역 미지정 시 서울 기본값 — KB Land 지역 카탈로그는 DB 동적 조회(getHousingBenchmarkRegions) 대상이라 하드코딩 enum 아님
        String effectiveRegionCode = (regionCode != null && !regionCode.isBlank()) ? regionCode : SEOUL_REGION_CODE;
        return housingBenchmarkPricePort.findByMetricCodeAndRegionCodeAndBaseMonthBetween(
                HousingBenchmarkPrice.METRIC_APT_QTE_SALE_PRICE, effectiveRegionCode, range.from(), range.to());
    }

    // from/to null 허용 (null이면 전체 구간). regionCode null이면 서울 기본값. 투자 데이터와 무관한 원본 주간 매매가격지수 시계열
    public List<HousingPriceIndex> getHousingPriceIndexSeries(LocalDate from, LocalDate to, String regionCode) {
        EffectiveRange range = EffectiveRange.of(from, to, LocalDate.now(clock));
        // 지역 미지정 시 서울 기본값 — KB Land 지역 카탈로그는 DB 동적 조회(getHousingBenchmarkRegions) 대상이라 하드코딩 enum 아님
        String effectiveRegionCode = (regionCode != null && !regionCode.isBlank()) ? regionCode : SEOUL_REGION_CODE;
        return housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX, effectiveRegionCode, range.from(), range.to());
    }

    // from/to null 허용 (null이면 전체 구간). symbol은 필수. 투자 데이터와 무관한 원본 일별 종가 시계열
    public List<IndexPrice> getEtfPriceSeries(LocalDate from, LocalDate to, EtfBenchmarkSymbol symbol) {
        EffectiveRange range = EffectiveRange.of(from, to, LocalDate.now(clock));
        return indexPricePort.findBySymbolAndRange(symbol.name(), range.from(), range.to());
    }

    // from/to 널가드+기본값 적용 — from>to면 예외, 미지정 시 [EARLIEST_BENCHMARK_DATE, 오늘 KST]로 채운다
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

    // 시계열 조회에 사용 가능한 지역 카탈로그 (KB Land 제공 지역 그대로, 하드코딩 아님)
    public List<HousingBenchmarkRegion> getHousingBenchmarkRegions() {
        return housingPriceIndexPort.findDistinctRegions(HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX);
    }

    // ── private 헬퍼 ─────────────────────────────────────────────────────────

    private static void validateComparisonRequest(
            BenchmarkScope scope, UUID strategyId, String regionCode, LocalDate from, LocalDate to) {
        validateScopeAndRange(scope, strategyId, from, to);
        if (regionCode == null || regionCode.isBlank()) {
            throw new IllegalArgumentException("지역 코드는 비어 있을 수 없습니다.");
        }
    }

    // 자산 종류와 무관한 공통 검증 (regionCode 제외) — HOUSING은 validateComparisonRequest로 이미 검증됐고,
    // ETF는 이 메서드가 유일한 검증 지점이다. STRATEGY scope 소유권 검증은 investmentPointsQueryService.fetch()
    // 내부(trading-core InvestmentPointsQueryService)에서 수행된다 — 아래 "ownership-check timing" 참고.
    private static void validateScopeAndRange(
            BenchmarkScope scope, UUID strategyId, LocalDate from, LocalDate to) {
        if (scope == null) {
            throw new IllegalArgumentException("비교 범위는 필수입니다.");
        }
        if (scope == BenchmarkScope.STRATEGY && strategyId == null) {
            throw new IllegalArgumentException("전략 비교에는 전략을 지정해야 합니다.");
        }
        if (scope == BenchmarkScope.PORTFOLIO && strategyId != null) {
            throw new IllegalArgumentException("포트폴리오 비교에는 전략을 지정할 수 없습니다.");
        }
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("시작일은 종료일 이후일 수 없습니다.");
        }
    }

    // trading-core 조회(소유권 검증 포함) 결과를 benchmark 모델로 변환 — scope는 이름이 같은 enum으로 옮긴다
    private InvestmentSeries fetchInvestmentSeries(
            UUID userId, BenchmarkScope scope, UUID strategyId, Currency currency, LocalDate from, LocalDate to) {
        return InvestmentSeries.from(investmentPointsQueryService.fetch(
                userId, InvestmentPointsScope.valueOf(scope.name()), strategyId, currency, from, effectiveTo(to)));
    }

    // 투자 시리즈는 일별이라 clamp 없이 요청값 그대로, 미지정이면 오늘(KST)
    private LocalDate effectiveTo(LocalDate requestedTo) {
        return requestedTo != null ? requestedTo : LocalDate.now(clock);
    }

    // 조회 실패는 null로 흡수한다(환율 없이 비교 응답은 나간다)
    private CurrentExchangeRate fetchCurrentExchangeRate() {
        try {
            ReferenceExchangeRate rate = exchangeRateClient.usdKrw();
            return new CurrentExchangeRate(rate.rate(), Instant.now(clock), rate.rateDate(), rate.source());
        } catch (RuntimeException e) {
            log.warn("[benchmark] 환율 조회 실패 — 환율 없이 응답합니다: {}", e.getMessage());
            return null;
        }
    }

}
