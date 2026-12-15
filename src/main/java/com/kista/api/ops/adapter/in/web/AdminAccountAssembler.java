package com.kista.api.ops.adapter.in.web;

import com.kista.api.ops.adapter.in.web.dto.AdminAccountResponse;
import com.kista.api.ops.application.service.AdminAccountLedgerService;
import com.kista.api.ops.application.service.AdminQueryService;
import com.kista.api.ops.application.service.AdminService;
import com.kista.api.user.domain.model.UserSummary;
import com.kista.api.ops.domain.model.AccountSummaryResponse;
import com.kista.api.ops.domain.model.AdminAccountLedgers;
import com.kista.api.ops.domain.model.StrategyResponse;
import com.kista.tradingcore.trading.domain.model.AccountLedger;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

// 관리자 계좌 응답 조립 — 소유자 닉네임·전략 목록을 일괄 조회해 결합(계좌 목록·사용자별 계좌 공용)
final class AdminAccountAssembler {

    private AdminAccountAssembler() {}

    static List<AdminAccountResponse> toResponses(List<AccountSummaryResponse> accounts, AdminService adminUser, AdminQueryService adminQuery) {
        Map<UUID, UserSummary> userMap = UserSummaries.mapById(adminUser);
        Set<UUID> accountIds = accounts.stream().map(AccountSummaryResponse::id).collect(Collectors.toSet());
        Map<UUID, List<StrategyResponse>> strategyMap = adminQuery.listStrategiesByAccountIds(accountIds);
        return accounts.stream()
                .map(a -> AdminAccountResponse.from(a, userMap.get(a.userId()), strategyMap.getOrDefault(a.id(), List.of())))
                .toList();
    }

    // 계좌 목록 전용 — 전략·원장 합계·전략별 원장까지 일괄 조회해 결합(사용자별 계좌 드롭다운은 원장이 필요 없어 toResponses)
    static List<AdminAccountResponse> toResponsesWithLedger(List<AccountSummaryResponse> accounts, AdminService adminUser,
                                                            AdminAccountLedgerService ledgerService) {
        Map<UUID, UserSummary> userMap = UserSummaries.mapById(adminUser);
        AdminAccountLedgers loaded = ledgerService.load(accounts);
        return accounts.stream()
                .map(a -> {
                    AccountLedger ledger = loaded.ledgers().get(a.id());
                    return ledger == null // load()는 계좌마다 원장을 만들어 두지만 방어적으로 원장 없는 응답으로 둔다
                            ? AdminAccountResponse.from(a, userMap.get(a.userId()), loaded.strategiesOf(a.id()))
                            : AdminAccountResponse.from(a, userMap.get(a.userId()), loaded.strategiesOf(a.id()), ledger);
                })
                .toList();
    }
}
