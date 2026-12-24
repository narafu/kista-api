package com.kista.tradingcore.trading.application.event;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;

import java.util.UUID;

// 예수금·보유 수량 부족 사용자 알림
public record InsufficientBalanceEvent(UUID userId, UUID accountId, String accountNickname,
                                        StrategyTicker ticker, StrategyType strategyType,
                                        int failedCount, boolean partiallyPlaced,
                                        OrderDirection direction) { // failedCount>0: 증권사 잔고·수량 부족 거절 건수(direction 방향), 0: 원장 상한 거절(BUY)
    // 원장 상한 거절(BUY, 증권사 거절 건수 0)
    public static InsufficientBalanceEvent ledgerRejected(UUID userId, UUID accountId, String accountNickname,
                                                          StrategyTicker ticker, StrategyType strategyType) {
        return new InsufficientBalanceEvent(userId, accountId, accountNickname, ticker, strategyType, 0, false, OrderDirection.BUY);
    }

    // 증권사 잔고·수량 부족 거절(failedCount건, 같은 방향 일부 접수 여부)
    public static InsufficientBalanceEvent brokerRejected(UUID userId, UUID accountId, String accountNickname,
                                                          StrategyTicker ticker, StrategyType strategyType,
                                                          int failedCount, boolean partiallyPlaced, OrderDirection direction) {
        return new InsufficientBalanceEvent(userId, accountId, accountNickname, ticker, strategyType,
                failedCount, partiallyPlaced, direction);
    }
}
