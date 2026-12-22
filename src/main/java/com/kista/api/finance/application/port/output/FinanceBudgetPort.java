package com.kista.api.finance.application.port.output;

import com.kista.api.finance.domain.model.FinanceBudget;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.GroupHandover;

import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

public interface FinanceBudgetPort {
    // categoryId/date는 선택적 필터 — null이면 무시. date 지정 시 그 날짜에 유효한(기간 포함) 예산만.
    // scope.groupId()는 무그룹 유저면 null(개인 예산만 조회).
    List<FinanceBudget> findMyScope(FinanceScope scope, UUID categoryId, LocalDate date);

    // 생성 대상 장부의 같은 categoryId 예산 중 [startDate, endDate]와 겹치는 것 — groupId가 있으면 그 그룹 예산끼리,
    // null이면 userId의 개인 예산끼리(그룹 예산 생성이 개인 예산을 자르거나 지우지 않는다).
    // endDate=null이면 무기한 새 예산 — 시작일 이후 전부와 겹침 대상.
    List<FinanceBudget> findOverlapping(UUID userId, @Nullable UUID groupId, UUID categoryId, LocalDate startDate, @Nullable LocalDate endDate);

    Optional<FinanceBudget> findById(UUID id);

    default FinanceBudget findByIdOrThrow(UUID id) {
        return findById(id).orElseThrow(
                () -> new NoSuchElementException("예산을 찾을 수 없습니다: " + id));
    }

    // finance_budgets_no_overlap 위반 시 FinanceBudget.OverlappingPeriodException으로 변환 (saveAndFlush 필수)
    FinanceBudget save(FinanceBudget budget);

    void delete(UUID id); // 파생 설정이므로 하드 삭제
    void deleteByUserId(UUID userId); // 회원 탈퇴 시 하드 삭제(개인·그룹) — 그룹 예산은 먼저 reassignGroupOwned로 넘긴다

    // 회원 탈퇴 시 그 사람이 만든 그룹 예산의 소유자를 그룹의 현재 OWNER로 넘긴다
    void reassignGroupOwned(GroupHandover handover);
}
