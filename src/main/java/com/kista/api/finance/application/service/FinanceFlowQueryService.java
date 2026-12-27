package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.FinanceBudgetStore;
import com.kista.api.finance.adapter.out.persistence.FinanceCategoryStore;
import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.adapter.out.persistence.FinanceTransactionStore;
import com.kista.api.finance.domain.model.BudgetProgress;
import com.kista.api.finance.domain.model.FinanceBudget;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.FinanceTransaction;
import com.kista.api.finance.domain.model.FlowCategoryIndex;
import com.kista.api.finance.domain.model.FlowPeriod.DateRange;
import com.kista.api.finance.domain.model.FlowPeriod;
import com.kista.api.finance.domain.model.FlowSummary;
import com.kista.api.finance.domain.model.FlowTrendPoint;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Collator;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

// 수입·소비·저축 집계 조회(요약·추이·예산 대비 실적) — 거래 쓰기(FinanceTransactionService)와 나눈 읽기 전용 서비스
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class FinanceFlowQueryService {

    private final FinanceTransactionStore transactionStore;
    private final FinanceGroupStore financeGroupStore;
    private final FinanceCategoryStore financeCategoryStore;
    private final FinanceBudgetStore budgetStore; // 예산 조회(예산 대비 실적)
    private final Clock clock; // 집계의 "오늘" 기준 — 테스트에서 Clock.fixed 주입

    // 수입·소비·저축 기간 요약. 월간은 전월 비교, 연간은 전년 비교를 함께 계산한다.
    public FlowSummary summary(UUID userId, FinanceCategory.Type type, FlowPeriod period) {
        requireFlowType(type);
        LocalDate today = LocalDate.now(clock);
        boolean monthly = period.mode() == FlowPeriod.Mode.MONTHLY;
        DateRange range = period.range();
        // 연 평균 기준일: 월간은 선택월 말일, 연간은 이번 달 말일(이번 달을 한 달로 세므로 오늘 이후 거래도 넣는다)
        LocalDate refDate = (monthly ? period.month() : YearMonth.from(today)).atEndOfMonth();
        FlowPeriod yearPeriod = new FlowPeriod(YearMonth.of(period.month().getYear(), 1), FlowPeriod.Mode.YEARLY);
        DateRange yearRange = yearPeriod.rangeUntil(refDate);
        DateRange previous = monthly
                ? new FlowPeriod(period.month().minusMonths(1), FlowPeriod.Mode.MONTHLY).range()
                : period.previousYearRange(today);

        // 필요한 범위를 한 번에 조회한 뒤 메모리에서 자른다
        List<DateRange> ranges = List.of(range, yearRange, previous);
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupStore);
        List<FinanceTransaction> all = transactionStore.findMyScope(scope,
                ranges.stream().map(DateRange::from).min(Comparator.naturalOrder()).orElseThrow(),
                ranges.stream().map(DateRange::to).max(Comparator.naturalOrder()).orElseThrow());
        FlowCategoryIndex index = FlowCategoryIndex.of(flowCategories(scope, all, List.of()));

        long total = sum(all, index, type, range);
        int count = (int) inRange(all, index, type, range).count();
        long previousSum = sum(all, index, type, previous);
        long yearTotal = sum(all, index, type, yearRange);
        long average = BigDecimal.valueOf(yearTotal)
                .divide(BigDecimal.valueOf(yearPeriod.elapsedMonthsInYear(refDate)), 0, RoundingMode.HALF_UP).longValue();
        boolean income = type == FinanceCategory.Type.INCOME;
        Long remaining = income ? total - sum(all, index, FinanceCategory.Type.EXPENSE, range)
                - sum(all, index, FinanceCategory.Type.SAVING, range) : null;
        long incomeTotal = income ? total : sum(all, index, FinanceCategory.Type.INCOME, range);
        BigDecimal incomeRatio = !income && incomeTotal > 0 ? ratio(total, incomeTotal) : null;
        return new FlowSummary(total, count, monthly ? previousSum : null, monthly ? null : previousSum,
                monthly ? null : sum(all, index, type, period.rangeUntil(today)), average, remaining, incomeRatio);
    }

    // 수입·소비·저축 추이. range(버킷 수)가 null이면 가장 오래된 거래가 속한 월/연도부터 전체.
    public List<FlowTrendPoint> trend(UUID userId, FinanceCategory.Type type, FlowPeriod period, Integer range) {
        requireFlowType(type);
        if (range != null && (range < 1 || range > 120)) {
            throw new IllegalArgumentException("조회 기간은 1 이상 120 이하여야 합니다.");
        }
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupStore);
        LocalDate last = period.range().to();
        List<FlowPeriod.Bucket> buckets = range != null ? period.buckets(range) : null;
        // 전체 조회는 하한 없이 가져와 가장 오래된 그 유형 거래로 버킷 수를 정한다
        List<FinanceTransaction> all = transactionStore.findMyScope(scope,
                buckets != null ? buckets.getFirst().range().from() : null, last);
        FlowCategoryIndex index = FlowCategoryIndex.of(flowCategories(scope, all, List.of()));
        List<FinanceTransaction> typed = all.stream().filter(typeIs(index, type)).toList();
        if (buckets == null) {
            int limit = typed.stream().map(FinanceTransaction::transactionDate).min(Comparator.naturalOrder())
                    .map(period::bucketCountSince).orElse(1);
            buckets = period.buckets(limit);
        }
        Collator collator = Collator.getInstance(Locale.KOREAN);
        // 루트 정렬순서(sortOrder, 동순위 가나다) 순
        Comparator<UUID> rootOrder = Comparator.<UUID>comparingInt(id -> index.get(id).rootSortOrder())
                .thenComparing(id -> index.get(id).rootName(), collator);
        return buckets.stream().map(bucket -> {
            List<FinanceTransaction> inBucket = typed.stream().filter(t -> bucket.range().contains(t.transactionDate())).toList();
            Map<UUID, Long> byRoot = inBucket.stream().collect(Collectors.groupingBy(
                    t -> index.get(t.categoryId()).rootId(), Collectors.summingLong(FinanceTransaction::amount)));
            List<FlowTrendPoint.RootAmount> byCategory = byRoot.keySet().stream().sorted(rootOrder)
                    .map(id -> new FlowTrendPoint.RootAmount(id, byRoot.get(id))).toList();
            return new FlowTrendPoint(bucket.label(), inBucket.stream().mapToLong(FinanceTransaction::amount).sum(), byCategory);
        }).toList();
    }

    // 예산 대비 실적 트리 + 예산 없는 실적 카테고리 + 총계
    public BudgetProgress budgetProgress(UUID userId, FinanceCategory.Type type, FlowPeriod period) {
        requireFlowType(type);
        DateRange range = period.range();
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupStore);
        List<FinanceTransaction> periodTransactions = transactionStore.findMyScope(scope, range.from(), range.to());
        List<FinanceBudget> budgets = budgetStore.findMyScope(scope, null, null);
        // 삭제된 카테고리는 기간 거래가 있을 때만 트리에 들고, 그때만 그 예산도 배정액에 잡힌다(없으면 아래 index에 없어 건너뛴다)
        List<FinanceCategory> categories = flowCategories(scope, periodTransactions, budgets);
        FlowCategoryIndex index = FlowCategoryIndex.of(categories);
        // 그 유형 카테고리 트리 — 형제 정렬은 sortOrder 오름차순, 동순위 가나다
        Collator collator = Collator.getInstance(Locale.KOREAN);
        Comparator<FinanceCategory> order = Comparator.comparingInt(FinanceCategory::sortOrder)
                .thenComparing(FinanceCategory::name, collator);
        List<FinanceCategory> ofType = categories.stream().filter(c -> c.type() == type).toList();
        Map<UUID, List<FinanceCategory>> childrenOf = ofType.stream().filter(c -> c.parentId() != null)
                .sorted(order).collect(Collectors.groupingBy(FinanceCategory::parentId));
        List<FinanceCategory> roots = ofType.stream().filter(c -> c.parentId() == null).sorted(order).toList();

        Map<UUID, Long> amountOf = periodTransactions.stream().filter(typeIs(index, type)).collect(
                        Collectors.groupingBy(FinanceTransaction::categoryId, Collectors.summingLong(FinanceTransaction::amount)));

        // 예산 유효 개월 수 구간 — 연간은 올해도 1~12월, 월간은 그 달 하나
        YearMonth fromMonth = period.mode() == FlowPeriod.Mode.YEARLY ? YearMonth.of(period.month().getYear(), 1) : period.month();
        YearMonth toMonth = YearMonth.from(range.to());
        // 카테고리별 배정액 = 유효 예산마다 월 금액 × 유효 개월 수의 합(유효 개월 0이면 제외), 대표 예산은 적용 시작일이 가장 늦은 것
        Map<UUID, FinanceBudget> budgetOf = new HashMap<>();
        Map<UUID, Long> allocatedOf = new HashMap<>();
        for (FinanceBudget b : budgets) {
            FlowCategoryIndex.Entry entry = index.get(b.categoryId());
            if (entry == null || entry.type() != type) continue;
            int months = validMonths(b, fromMonth, toMonth);
            if (months == 0) continue;
            budgetOf.merge(b.categoryId(), b, (a, c) -> c.applyStartDate().isAfter(a.applyStartDate()) ? c : a);
            // 넘침은 조용히 음수로 뒤집히지 않고 예외로 — 금액 상한(FinanceAmount.MAX)이면 닿지 않는다
            allocatedOf.merge(b.categoryId(), Math.multiplyExact(b.amount(), months), Math::addExact);
        }
        // 예산이 덮는 카테고리 = 유효 예산 카테고리의 서브트리 전체
        Set<UUID> covered = new HashSet<>();
        budgetOf.keySet().forEach(id -> collectSubtree(id, childrenOf, covered));

        List<BudgetProgress.Node> nodes = roots.stream()
                .map(r -> buildNode(r, 0, childrenOf, budgetOf, allocatedOf, amountOf)).filter(Objects::nonNull).toList();
        // 표시 순서(전위 순회)대로 예산에 덮이지 않은 실적
        List<BudgetProgress.Unbudgeted> unbudgeted = new ArrayList<>();
        roots.forEach(r -> collectUnbudgeted(r, childrenOf, covered, amountOf, unbudgeted));
        // 총계 — 배정액은 최상위 노드만(상위 예산과 하위 예산을 겹쳐 더하지 않는다), 실적은 예산 없는 카테고리까지 전부
        long allocated = allocatedSum(nodes);
        long actual = amountOf.values().stream().mapToLong(Long::longValue).sum();
        long unbudgetedSum = unbudgeted.stream().mapToLong(BudgetProgress.Unbudgeted::amount).sum();
        return new BudgetProgress(nodes, unbudgeted,
                new BudgetProgress.Total(allocated, actual, allocated - actual, usageRatio(actual, allocated), unbudgetedSum));
    }

    // 자체 예산 노드는 그 값 + 하위 중첩, 예산 없고 하위 예산 있으면 소계 그룹, 둘 다 없으면 가지치기
    private BudgetProgress.Node buildNode(FinanceCategory category, int depth, Map<UUID, List<FinanceCategory>> childrenOf,
                                          Map<UUID, FinanceBudget> budgetOf, Map<UUID, Long> allocatedOf, Map<UUID, Long> amountOf) {
        List<BudgetProgress.Node> children = childrenOf.getOrDefault(category.id(), List.of()).stream()
                .map(c -> buildNode(c, depth + 1, childrenOf, budgetOf, allocatedOf, amountOf)).filter(Objects::nonNull).toList();
        FinanceBudget own = budgetOf.get(category.id());
        if (own == null && children.isEmpty()) return null;
        long allocated;
        long actual;
        if (own != null) {
            allocated = allocatedOf.get(category.id());
            Set<UUID> subtree = new HashSet<>();
            collectSubtree(category.id(), childrenOf, subtree);
            actual = subtree.stream().mapToLong(id -> amountOf.getOrDefault(id, 0L)).sum();
        } else {
            allocated = allocatedSum(children);
            actual = children.stream().mapToLong(BudgetProgress.Node::actual).sum();
        }
        return new BudgetProgress.Node(category.id(), category.name(), depth, own == null, own == null ? null : own.id(),
                allocated, actual, allocated - actual, usageRatio(actual, allocated), children);
    }

    // 노드 배정액 합 — 넘치면 예외
    private long allocatedSum(List<BudgetProgress.Node> nodes) {
        return nodes.stream().mapToLong(BudgetProgress.Node::allocated).reduce(0L, Math::addExact);
    }

    // 예산 사용률 — 배정액이 0이면 0
    private BigDecimal usageRatio(long actual, long allocated) {
        return allocated > 0 ? ratio(actual, allocated) : BigDecimal.ZERO.setScale(4);
    }

    private void collectUnbudgeted(FinanceCategory category, Map<UUID, List<FinanceCategory>> childrenOf, Set<UUID> covered,
                                   Map<UUID, Long> amountOf, List<BudgetProgress.Unbudgeted> out) {
        if (!covered.contains(category.id()) && amountOf.containsKey(category.id())) {
            out.add(new BudgetProgress.Unbudgeted(category.id(), category.name(), amountOf.get(category.id())));
        }
        childrenOf.getOrDefault(category.id(), List.of()).forEach(c -> collectUnbudgeted(c, childrenOf, covered, amountOf, out));
    }

    private void collectSubtree(UUID id, Map<UUID, List<FinanceCategory>> childrenOf, Set<UUID> out) {
        out.add(id);
        childrenOf.getOrDefault(id, List.of()).forEach(c -> collectSubtree(c.id(), childrenOf, out));
    }

    // [fromMonth, toMonth] 중 예산이 유효한 월 수
    private int validMonths(FinanceBudget budget, YearMonth fromMonth, YearMonth toMonth) {
        int count = 0;
        for (YearMonth m = fromMonth; !m.isAfter(toMonth); m = m.plusMonths(1)) {
            boolean valid = !budget.applyStartDate().isAfter(m.atEndOfMonth())
                    && (budget.applyEndDate() == null || !budget.applyEndDate().isBefore(m.atDay(1)));
            if (valid) count++;
        }
        return count;
    }

    private void requireFlowType(FinanceCategory.Type type) {
        if (type == FinanceCategory.Type.ASSET) {
            throw new IllegalArgumentException("자산 유형은 거래 집계에 사용할 수 없습니다.");
        }
    }

    // 범위에서 고를 수 있는 전 유형 카테고리(활성만)
    private List<FinanceCategory> selectable(FinanceScope scope) {
        return financeCategoryStore.findSelectable(scope, null);
    }

    // 집계에 쓸 카테고리 — 선택 가능 카테고리에 기록(거래·예산)이 가리키는 목록 밖 카테고리(삭제된 것, 남의 개인
    // 카테고리를 쓴 예전 그룹 기록)를 루트까지 보충한다. 자산 집계와 같은 규칙(FinanceCategoryLookup):
    // 카테고리를 지워도 그 기록은 계속 합계·추이·예산 대비 실적에 잡혀, 마감된 달 합계가 바뀌지 않는다.
    // 예산만 있고 거래가 없는 삭제된 카테고리는 보충하지 않는다 — 지운 뒤에도 무기한 예산이 매달 배정액에 잡히지 않게.
    private List<FinanceCategory> flowCategories(FinanceScope scope, List<FinanceTransaction> transactions, List<FinanceBudget> budgets) {
        Set<UUID> referenced = new LinkedHashSet<>();
        transactions.forEach(t -> referenced.add(t.categoryId()));
        List<FinanceCategory> selectable = selectable(scope);
        Set<UUID> selectableIds = selectable.stream().map(FinanceCategory::id).collect(Collectors.toSet());
        budgets.stream().map(FinanceBudget::categoryId).distinct()
                .filter(id -> !selectableIds.contains(id) && financeCategoryStore.findActiveById(id).isPresent())
                .forEach(referenced::add);
        return new FinanceCategoryLookup(financeCategoryStore, selectable).withAncestorsOf(referenced);
    }

    private Predicate<FinanceTransaction> typeIs(FlowCategoryIndex index, FinanceCategory.Type type) {
        return t -> index.isType(t.categoryId(), type);
    }

    private Stream<FinanceTransaction> inRange(List<FinanceTransaction> all, FlowCategoryIndex index,
                                               FinanceCategory.Type type, DateRange range) {
        return all.stream().filter(typeIs(index, type)).filter(t -> range.contains(t.transactionDate()));
    }

    private long sum(List<FinanceTransaction> all, FlowCategoryIndex index, FinanceCategory.Type type, DateRange range) {
        return inRange(all, index, type, range).mapToLong(FinanceTransaction::amount).sum();
    }

    private BigDecimal ratio(long numerator, long denominator) {
        return BigDecimal.valueOf(numerator).divide(BigDecimal.valueOf(denominator), 4, RoundingMode.HALF_UP);
    }
}
