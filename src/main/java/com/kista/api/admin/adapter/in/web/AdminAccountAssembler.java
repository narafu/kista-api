package com.kista.api.admin.adapter.in.web;

import com.kista.api.admin.adapter.in.web.dto.AdminAccountResponse;
import com.kista.api.admin.application.service.AdminQueryService;
import com.kista.api.admin.application.service.AdminService;
import com.kista.api.user.domain.model.UserSummary;
import com.kista.shared.contract.account.AccountSummaryResponse;
import com.kista.shared.contract.trading.StrategyResponse;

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
}
