package com.kista.tradingcore.stats.adapter.in.web;

import com.kista.tradingcore.stats.adapter.in.web.dto.*;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.stats.application.service.AccountStatisticsService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Tag(name = "통계", description = "계좌별 손익·체결·잔고·증거금·현재가 조회 (Toss·Meritz 증권사 자동 분기)")
@RestController
@RequestMapping("/api/accounts/{accountId}")
@RequiredArgsConstructor
public class StatisticsController {

    private final AccountStatisticsService accountStatistics;

    // 증권사 기준 잔고 조회 — 계좌 증권사(메리츠·토스·모의) 어댑터 경유, 계좌 상세가 읽는 예수금·평가금만
    @Operation(summary = "증권사 기준 잔고 조회", description = "계좌의 증권사(메리츠·토스·모의)에서 달러 예수금·원화 예수금·달러 평가금을 조회합니다. "
            + "메리츠 예수금은 외화추정예수금과 원화 기준 예수금, 토스는 USD·KRW 매수가능금액입니다. 원화는 달러로 환산하지 않습니다. "
            + "현재가를 모르는 종목이 있으면 평가금(posEvalUsd)은 null이고 예수금은 그대로 내립니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공"),
            @ApiResponse(responseCode = "403", description = "내 계좌가 아님"),
            @ApiResponse(responseCode = "404", description = "계좌를 찾을 수 없음"),
            @ApiResponse(responseCode = "422", description = "증권사 키가 유효하지 않거나 권한 부족"),
            @ApiResponse(responseCode = "429", description = "증권사 호출 한도 초과"),
            @ApiResponse(responseCode = "502", description = "증권사 호출의 예상 밖 실패(BROKER_CALL_FAILED)"),
            @ApiResponse(responseCode = "503", description = "증권사 API 장애")
    })
    @GetMapping("/portfolio")
    public PortfolioSummaryResponse getPresentBalance(
            @Parameter(description = "계좌 ID", example = "a1b2c3d4-e5f6-7890-abcd-ef1234567890")
            @PathVariable UUID accountId,
            @AuthenticationPrincipal UUID userId) {
        return PortfolioSummaryResponse.from(accountStatistics.getPresentBalance(accountId, userId));
    }

    // 복수 종목 전일종가 조회 — 전략 생성 화면 최소 시드 기준가와 동일 소스로 통일 (전략 등록 후 실제 첫 주문도 holdings=0이면 전일종가 사용)
    @Operation(
            summary = "복수 종목 전일종가 조회",
            description = "최대 10개 종목의 전일종가를 단일 호출로 조회 (전략 생성 시 최소 투자금 산정 기준). tickers는 TQQQ/SOXL/USD 중 1~10개."
    )
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공"),
            @ApiResponse(responseCode = "400", description = "tickers 1~10개 필요 또는 유효하지 않은 종목"),
            @ApiResponse(responseCode = "403", description = "내 계좌가 아님"),
            @ApiResponse(responseCode = "404", description = "계좌를 찾을 수 없음"),
            @ApiResponse(responseCode = "503", description = "브로커 API 호출 실패")
    })
    @GetMapping("/prices")
    public MultiPriceResponse getPrices(
            @Parameter(description = "계좌 ID", example = "a1b2c3d4-e5f6-7890-abcd-ef1234567890")
            @PathVariable UUID accountId,
            @AuthenticationPrincipal UUID userId,
            @Parameter(description = "조회할 종목 코드 목록 (TQQQ/SOXL/USD)", example = "TQQQ,SOXL,USD")
            @RequestParam List<StrategyTicker> tickers) {
        List<StrategyTicker> distinct = tickers.stream().distinct().toList();
        if (distinct.isEmpty() || distinct.size() > 10) {
            throw new IllegalArgumentException("tickers는 1~10개여야 합니다"); // ProblemDetailExceptionHandler → 400
        }
        Map<StrategyTicker, BigDecimal> result = accountStatistics.getPrices(accountId, userId, distinct);
        return MultiPriceResponse.from(result);
    }

}
