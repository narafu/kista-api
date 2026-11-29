package com.kista.api.admin.application.port.output;

import com.kista.api.admin.domain.model.AdminAccountQuery;
import com.kista.shared.contract.account.AccountSummaryResponse;

import java.util.List;

// admin이 정의하는 account 조회 포트 — AccountQueryHttpAdapter가 내부 API로 구현
public interface AccountQueryPort {
    List<AccountSummaryResponse> findAll(); // 전량 — 매핑·이상징후 등 내부 소비용
    List<AccountSummaryResponse> findPage(AdminAccountQuery query); // 필터·keyset 조회
    long countAll(); // 전체 계좌 수 — AdminQueryService.getStats() 소비
}
