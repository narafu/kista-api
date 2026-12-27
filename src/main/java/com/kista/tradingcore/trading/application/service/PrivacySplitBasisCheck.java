package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// PRIVACY 기준표가 분할 뒤 값으로 적혔는지 판정한다(순수 계산)
final class PrivacySplitBasisCheck {

    private PrivacySplitBasisCheck() {}

    // beforeSplit: 분할 첫 거래일 전의 마지막 기준표, adjustedPrevClose: 분할 뒤 기준의 전일 종가. 어느 쪽인지 가릴 수 없으면 false
    static boolean matches(PrivacyTradeBase base, @Nullable PrivacyTradeBase beforeSplit, BigDecimal adjustedPrevClose, SplitRatio ratio) {
        // 주문 가격 — 각 종가에 가장 가까운 가격끼리 비교한다(표에는 종가에서 먼 가격도 섞여 있다)
        if (nearestDistance(base, adjustedPrevClose) >= nearestDistance(base, ratio.multiply(adjustedPrevClose))) return false;
        // 평단 — 같은 사이클에서 보유가 이어질 때만 직전 표와 비교할 수 있다
        if (beforeSplit == null || base.holdings() == 0 || beforeSplit.holdings() == 0
                || base.currentCycleStart().compareTo(beforeSplit.currentCycleStart()) != 0) return true;
        return distance(base.avgPrice(), ratio.divide(beforeSplit.avgPrice())) < distance(base.avgPrice(), beforeSplit.avgPrice());
    }

    private static double nearestDistance(PrivacyTradeBase base, BigDecimal close) {
        return base.trades().stream().mapToDouble(trade -> distance(trade.price(), close)).min().orElse(Double.POSITIVE_INFINITY);
    }

    // 비율 거리 |ln(가격 ÷ 기준)| — 2배와 절반이 같은 거리다
    private static double distance(BigDecimal price, BigDecimal reference) {
        return Math.abs(Math.log(price.doubleValue() / reference.doubleValue()));
    }
}
