package com.kista.api.ops.domain.model;

import com.kista.tradingcore.trading.domain.model.AccountLedger;
import org.jspecify.annotations.NullMarked;

import java.util.List;
import java.util.Map;
import java.util.UUID;

// 관리자 계좌 목록 한 페이지의 전략과 원장 — 계좌 ID로 찾는다
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다
public record AdminAccountLedgers(
        Map<UUID, List<StrategyResponse>> strategies, // 계좌 ID → 전략 (표시 순서)
        Map<UUID, AccountLedger> ledgers               // 계좌 ID → 원장 합계·전략별 원장
) {
    public AdminAccountLedgers {
        strategies = Map.copyOf(strategies);
        ledgers = Map.copyOf(ledgers);
    }

    public List<StrategyResponse> strategiesOf(UUID accountId) {
        return strategies.getOrDefault(accountId, List.of());
    }
}
