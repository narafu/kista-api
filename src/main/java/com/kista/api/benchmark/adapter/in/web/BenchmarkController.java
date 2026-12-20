package com.kista.api.benchmark.adapter.in.web;

import com.kista.api.benchmark.adapter.in.web.dto.BenchmarkComparisonResponse;
import com.kista.api.benchmark.adapter.in.web.dto.HousingBenchmarkRegionsResponse;
import com.kista.api.benchmark.adapter.in.web.dto.HousingBenchmarkSeriesResponse;
import com.kista.api.benchmark.adapter.in.web.dto.HousingPriceIndexSeriesResponse;
import com.kista.api.benchmark.adapter.in.web.dto.EtfPriceSeriesResponse;
import com.kista.api.benchmark.domain.model.BenchmarkAssetType;
import com.kista.api.benchmark.domain.model.BenchmarkScope;
import com.kista.api.benchmark.domain.model.EtfBenchmarkSymbol;
import com.kista.api.benchmark.application.service.BenchmarkService;
import com.kista.shared.kernel.Currency;
import com.kista.shared.platform.web.DateRangeQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Tag(name = "통계", description = "사용자 전략 수익 통계 (DB 근사 집계)")
@RestController
@RequestMapping("/api/stats")
@RequiredArgsConstructor
public class BenchmarkController {

    private static final CacheControl HOUSING_BENCHMARK_CACHE = CacheControl.maxAge(1, TimeUnit.HOURS).cachePublic();

    private final BenchmarkService benchmarkService;
    private final Clock clock; // 기간 프리셋 환산용 KST 오늘

    @Operation(summary = "벤치마크 비교 (아파트 매매가격지수 · ETF)",
            description = "투자 계좌 통화 기준 성과와 벤치마크(아파트 지역 매매가격지수 또는 SPY/QQQ/QLD/IBIT/ETHA ETF)를 비교합니다. "
                    + "benchmarkType=ETF면 symbol이 필수이며 regionCode는 무시됩니다. "
                    + "currency는 PORTFOLIO scope의 합산 통화(생략 시 USD)이며 STRATEGY scope에서는 무시됩니다."
                    + " 기간: range(메타 dateRangePresets) 또는 from·to, 함께 쓰면 400.")
    @GetMapping("/housing-benchmark")
    public BenchmarkComparisonResponse getHousingBenchmarkComparison(
            @AuthenticationPrincipal UUID userId,
            @RequestParam(defaultValue = "PORTFOLIO") BenchmarkScope scope,
            @RequestParam(required = false) UUID strategyId,
            @RequestParam(defaultValue = "USD") Currency currency,
            @RequestParam(defaultValue = "HOUSING") BenchmarkAssetType benchmarkType,
            @RequestParam(defaultValue = "1100000000") String regionCode,
            @RequestParam(required = false) EtfBenchmarkSymbol symbol,
            @ParameterObject DateRangeQuery period) {
        var bounds = period.resolve(LocalDate.now(clock));
        // 서비스도 동일 검증을 하지만 여기서 fast-fail — 잘못된 파라미터로 서비스·DB 조회를 타지 않도록 의도적 중복
        if (scope == BenchmarkScope.STRATEGY && strategyId == null) {
            throw new IllegalArgumentException("전략 비교에는 전략을 지정해야 합니다.");
        }
        if (scope == BenchmarkScope.PORTFOLIO && strategyId != null) {
            throw new IllegalArgumentException("포트폴리오 비교에는 전략을 지정할 수 없습니다.");
        }
        if (benchmarkType == BenchmarkAssetType.ETF) {
            if (symbol == null) {
                throw new IllegalArgumentException("ETF 비교에는 심볼이 필요합니다.");
            }
            return BenchmarkComparisonResponse.from(
                    benchmarkService.getEtfBenchmarkComparison(userId, scope, strategyId, currency, symbol, bounds.from(), bounds.to()));
        }
        if (regionCode == null || regionCode.isBlank()) {
            throw new IllegalArgumentException("지역 코드는 비어 있을 수 없습니다.");
        }
        return BenchmarkComparisonResponse.from(
                benchmarkService.getHousingBenchmarkComparison(
                        userId, scope, strategyId, currency, regionCode, bounds.from(), bounds.to()));
    }

