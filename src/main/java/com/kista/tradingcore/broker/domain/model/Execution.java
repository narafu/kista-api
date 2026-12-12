package com.kista.tradingcore.broker.domain.model;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.StrategyTicker;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.springframework.modulith.NamedInterface;

@NamedInterface("api")
public record Execution(
        LocalDate tradeDate,            // 체결일
        StrategyTicker ticker,                  // 종목 코드
        OrderDirection direction,       // 매수/매도 방향
        int quantity,                   // 체결 수량
        BigDecimal price,               // 체결 단가 (USD)
        BigDecimal amount,              // 체결 금액 (시장 통화) = price × quantity
        String externalOrderId          // 증권사 주문 번호 (증권사 주문번호)
) {
    // 관리자 수동 체결 보정용 — amount = price × quantity 내부 계산
    public static Execution ofManualFill(LocalDate tradeDate, StrategyTicker ticker, OrderDirection direction,
                                         int quantity, BigDecimal price, String externalOrderId) {
        return new Execution(tradeDate, ticker, direction, quantity, price,
                price.multiply(BigDecimal.valueOf(quantity)), externalOrderId);
    }
}
