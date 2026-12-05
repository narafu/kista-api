package com.kista.api.admin.domain.model;

import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.domain.model.ManualTradeCorrectionResult;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

// 관리자 수동 체결 보정 결과 요약
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다
public record TradeCorrectionResponse(
        UUID userId,                    // 대상 사용자
        UUID accountId,                 // 대상 계좌
        UUID strategyId,                // 대상 전략
        int processedCount,             // 처리된 체결 건수
        BigDecimal finalHoldings,       // 보정 후 보유 수량
        @Nullable BigDecimal finalAvgPrice,       // 보정 후 평단가
        BigDecimal finalDeposit,     // 보정 후 예수금(USD)
        StrategyStatus strategyStatus,  // 보정 후 전략 상태
        boolean cycleEnded,             // 보정으로 사이클이 종료됐는지
        @Nullable LocalDate cycleEndDate          // 사이클 종료일 (cycleEnded=false면 null)
) {
    // 보정 결과 도메인 → 응답
    public static TradeCorrectionResponse from(ManualTradeCorrectionResult r) {
        return new TradeCorrectionResponse(r.userId(), r.accountId(), r.strategyId(), r.processedCount(),
                r.finalHoldings(), r.finalAvgPrice(), r.finalDeposit(), r.strategyStatus(),
                r.cycleEnded(), r.cycleEndDate());
    }
}
