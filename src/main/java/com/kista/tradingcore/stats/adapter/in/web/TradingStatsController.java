package com.kista.tradingcore.stats.adapter.in.web;

import com.kista.tradingcore.stats.application.service.CyclePerformanceService;
import com.kista.tradingcore.stats.application.service.EquityCurveService;
import com.kista.tradingcore.stats.application.service.StatsSummaryService;
import com.kista.shared.platform.web.DateRangeQuery;
import org.springdoc.core.annotations.ParameterObject;
import java.time.Clock;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import com.kista.tradingcore.stats.adapter.in.web.dto.CyclePerformanceResponse;
import com.kista.tradingcore.stats.adapter.in.web.dto.EquityCurveResponse;
import com.kista.tradingcore.stats.adapter.in.web.dto.StatsSummaryResponse;
import com.kista.tradingcore.stats.domain.model.CycleStatusFilter;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.UUID;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;

// 사용자 통계 중 trading 소유 부분(실현·미실현 손익 요약/누적 자산 곡선/사이클 성과 목록) —
// housing/ETF 벤치마크 비교는 api의 BenchmarkController(com.kista.api.benchmark)가 계속 소유한다.
// 같은 "/api/stats" prefix를 두 컨트롤러가 sub-path로 나눠 갖는다(경로 충돌 없음).
@Tag(name = "통계", description = "사용자 전략 수익 통계 (DB 근사 집계)")
@RestController
@RequestMapping("/api/stats")
@RequiredArgsConstructor
class TradingStatsController {

    private final StatsSummaryService statsSummary;
    private final EquityCurveService equityCurve;
    private final CyclePerformanceService cyclePerformance;
    private final Clock clock; // 기간 프리셋 환산용 KST 오늘

    @Operation(summary = "수익 통계 요약", description = "실현·미실현 손익과 전략 타입별 사이클 성과 집계.")
    @GetMapping("/summary")
    public StatsSummaryResponse getSummary(@AuthenticationPrincipal UUID userId,
                                             @RequestParam(defaultValue = "USD") Currency currency) {
        return StatsSummaryResponse.from(statsSummary.getSummary(userId, currency));
    }

    @Operation(summary = "누적 자산 곡선", description = "일별 전략 운용 자산·원금. 기간: range(메타 dateRangePresets) 또는 from·to, 함께 쓰면 400.")
    @GetMapping("/equity-curve")
    public EquityCurveResponse getEquityCurve(
            @AuthenticationPrincipal UUID userId,
            @RequestParam(defaultValue = "USD") Currency currency,
            @RequestParam(required = false) StrategyType type,
            @ParameterObject DateRangeQuery period) {
        var bounds = period.resolve(LocalDate.now(clock));
        return EquityCurveResponse.from(equityCurve.getEquityCurve(userId, currency, type, bounds.from(), bounds.to()));
    }

    @Operation(summary = "사이클 성과 목록",
            description = "[페이지형] 종료·진행 중 사이클의 손익/수익률/소요일. 정렬: 사이클 생성 시각 내림차순, id 내림차순. type/accountId/ticker/status는 AND 조합(status 생략 시 전체), 타 사용자 accountId는 빈 결과. cursor는 이전 응답의 nextCursor(불투명 값)를 그대로 넘긴다.")
    @GetMapping("/cycles")
    public CursorPage<CyclePerformanceResponse> getCycles(
            @AuthenticationPrincipal UUID userId,
            @RequestParam(required = false) StrategyType type,
            @RequestParam(required = false) UUID accountId,
            @RequestParam(required = false) StrategyTicker ticker,
            @RequestParam(required = false) CycleStatusFilter status,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer size) {
        return cyclePerformance.getCyclePerformances(userId, type, accountId, ticker, status, PageQuery.of(cursor, size))
                .map(CyclePerformanceResponse::from);
    }
}
