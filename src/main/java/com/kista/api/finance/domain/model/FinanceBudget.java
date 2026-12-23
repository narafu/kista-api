package com.kista.api.finance.domain.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record FinanceBudget(
        UUID id,               // PK
        UUID groupId,          // FK → finance_groups.id, null이면 개인 예산
        UUID categoryId,       // FK → finance_categories.id
        UUID userId,           // FK → users.id, 소유자
        LocalDate applyStartDate,
        LocalDate applyEndDate, // null이면 무기한
        long amount,            // 월 할당 예산, 원화 정수
        Instant createdAt       // DB created_at, 신규 등록 시 null
) implements GroupShareable<FinanceBudget> {
    @Override
    public String kindLabel() {
        return "예산";
    }

    @Override
    public FinanceBudget withGroupId(UUID groupId) {
        return new FinanceBudget(id, groupId, categoryId, userId, applyStartDate, applyEndDate, amount, createdAt);
    }

    // 수정: 식별자·소유(id·groupId·userId)와 createdAt은 그대로 두고 커맨드의 입력 필드만 바꾼 사본
    public FinanceBudget with(FinanceBudgetCommand command) {
        return new FinanceBudget(id, groupId, command.categoryId(), userId,
                command.applyStartDate(), command.applyEndDate(), command.amount(), createdAt);
    }

    // 기간 겹침 자동조정(트림): 종료일만 바꾼 사본
    public FinanceBudget withApplyEndDate(LocalDate applyEndDate) {
        return new FinanceBudget(id, groupId, categoryId, userId, applyStartDate, applyEndDate, amount, createdAt);
    }

    // finance_budgets_group_no_overlap/finance_budgets_personal_no_overlap EXCLUDE 제약 위반을
    // FinanceBudgetStore가 이 예외로 변환 → 컨트롤러에서 409 매핑
    public static class OverlappingPeriodException extends RuntimeException {
        public OverlappingPeriodException(String message) {
            super(message);
        }
    }
}
