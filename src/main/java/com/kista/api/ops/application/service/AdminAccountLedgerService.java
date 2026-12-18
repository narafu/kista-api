package com.kista.api.ops.application.service;

import com.kista.api.ops.domain.model.AccountSummaryResponse;
import com.kista.api.ops.domain.model.AdminAccountLedgers;
import com.kista.api.ops.domain.model.StrategyResponse;
import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.application.service.AccountLedgerTotalsService;
import com.kista.tradingcore.trading.domain.model.Strategy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

// 관리자 계좌 목록의 전략·원장 일괄 조회 — 페이지 계좌 수와 무관하게 전략 1번, 최신 사이클·원장 2번, 시세 1번
// 시세 조회(외부 호출)가 있어 @Transactional을 붙이지 않는다(읽기 포트가 각자 트랜잭션)
@Service
@RequiredArgsConstructor
public class AdminAccountLedgerService {

    private final StrategyPort strategyPort;                     // trading-core 전략 조회
    private final AccountLedgerTotalsService ledgerTotalsService; // trading-core 원장 합산

    public AdminAccountLedgers load(List<AccountSummaryResponse> accounts) {
        if (accounts.isEmpty()) return new AdminAccountLedgers(Map.of(), Map.of());
        Map<UUID, Currency> currencyByAccountId = new LinkedHashMap<>();
        accounts.forEach(a -> currencyByAccountId.put(a.id(), a.broker().getCurrency())); // 계좌 통화 — 반올림 scale 기준
        Map<UUID, List<Strategy>> strategiesByAccountId = strategyPort.findByAccountIds(currencyByAccountId.keySet());
        Map<UUID, List<StrategyResponse>> strategies = strategiesByAccountId.entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().stream().map(StrategyResponse::from).toList()));
        return new AdminAccountLedgers(strategies, ledgerTotalsService.ledgersOf(strategiesByAccountId, currencyByAccountId));
    }
}
