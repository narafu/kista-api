package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.kernel.DcaSkipReason;

import java.math.BigDecimal;
import java.util.List;

// DCA 백테스트 전용 집계 — 회차·체결·건너뜀과 원금 대비 수익률
public record DcaBacktestStats(
        DcaCashFlowMode cashFlowMode,      // 적용한 현금 흐름 방식
        BigDecimal principalReturnRate,    // 원금 대비 수익률 = (최종 자산 − 원금) ÷ 원금 (0.15 = +15%), 원금 0이면 null
        BigDecimal totalDeposited,         // 회차마다 입금한 금액 합계 (시작 예수금 제외, 부족분 충전 포함)
        BigDecimal endingCash,             // 마지막 날 남은 예수금 — 조건 미충족 회차 입금·매도 대금이 쌓인 현금
        BigDecimal totalBuyAmount,         // 매수 체결 금액 합계
        int totalBuyQuantity,              // 매수 체결 수량 합계
        BigDecimal averageBuyPrice,        // 평균 매입 단가 = 매수 금액 ÷ 매수 수량, 매수 없으면 null
        int roundCount,                    // 판정 건수 = 실행일이 된 규칙 수 누계 (주문 + 건너뜀)
        int orderedCount,                  // 낸 주문 수
        int filledCount,                   // 체결된 주문 수
        int unfilledCount,                 // 체결 가격이 캡 지정가를 넘어 체결되지 않은 주문 수(MOC 매수)
        List<SkipCount> skips,             // 건너뜀 사유별 건수 (건수 있는 사유만)
        List<RuleStats> rules              // 규칙별 집계 (입력 순서)
) {
    public DcaBacktestStats {
        skips = List.copyOf(skips);
        rules = List.copyOf(rules);
    }

    // 건너뜀 사유 1건
    public record SkipCount(DcaSkipReason reason, int count) {}

    // 규칙 1개 집계 — ruleNumber는 요청 규칙 순번(1부터)
    public record RuleStats(int ruleNumber, int orderedCount, int filledCount, int skippedCount) {}
}
