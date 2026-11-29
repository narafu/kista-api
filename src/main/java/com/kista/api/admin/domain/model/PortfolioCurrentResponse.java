package com.kista.api.admin.domain.model;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.stats.domain.model.PortfolioPosition;
import com.kista.tradingcore.trading.domain.model.CyclePositionHistoryEntry;

import java.math.BigDecimal;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

// 전략별 현재 포트폴리오 현황 1건 — 텔레그램 /status 표시용
@NullMarked // 이 패키지에는 NullMarked 기본값이 없어 타입마다 non-null 기본을 건다
public record PortfolioCurrentResponse(
        @Nullable StrategyType strategyType,  // 전략 유형
        @Nullable StrategyTicker ticker,      // 거래 종목
        Currency currency,          // 계좌 통화 (USD·KRW)
        BigDecimal holdings,        // 보유 수량
        @Nullable BigDecimal avgPrice,        // 평단가
        BigDecimal deposit,         // 예수금 (계좌 통화)
        @Nullable BigDecimal closingPrice     // 종가
) {
    // 도메인 PortfolioPosition → 현황 1건
    public static PortfolioCurrentResponse from(PortfolioPosition p) {
        CyclePositionHistoryEntry e = p.position();
        return new PortfolioCurrentResponse(e.strategyType(), e.ticker(), p.currency(),
                e.holdings(), e.avgPrice(), e.deposit(), e.closingPrice());
    }
}
