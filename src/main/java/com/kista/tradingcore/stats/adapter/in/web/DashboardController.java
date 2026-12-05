package com.kista.tradingcore.stats.adapter.in.web;

import com.kista.tradingcore.stats.adapter.in.web.dto.CycleHistoryResponse;
import com.kista.shared.platform.web.DateRangeQuery;
import org.springdoc.core.annotations.ParameterObject;
import java.time.Clock;
import com.kista.tradingcore.stats.adapter.in.web.dto.DailyTransactionResponse;
import com.kista.tradingcore.stats.application.service.AccountStatisticsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.UUID;

@Tag(name = "대시보드", description = "사이클 이력 조회")
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class DashboardController {

    private final AccountStatisticsService accountStatistics;
    private final Clock clock; // 기간 프리셋 환산용 KST 오늘

    // 사이클 이력 (DB 기반, 커서 페이지네이션)
    @Operation(summary = "사이클 이력 조회", description = "[페이지형] DB의 strategy_cycle 기반 계좌 거래 이력 조회. 정렬: 기록 시각 내림차순, id 내림차순. from·to는 기록일(KST, 둘 다 포함) 필터이며 to는 모든 페이지에 적용된다. 기간: range(메타 dateRangePresets) 또는 from·to, 함께 쓰면 400. cursor는 이전 응답의 nextCursor(불투명 값)를 그대로 넘긴다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공"),
            @ApiResponse(responseCode = "403", description = "내 계좌가 아님"),
            @ApiResponse(responseCode = "404", description = "계좌를 찾을 수 없음")
    })
    @GetMapping("/accounts/{accountId}/cycle-history")
    public CursorPage<CycleHistoryResponse> getCycleHistory(
            @PathVariable UUID accountId,
            @AuthenticationPrincipal UUID userId,
            @ParameterObject DateRangeQuery period,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer size) {
        // size 기본값·상한은 PageQuery가 정하고, 커서 해석은 서비스가 한다
        var bounds = period.resolve(LocalDate.now(clock));
        return accountStatistics.getByAccount(accountId, userId, bounds.from(), bounds.to(), PageQuery.of(cursor, size))
                .map(CycleHistoryResponse::from);
    }

    // 유저 스코프 일별 거래내역 (대시보드 위젯용 — 계좌별 개별 조회 대신 1회 배치 조회)
    @Operation(summary = "유저 스코프 일별 거래내역 조회", description = "[전량형: 기간 필수, 최대 92일] 지정 기간(from·to 둘 다 포함, 최대 92일) 동안 요청자가 보유한 전체 계좌의 체결 내역을 계좌 구분 없이 합쳐 반환.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공")
    })
    @GetMapping("/daily-trades")
    public DailyTransactionResponse getDailyTransactions(
            @AuthenticationPrincipal UUID userId,
            @Parameter(description = "조회 시작일", example = "2025-01-01")
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @Parameter(description = "조회 종료일", example = "2025-01-31")
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return DailyTransactionResponse.from(accountStatistics.getDailyTransactionsForUser(userId, from, to));
    }
}
