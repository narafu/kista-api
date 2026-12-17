package com.kista.api.ops.domain.model;

import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.Strategy;

import java.util.UUID;
import org.jspecify.annotations.NullMarked;

// 관리자 화면의 전략 1건
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다
public record StrategyResponse(
        UUID id,                            // PK
        UUID accountId,                     // FK → accounts.id
        StrategyType type,                  // 매매 전략 종류
        StrategyStatus status,              // 전략 실행 상태
        StrategyTicker ticker,              // 거래 종목
        CycleRestartPolicy cycleRestart // 사이클 종료 후 재시작 정책(자동 시작·재투자 비율)
) {
    // 도메인 Strategy → 관리자 응답용 전략
    public static StrategyResponse from(Strategy s) {
        return new StrategyResponse(s.id(), s.accountId(), s.type(), s.status(), s.ticker(), s.cycleRestart());
    }
}
