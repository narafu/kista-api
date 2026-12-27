package com.kista.tradingcore.trading.domain.model;


import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;
import com.kista.shared.kernel.Quantities;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;

// cycle_position + strategy_cycle + strategy join 조회 결과 (계좌·사이클 기준 이력 조회 전용)
public record CyclePositionHistoryEntry(
        UUID id,
        UUID accountId,           // strategy.accountId (전략 없으면 null)
        StrategyTicker ticker,    // strategy.ticker
        StrategyType strategyType, // strategy.type (전략 없으면 null)
        BigDecimal deposit,     // 통합주문가능금액
        BigDecimal closingPrice,   // 종가 (null 가능)
        BigDecimal avgPrice,       // 평균 매입 단가 (holdings=0이면 null)
        BigDecimal holdings,             // 보유 수량
        Instant createdAt,         // 기록 시각
        boolean splitConversion    // 주식분할 반영이 추가한 환산 행
) {
    public CyclePositionHistoryEntry {
        holdings = Quantities.normalize(holdings); // numeric(20,8) 꼬리 0 제거
    }
}