    @Operation(summary = "KB 지역 5분위 가격 시계열",
            description = "KB 5분위 매매평균가격 원본 시계열 (regionCode 미지정 시 서울 기본값, 투자 성과와 무관). 기간: range(메타 dateRangePresets) 또는 from·to, 함께 쓰면 400.")
    @GetMapping("/housing-benchmark/series")
    public ResponseEntity<HousingBenchmarkSeriesResponse> getHousingBenchmarkSeries(
            @ParameterObject DateRangeQuery period,
            @RequestParam(required = false) String regionCode) {
        var bounds = period.resolve(LocalDate.now(clock));
        // 서비스도 동일 검증을 하지만 여기서 fast-fail — 잘못된 파라미터로 서비스·DB 조회를 타지 않도록 의도적 중복
        validateRange(bounds.from(), bounds.to());
        HousingBenchmarkSeriesResponse response = HousingBenchmarkSeriesResponse.from(benchmarkService.getHousingBenchmarkSeries(bounds.from(), bounds.to(), regionCode));
        return ResponseEntity.ok().cacheControl(HOUSING_BENCHMARK_CACHE).body(response);
    }

    @Operation(summary = "아파트 주간 매매가격지수 시계열",
            description = "KB Land 주간 아파트 매매가격지수 원본 시계열 (regionCode 미지정 시 서울 기본값, 투자 성과와 무관·비교 없음). 기간: range(메타 dateRangePresets) 또는 from·to, 함께 쓰면 400.")
    @GetMapping("/housing-benchmark/index-series")
    public ResponseEntity<HousingPriceIndexSeriesResponse> getHousingPriceIndexSeries(
            @ParameterObject DateRangeQuery period,
            @RequestParam(required = false) String regionCode) {
        var bounds = period.resolve(LocalDate.now(clock));
        // 서비스도 동일 검증을 하지만 여기서 fast-fail — 잘못된 파라미터로 서비스·DB 조회를 타지 않도록 의도적 중복
        validateRange(bounds.from(), bounds.to());
        HousingPriceIndexSeriesResponse response = HousingPriceIndexSeriesResponse.from(benchmarkService.getHousingPriceIndexSeries(bounds.from(), bounds.to(), regionCode));
        return ResponseEntity.ok().cacheControl(HOUSING_BENCHMARK_CACHE).body(response);
    }

    @Operation(summary = "ETF 원본 종가 시계열",
            description = "ETF(SPY/QQQ/QLD/IBIT/ETHA) 일별 종가 원본 시계열 (symbol 필수, 투자 성과와 무관·비교 없음). 기간: range(메타 dateRangePresets) 또는 from·to, 함께 쓰면 400.")
    @GetMapping("/housing-benchmark/etf-series")
    public ResponseEntity<EtfPriceSeriesResponse> getEtfPriceSeries(
            @ParameterObject DateRangeQuery period,
            @RequestParam(required = false) EtfBenchmarkSymbol symbol) {
        var bounds = period.resolve(LocalDate.now(clock));
        // 서비스도 동일 검증을 하지만 여기서 fast-fail — 잘못된 파라미터로 서비스·DB 조회를 타지 않도록 의도적 중복
        validateRange(bounds.from(), bounds.to());
        if (symbol == null) {
            throw new IllegalArgumentException("심볼이 필요합니다.");
        }
        EtfPriceSeriesResponse response = EtfPriceSeriesResponse.from(benchmarkService.getEtfPriceSeries(bounds.from(), bounds.to(), symbol));
        return ResponseEntity.ok().cacheControl(HOUSING_BENCHMARK_CACHE).body(response);
    }

    // from이 to 이후인 잘못된 범위 요청을 공통으로 거부 — 3개 시계열 엔드포인트가 동일 규칙 공유
    private static void validateRange(LocalDate from, LocalDate to) {
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("시작일은 종료일 이후일 수 없습니다.");
        }
    }

    @Operation(summary = "KB 지역 카탈로그",
            description = "아파트 벤치마크 비교(regionCode)에 사용 가능한 지역 코드·명 목록. "
                    + "5분위 시계열(`/housing-benchmark/series`)의 14개 지역은 이 목록(25개)의 부분집합이다.")
    @GetMapping("/housing-benchmark/regions")
    public ResponseEntity<HousingBenchmarkRegionsResponse> getHousingBenchmarkRegions() {
        HousingBenchmarkRegionsResponse response = HousingBenchmarkRegionsResponse.from(benchmarkService.getHousingBenchmarkRegions());
        return ResponseEntity.ok().cacheControl(HOUSING_BENCHMARK_CACHE).body(response);
    }
}
