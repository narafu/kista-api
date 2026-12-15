package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.matching.domain.model.DcaStrategyConfig;

import java.math.BigDecimal;
import java.time.LocalDate;

// DCA 백테스트 입력 — 규칙 목록·현금 흐름 방식이 있어 기존 BacktestCommand(쿼리 파라미터 기반)와 분리했다
// 값 유효성 검증은 서비스(API 경계) 책임이고 이 record는 입력을 그대로 담는다
public record DcaBacktestCommand(
        StrategyTicker ticker,          // 거래 종목
        LocalDate from,                 // 시뮬레이션 시작일
        LocalDate to,                   // 시뮬레이션 종료일
        BigDecimal seed,                // 시작 예수금 (USD, null=0)
        Integer initialHoldings,        // 시작 보유 수량 (null/0이면 빈 포지션)
        BigDecimal initialAvgPrice,     // 시작 평단가 (initialHoldings>0이면 필수)
        DcaCashFlowMode cashFlowMode,   // 현금 흐름 방식 (null이면 회차마다 입금)
        DcaStrategyConfig config        // 규칙 1~10개 — ruleKey는 요청 DTO가 입력 순서로 "rule-N"을 붙인다
) {
    // 미입력이면 회차마다 입금 — 적립식의 보통 의미(사용자 결정 2026-12-15)
    public DcaCashFlowMode cashFlowModeOrDefault() {
        return cashFlowMode != null ? cashFlowMode : DcaCashFlowMode.DEPOSIT_PER_ROUND;
    }

    // seed 미입력(null) 시 0 취급
    public BigDecimal seedOrZero() {
        return seed != null ? seed : BigDecimal.ZERO;
    }

    // 시작 보유 수량 — 미입력이면 0
    public int holdingsOrZero() {
        return initialHoldings != null ? initialHoldings : 0;
    }
}
