package com.kista.tradingcore.matching.domain.model;


import com.kista.shared.kernel.Currency;
import java.math.BigDecimal;

import static java.math.RoundingMode.FLOOR;
import static java.math.RoundingMode.HALF_UP;
import com.kista.shared.kernel.StrategyTicker;

// 리버스모드(소진 후) 포지션 — 소진 발동 이후 사이클에서 별지점 기준 매수/매도 계산
public record ReverseModePosition(
        int holdings,                   // 현재 보유 수량
        BigDecimal avgPrice,            // 평단가
        BigDecimal deposit,             // 가용 잔금
        StrategyTicker ticker,         // 거래 종목
        int divisionCount,              // 분할 수 (20/30/40)
        BigDecimal starPointPrice       // 별지점 = 직전 5거래일 종가 평균 (null이면 계산 불가)
) {
    // 잔고 스냅샷 기반 생성 — 리버스모드 전용 필드(별지점)만 별도 전달
    public static ReverseModePosition of(AccountBalance balance, StrategyTicker ticker, int divisionCount,
                                         BigDecimal starPointPrice) {
        return new ReverseModePosition(balance.wholeShares(), balance.avgPrice(), balance.deposit(),
                ticker, divisionCount, starPointPrice);
    }

    // 매도 수량(첫날·예산 소진 MOC, 이후 LOC 공통) — 보유 ÷ (분할수/2) 내림. 20분할이면 보유/10, 40분할이면 보유/20
    public int calcSellQuantity() {
        return sellQuantity(holdings, divisionCount);
    }

    // static 헬퍼: 일반모드 최종회차 MOC(InfinitePosition.calcMocSellQuantity)와 공용
    static int sellQuantity(int holdings, int divisionCount) {
        int divisor = divisionCount / 2;
        return divisor > 0 ? holdings / divisor : 0;
    }

    // static 헬퍼: 쿼터매수 수량 = 쿼터 예산 ÷ 매수가(FLOOR) — 별지점 매수가와 가격 캡(InfiniteCycleOrderStrategy.capBuyOrders) 재산정 공용
    public static int quotaBuyQuantity(BigDecimal deposit, BigDecimal buyPrice) {
        return quotaBuyAmount(deposit).divide(buyPrice, 0, FLOOR).intValue();
    }

    private static BigDecimal quotaBuyAmount(BigDecimal deposit) {
        return deposit.divide(BigDecimal.valueOf(InfinitePosition.SELL_QUARTER_DIVISOR), Currency.USD.amountScale(), HALF_UP);
    }

    // 쿼터매수 수량 — 별지점 아래에서 매수: 별지점 - TICK_SIZE($0.01)
    // starPointPrice가 null이거나 0 이하이면 매수 불가 (0 반환)
    public int calcLocBuyQuantity() {
        if (starPointPrice == null || starPointPrice.compareTo(BigDecimal.ZERO) <= 0) return 0;
        BigDecimal buyPrice = starPointPrice.subtract(InfinitePosition.TICK_SIZE);
        if (buyPrice.compareTo(BigDecimal.ZERO) <= 0) return 0;
        return quotaBuyQuantity(deposit, buyPrice);
    }

    // 예산 소진 판정: 별지점은 계산됐지만(데이터 존재) 쿼터매수 예산으로 1주도 못 사는 경우
    // starPointPrice==null(별지점 데이터 미계산)은 별개 상태이므로 제외
    public boolean isQuotaBuyExhausted() {
        return starPointPrice != null && starPointPrice.compareTo(BigDecimal.ZERO) > 0
                && calcLocBuyQuantity() == 0;
    }

    // 리버스모드 종료 조건: 종가 > 평단 × (1 - targetProfitRate) — 원문은 '보다 커지면', 종가가 임계를 넘어 회복되면 일반모드로 복귀
    // 포지션 객체 없이 판단하는 static 헬퍼 — InfinitePosition.nextReverseMode가 사용
    public static boolean shouldExit(BigDecimal avgPrice, BigDecimal closingPrice, BigDecimal targetProfitRate) {
        if (closingPrice == null || avgPrice == null) return false;
        BigDecimal threshold = avgPrice.multiply(BigDecimal.ONE.subtract(targetProfitRate))
                .setScale(Currency.USD.amountScale(), HALF_UP);
        return closingPrice.compareTo(threshold) > 0;
    }
}
