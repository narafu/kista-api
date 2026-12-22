package com.kista.api.finance.domain.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record FinanceTransaction(
        UUID id,               // PK
        UUID groupId,          // FK → finance_groups.id, null이면 개인 소유
        UUID categoryId,       // FK → finance_categories.id
        UUID userId,           // 소유자(입력자) — 개인/그룹 탭 필터 기준
        LocalDate transactionDate,
        long amount,            // 원화 정수 절대값. 부호는 FinanceCategory.Type.sign이 SSOT
        String memo,            // null 허용
        Instant createdAt       // DB created_at, 신규 등록 시 null
) implements GroupShareable<FinanceTransaction> {
    @Override
    public String kindLabel() {
        return "거래내역";
    }

    @Override
    public FinanceTransaction withGroupId(UUID groupId) {
        return new FinanceTransaction(id, groupId, categoryId, userId, transactionDate, amount, memo, createdAt);
    }

    // 수정: 식별자·소유(id·groupId·userId)와 createdAt은 그대로 두고 커맨드의 입력 필드만 바꾼 사본
    public FinanceTransaction with(FinanceTransactionCommand command) {
        return new FinanceTransaction(id, groupId, command.categoryId(), userId,
                command.transactionDate(), command.amount(), command.memo(), createdAt);
    }
}
