package com.kista.api.finance.adapter.out.persistence;

import com.kista.api.finance.domain.model.FinanceBudget;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.GroupHandover;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class FinanceBudgetStore {

    private final FinanceBudgetJpaRepository jpaRepository;

    // categoryId/date는 선택적 필터 — null이면 무시. date 지정 시 그 날짜에 유효한(기간 포함) 예산만.
    // scope.groupId()는 무그룹 유저면 null(개인 예산만 조회).
    public List<FinanceBudget> findMyScope(FinanceScope scope, UUID categoryId, LocalDate date) {
        return jpaRepository.findMyScope(scope.userId(), scope.groupId(), categoryId, date).stream()
                .map(FinanceBudgetEntity::toDomain)
                .toList();
    }

    // 생성 대상 장부의 같은 categoryId 예산 중 [startDate, endDate]와 겹치는 것 — groupId가 있으면 그 그룹 예산끼리,
    // null이면 userId의 개인 예산끼리(그룹 예산 생성이 개인 예산을 자르거나 지우지 않는다).
    // endDate=null이면 무기한 새 예산 — 시작일 이후 전부와 겹침 대상.
    public List<FinanceBudget> findOverlapping(UUID userId, @Nullable UUID groupId, UUID categoryId, LocalDate startDate, @Nullable LocalDate endDate) {
        return jpaRepository.findOverlapping(userId, groupId, categoryId, startDate, endDate).stream()
                .map(FinanceBudgetEntity::toDomain)
                .toList();
    }

    public Optional<FinanceBudget> findById(UUID id) {
        return jpaRepository.findById(id).map(FinanceBudgetEntity::toDomain);
    }

    public FinanceBudget findByIdOrThrow(UUID id) {
        return findById(id).orElseThrow(
                () -> new NoSuchElementException("예산을 찾을 수 없습니다: " + id));
    }

    // finance_budgets_no_overlap 위반 시 FinanceBudget.OverlappingPeriodException으로 변환 (saveAndFlush 필수)
    public FinanceBudget save(FinanceBudget budget) {
        FinanceBudgetEntity entity = FinanceBudgetEntity.fromModel(budget);
        try {
            // saveAndFlush 필수 — save()만 쓰면 finance_budgets_no_overlap EXCLUDE 위반이 커밋 시점에
            // 터져 이 클래스 밖으로 새고, 매핑 없는 500으로 떨어진다 (§4.1).
            return FinanceBudgetEntity.toDomain(jpaRepository.saveAndFlush(entity));
        } catch (DataIntegrityViolationException _) {
            throw new FinanceBudget.OverlappingPeriodException("해당 기간에 이미 적용 중인 예산이 있습니다");
        }
    }

    // 파생 설정이므로 하드 삭제
    public void delete(UUID id) {
        // 파생 설정이므로 하드 삭제. 즉시 flush — create()의 겹침 자동조정에서 삭제 후 신규 INSERT가
        // 같은 트랜잭션 내에서 이어질 때, flush 없이 두면 Hibernate가 같은 flush 배치 안에서
        // INSERT를 DELETE보다 먼저 실행해 EXCLUDE 제약(아직 안 지워진 기존 행과 겹침) 위반으로
        // 오탐 409가 날 수 있다.
        jpaRepository.deleteById(id);
        jpaRepository.flush();
    }

    // 회원 탈퇴 시 그 사람이 만든 그룹 예산의 소유자를 그룹의 현재 OWNER로 넘긴다
    public void reassignGroupOwned(GroupHandover handover) {
        jpaRepository.reassignGroupOwned(handover.groupId(), handover.fromUserId(), handover.toUserId());
    }

    // 회원 탈퇴 시 하드 삭제(개인·그룹) — 그룹 예산은 먼저 reassignGroupOwned로 넘긴다
    public void deleteByUserId(UUID userId) {
        jpaRepository.deleteByUserId(userId);
    }
}
