package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.matching.domain.model.AccountBalance;

import java.math.BigDecimal;
import java.time.LocalDate;

// 백테스트 체결 1건 — FillSimulator가 만들고 BacktestKind가 잔고에 반영한다(AccountBalance.Fill 그대로)
// 실물 주문번호가 없으므로 어느 주문의 체결인지는 계획 주문 leg(orderLeg)로 남긴다(DCA 규칙별 집계 키)
record SimulatedFill(
        LocalDate date,           // 체결 세션
        OrderDirection direction, // 매수/매도
        int shares,               // 체결 수량(정수 주)
        BigDecimal price,         // 체결가
        String orderLeg           // 계획 주문 leg
) implements AccountBalance.Fill {

    @Override
    public BigDecimal quantity() {
        return BigDecimal.valueOf(shares);
    }

    // 체결 금액 = 체결가 × 수량 (반올림 없음 — 원장 재계산이 자릿수를 정한다)
    @Override
    public BigDecimal amount() {
        return price.multiply(BigDecimal.valueOf(shares));
    }
}
