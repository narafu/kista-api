package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.FinanceBudgetStore;
import com.kista.api.finance.adapter.out.persistence.FinanceCategoryStore;
import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.domain.model.FinanceBudget;
import com.kista.api.finance.domain.model.FinanceBudgetCommand;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceScope;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class FinanceBudgetService {

    private final FinanceBudgetStore budgetStore;
    private final FinanceGroupStore financeGroupStore;
    private final FinanceCategoryStore financeCategoryStore;

    @Transactional(readOnly = true)
    public List<FinanceBudget> list(UUID userId, UUID categoryId, LocalDate date) {
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupStore);
        return budgetStore.findMyScope(scope, categoryId, date);
    }

    // shareToGroup=true면 소유자의 현재 그룹 소유로, false면 개인 소유로 원자적 생성한다.
    // 등록 전 생성 대상 장부(그룹 예산이면 그 그룹 예산끼리, 개인이면 본인 개인 예산끼리 — 그룹 예산이 개인 예산을
    // 자르거나 지우지 않는다)에서 같은 카테고리로 겹치는 기존 예산을 규칙에 따라 자동 트림/삭제한다.
    // 규칙으로 판단 불가한 겹침(기존이 새 예산을 감싸거나 새 예산 종료일 뒤로 이어짐)은 409로 거부하며,
    // 거부 시 어떤 후보도 변경하지 않는다(전량 판정 후 실행) — resolveOverlapActions() 참고.
    // 경쟁으로 남은 겹침은 finance_budgets_*_no_overlap EXCLUDE가 잡아 FinanceBudgetStore가 OverlappingPeriodException(409)으로
    // 변환·롤백한다(shareToGroup() PATCH와 동일).
    public FinanceBudget create(UUID userId, boolean shareToGroup, FinanceBudgetCommand command) {
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupStore);
        UUID ownerGroupId = GroupShareSupport.targetGroupId(shareToGroup, scope);
        verifyCategory(scope, financeCategoryStore.findActiveByIdOrThrow(command.categoryId()), ownerGroupId);
        verifyPeriod(command);

        List<FinanceBudget> candidates = budgetStore.findOverlapping(
                userId, ownerGroupId, command.categoryId(), command.applyStartDate(), command.applyEndDate());
        List<OverlapAction> actions = resolveOverlapActions(candidates, command);
        actions.forEach(action -> action.execute(budgetStore));

        FinanceBudget budget = new FinanceBudget(null, ownerGroupId, command.categoryId(), userId,
                command.applyStartDate(), command.applyEndDate(), command.amount(), null);
        // 기간 중첩 시 FinanceBudgetStore가 finance_budgets_no_overlap EXCLUDE 위반을 OverlappingPeriodException으로 변환한다.
        FinanceBudget saved = budgetStore.save(budget);
        log.info("[userId={}] 예산 등록: budgetId={}", userId, saved.id());
        return saved;
    }

    // 겹치는 후보 각각을 트림/삭제/거부로 판정한다. 하나라도 거부 조건이면 즉시 예외를 던져
    // create()가 어떤 DB 변경도 실행하지 않도록 한다(부분 적용 방지).
    private List<OverlapAction> resolveOverlapActions(List<FinanceBudget> candidates, FinanceBudgetCommand command) {
        LocalDate newStart = command.applyStartDate();
        LocalDate newEnd = command.applyEndDate();
        List<OverlapAction> actions = new ArrayList<>();
        for (FinanceBudget existing : candidates) {
            LocalDate existingStart = existing.applyStartDate();
            LocalDate existingEnd = existing.applyEndDate();
            if (existingStart.isBefore(newStart)) {
                // 앞을 잘라도 기존이 새 예산 종료일 뒤로 남으면(감쌈) 뒤쪽 기간이 사라지므로 거부한다 — 기존이 무기한이고
                // 새 예산에 종료일이 있는 경우도 같다(예전에는 무기한 기존이 잘려 새 예산 뒤로 예산이 비었다)
                boolean fitsWithinNewEnd = newEnd == null || (existingEnd != null && !existingEnd.isAfter(newEnd));
                if (!fitsWithinNewEnd) {
                    throw new FinanceBudget.OverlappingPeriodException("해당 기간에 자동조정할 수 없는 기존 예산이 있습니다");
                }
                actions.add(OverlapAction.trim(existing, newStart.minusDays(1)));
            } else {
                boolean fullyWithinNewRange = newEnd == null || (existingEnd != null && !existingEnd.isAfter(newEnd));
                if (!fullyWithinNewRange) {
                    throw new FinanceBudget.OverlappingPeriodException("해당 기간에 자동조정할 수 없는 기존 예산이 있습니다");
                }
                actions.add(OverlapAction.delete(existing));
            }
        }
        return actions;
    }

    // 겹침 판정 결과 하나(트림 또는 삭제)를 표현하는 내부 값 객체. execute()가 실제 저장소 호출을 수행한다.
    private record OverlapAction(FinanceBudget existing, LocalDate trimmedEndDate) {
        static OverlapAction trim(FinanceBudget existing, LocalDate trimmedEndDate) {
            return new OverlapAction(existing, trimmedEndDate);
        }

        static OverlapAction delete(FinanceBudget existing) {
            return new OverlapAction(existing, null);
        }

        void execute(FinanceBudgetStore budgetStore) {
            if (trimmedEndDate != null) {
                budgetStore.save(existing.withApplyEndDate(trimmedEndDate));
            } else {
                budgetStore.delete(existing.id());
            }
        }
    }

    public FinanceBudget update(UUID budgetId, UUID userId, FinanceBudgetCommand command) {
        FinanceBudget existing = budgetStore.findByIdOrThrow(budgetId);
        FinanceScope scope = FinanceAccessSupport.verifyAccessible(existing, userId, financeGroupStore);
        // 카테고리를 바꿀 때만 검사한다 — 그대로 두면 새 참조가 아니다. 카테고리가 삭제됐거나 공유 해제·그룹 이탈로
        // 장부 밖이 됐어도 금액·메모는 고칠 수 있어야 한다(유형은 생성 후 불변이라 다시 볼 필요가 없다)
        if (!Objects.equals(command.categoryId(), existing.categoryId())) {
            verifyCategory(scope, financeCategoryStore.findActiveByIdOrThrow(command.categoryId()), existing.groupId());
        }
        verifyPeriod(command);
        return budgetStore.save(existing.with(command));
    }

    // 종료일이 시작일보다 앞서지 않는지를 DB 제약에 닿기 전에 미리 걸러낸다. 카테고리 검사와 함께 이렇게 해두면
    // FinanceBudgetStore.save()의 catch(DataIntegrityViolationException)에 도달하는 위반은
    // 사실상 finance_budgets_no_overlap 하나만 남아, 그 catch가 무엇이든 OverlappingPeriodException으로
    // 오라벨링하는 문제(다른 위반까지 "기간 중첩"으로 잘못 보고하는 문제)가 실질적으로 발생하지 않는다.
    // 예산은 월 단위 배정액이라 기간도 월 단위다 — 시작일이 월 중간이면 그 달 배정액이 앞 예산과 이중으로 잡힌다.
    private static void verifyPeriod(FinanceBudgetCommand command) {
        LocalDate end = command.applyEndDate();
        if (end != null && end.isBefore(command.applyStartDate())) {
            throw new IllegalArgumentException("적용 종료일은 시작일보다 앞설 수 없습니다.");
        }
        if (command.applyStartDate().getDayOfMonth() != 1) {
            throw new IllegalArgumentException("적용 시작일은 월 1일이어야 합니다.");
        }
        if (end != null && !end.equals(YearMonth.from(end).atEndOfMonth())) {
            throw new IllegalArgumentException("적용 종료일은 월 말일이어야 합니다.");
        }
    }

    // 카테고리가 이 예산이 속한 장부에서 쓸 수 있고(시스템이거나 내 장부 것, 그룹 예산이면 그 그룹 것) 자산 타입이 아닌지.
    // 새 참조는 활성 카테고리만, 공유 전환은 삭제된 카테고리도 되므로 조회는 호출부가 고른다.
    private void verifyCategory(FinanceScope scope, FinanceCategory category, UUID recordGroupId) {
        scope.verifyReferable(category, recordGroupId);
        if (category.type() == FinanceCategory.Type.ASSET) {
            throw new IllegalArgumentException("자산 카테고리에는 예산을 걸 수 없습니다.");
        }
    }

    public void delete(UUID budgetId, UUID userId) {
        FinanceBudget existing = FinanceAccessSupport.loadAccessible(
                budgetStore::findByIdOrThrow, budgetId, userId, financeGroupStore);
        // 파생 설정이므로 하드 삭제 (소프트 삭제 컬럼 없음)
        budgetStore.delete(budgetId);
        log.info("[userId={}] 예산 삭제: budgetId={}", userId, budgetId);
    }

    // 개인 소유 예산을 소유자가 자신의 현재 그룹으로 전환한다. 본인 것만 전환 가능(그룹 멤버 전체 아님).
    // 그룹 전환/복귀 시 겹침(EXCLUDE 제약)이 있으면 FinanceBudgetStore가 OverlappingPeriodException으로 변환하므로 그대로 전파.
    public FinanceBudget shareToGroup(UUID budgetId, UUID userId) {
        FinanceBudget existing = budgetStore.findByIdOrThrow(budgetId);
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupStore);
        // 그룹 소유가 되므로 카테고리도 시스템이거나 그 그룹 것이어야 한다
        return GroupShareSupport.share(existing, scope, "본인 소유 예산만 그룹에 공유할 수 있습니다", "예산",
                b -> verifyCategory(scope, financeCategoryStore.findByIdOrThrow(b.categoryId()), scope.groupId()), budgetStore::save);
    }

    // 그룹 공유 예산을 개인 소유로 되돌린다. 소유자는 그대로 유지, groupId만 null로.
    public FinanceBudget unshare(UUID budgetId, UUID userId) {
        FinanceBudget existing = budgetStore.findByIdOrThrow(budgetId);
        return GroupShareSupport.unshare(existing, FinanceAccessSupport.scopeOf(userId, financeGroupStore), financeGroupStore, "예산", budgetStore::save);
    }
}
