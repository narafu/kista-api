package com.kista.api.finance.domain.model;

// 등록·수정 공용
public record FinanceAccountCommand(
        FinanceAccount.Type accountType,
        String name,
        String accountNo, // null 허용
        String memo,       // null 허용
        String institution, // 기관, null 허용
        String owner        // 소유자, null 허용
) {
    // 계좌명 앞뒤 공백 제거(L13) — 입력 경로와 무관한 한 곳
    public FinanceAccountCommand {
        name = name == null ? null : name.strip();
    }
}
