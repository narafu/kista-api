package com.kista.api.admin.adapter.out.internal;

import com.kista.api.admin.application.port.output.AccountQueryPort;
import com.kista.api.admin.domain.model.AdminAccountQuery;
import com.kista.shared.contract.account.AccountSummaryResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;

@Component
@RequiredArgsConstructor
class AccountQueryHttpAdapter implements AccountQueryPort {

    private final RestClient internalApiRestClient;

    @Override
    public List<AccountSummaryResponse> findAll() {
        return internalApiRestClient.get()
                .uri("/api/internal/accounts")
                .retrieve().body(new ParameterizedTypeReference<List<AccountSummaryResponse>>() {});
    }

    @Override
    public List<AccountSummaryResponse> findPage(AdminAccountQuery q) {
        return internalApiRestClient.get()
                .uri(b -> {
                    b.path("/api/internal/accounts");
                    // 값이 있는 필터·커서만 실어 보낸다
                    if (q.userId() != null) b.queryParam("userId", q.userId());
                    if (q.broker() != null) b.queryParam("broker", q.broker());
                    if (q.strategyType() != null) b.queryParam("strategyType", q.strategyType());
                    if (q.from() != null) b.queryParam("from", q.from());
                    if (q.to() != null) b.queryParam("to", q.to());
                    if (q.after() != null) {
                        b.queryParam("cursorCreatedAt", q.after().createdAt()).queryParam("cursorId", q.after().id());
                    }
                    if (q.limit() != null) b.queryParam("limit", q.limit());
                    return b.build();
                })
                .retrieve().body(new ParameterizedTypeReference<List<AccountSummaryResponse>>() {});
    }

    @Override
    public long countAll() {
        Long count = internalApiRestClient.get()
                .uri("/api/internal/accounts/count")
                .retrieve()
                .body(Long.class);
        return count != null ? count : 0L;
    }
}
