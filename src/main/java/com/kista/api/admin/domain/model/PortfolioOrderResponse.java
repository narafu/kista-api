package com.kista.api.admin.domain.model;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.stats.domain.model.PortfolioOrder;
import com.kista.tradingcore.trading.domain.model.Order;
import org.jspecify.annotations.NullMarked;

import java.math.BigDecimal;
import java.time.LocalDate;

// 거래 내역 1건 — 텔레그램 /history 표시용
@NullMarked // 이 패키지에는 NullMarked 기본값이 없어 타입마다 non-null 기본을 건다
public record PortfolioOrderResponse(
        LocalDate tradeDate,        // 거래일
        StrategyTicker ticker,      // 거래 종목
        OrderDirection direction,   // 매매 방향
        OrderType orderType,        // 주문 유형
        BigDecimal quantity,        // 주문 수량 (정수 값)
        BigDecimal price,           // 주문 가격
        Currency currency           // 계좌 통화 (USD·KRW)
) {
    // 도메인 PortfolioOrder → 거래 내역 1건
    public static PortfolioOrderResponse from(PortfolioOrder p) {
        Order o = p.order();
        return new PortfolioOrderResponse(o.tradeDate(), o.ticker(), o.direction(), o.orderType(), o.quantity(), o.price(), p.currency());
    }
}
