package com.kista.api.admin.domain.model;

import com.kista.shared.kernel.StrategyCycleSeedType;
import com.kista.shared.kernel.StrategyStatus;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.Strategy;

import java.util.UUID;

// 관리자 화면의 전략 1건
public record StrategyResponse(
        UUID id,                            // PK
        UUID accountId,                     // FK → accounts.id
        StrategyType type,                  // 매매 전략 종류
        StrategyStatus status,              // 전략 실행 상태
        StrategyTicker ticker,              // 거래 종목
        StrategyCycleSeedType cycleSeedType // 사이클 종료 후 자동 재등록 정책
) {
    // 도메인 Strategy → 관리자 응답용 전략
    public static StrategyResponse from(Strategy s) {
        return new StrategyResponse(s.id(), s.accountId(), s.type(), s.status(), s.ticker(), s.cycleSeedType());
    }
}
