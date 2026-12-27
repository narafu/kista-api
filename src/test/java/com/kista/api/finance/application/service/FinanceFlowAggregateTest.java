package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.FinanceBudgetStore;
import com.kista.api.finance.adapter.out.persistence.FinanceCategoryStore;
import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.adapter.out.persistence.FinanceTransactionStore;
import com.kista.api.finance.domain.model.BudgetProgress;
import com.kista.api.finance.domain.model.FinanceAmount;
import com.kista.api.finance.domain.model.FinanceBudget;
import com.kista.api.finance.domain.model.FinanceCategory.Type;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.FinanceTransaction;
import com.kista.api.finance.domain.model.FlowPeriod.Mode;
import com.kista.api.finance.domain.model.FlowPeriod;
import com.kista.api.finance.domain.model.FlowSummary;
import com.kista.api.finance.domain.model.FlowTrendPoint;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;

@ExtendWith(MockitoExtension.class)
@DisplayName("FinanceFlowQueryService 거래 집계 단위 테스트")
class FinanceFlowAggregateTest {

    @Mock FinanceTransactionStore transactionStore;
    @Mock FinanceGroupStore financeGroupStore;
    @Mock FinanceCategoryStore financeCategoryStore;
    @Mock FinanceBudgetStore budgetStore;

    private FinanceFlowQueryService service;

    private static final LocalDate TODAY = LocalDate.of(2026, 8, 23);
    private final UUID userId = UUID.randomUUID();

    private final FinanceCategory food = cat("식비", null, Type.EXPENSE, 1);
    private final FinanceCategory dining = cat("외식", food.id(), Type.EXPENSE, 1);
    private final FinanceCategory lunch = cat("점심", dining.id(), Type.EXPENSE, 1);
    private final FinanceCategory dinner = cat("저녁", dining.id(), Type.EXPENSE, 2);
    private final FinanceCategory grocery = cat("장보기", food.id(), Type.EXPENSE, 2);
    private final FinanceCategory transport = cat("교통", null, Type.EXPENSE, 2);
    private final FinanceCategory salary = cat("급여", null, Type.INCOME, 1);
    private final FinanceCategory saving = cat("적금", null, Type.SAVING, 1);

    private static FinanceCategory cat(String name, UUID parentId, Type type, int sortOrder) {
        return new FinanceCategory(UUID.randomUUID(), null, parentId, null, type, name, sortOrder, null);
    }

    private FinanceTransaction tx(FinanceCategory c, String date, long amount) {
        return new FinanceTransaction(UUID.randomUUID(), null, c.id(), userId, LocalDate.parse(date), amount, null, null);
    }

    private FinanceBudget budget(FinanceCategory c, String start, long amount) {
        return new FinanceBudget(UUID.randomUUID(), null, c.id(), userId, LocalDate.parse(start), null, amount, null);
    }

    private FlowPeriod monthly(String month) {
        return new FlowPeriod(YearMonth.parse(month), Mode.MONTHLY);
    }

    private FlowPeriod yearly(String month) {
        return new FlowPeriod(YearMonth.parse(month), Mode.YEARLY);
    }

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(TODAY.atTime(12, 0).atZone(ZoneId.of("Asia/Seoul")).toInstant(), ZoneId.of("Asia/Seoul"));
        service = new FinanceFlowQueryService(transactionStore, financeGroupStore, financeCategoryStore, budgetStore, clock);
        lenient().when(financeGroupStore.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        lenient().when(financeCategoryStore.findSelectable(new FinanceScope(userId, null), null))
                .thenReturn(List.of(food, dining, lunch, dinner, grocery, transport, salary, saving));
    }

    private void transactions(FinanceTransaction... txs) {
        lenient().when(transactionStore.findMyScope(any(), any(), any())).thenAnswer(inv -> {
            LocalDate from = inv.getArgument(1);
            LocalDate to = inv.getArgument(2);
            return List.of(txs).stream()
                    .filter(t -> (from == null || !t.transactionDate().isBefore(from)) && !t.transactionDate().isAfter(to))
                    .toList();
        });
    }

    // ---- summary ----

    @Test
    @DisplayName("[flowAggregate.test] 연간 모드: 올해도 12월 31일까지 합산하고, 전년 비교는 양쪽 다 오늘까지로 계산한다")
    void summary_yearly_currentYear() {
        transactions(tx(lunch, "2026-02-01", 1000), tx(lunch, "2026-08-23", 2200), tx(lunch, "2026-12-31", 9999),
                tx(lunch, "2025-08-23", 700), tx(lunch, "2025-08-24", 5000));

        FlowSummary result = service.summary(userId, Type.EXPENSE, yearly("2026-03"));

        assertThat(result.total()).isEqualTo(13199);
        assertThat(result.count()).isEqualTo(3);
        assertThat(result.previousTotal()).isNull();
        // 전년 비교는 양쪽 다 같은 월일(8/23)까지
        assertThat(result.comparableTotal()).isEqualTo(3200);
        assertThat(result.previousYearTotal()).isEqualTo(700);
    }

    @Test
    @DisplayName("연간 모드 올해: 남은 금액과 수입 대비 비율도 12월 31일까지로 계산한다")
    void summary_yearly_remainingAndRatioUseFullYear() {
        transactions(tx(salary, "2026-02-01", 1000), tx(salary, "2026-12-25", 3000), tx(lunch, "2026-12-31", 1000));

        assertThat(service.summary(userId, Type.INCOME, yearly("2026-03")).remaining()).isEqualTo(3000);
        assertThat(service.summary(userId, Type.EXPENSE, yearly("2026-03")).incomeRatio()).isEqualByComparingTo("0.25");
    }

    @Test
    @DisplayName("연간 모드 올해 월평균: 이번 달 말일까지의 합 / 이번 달 번호 — 오늘 이후 이번 달 거래는 넣고 다음 달부터는 빼서, 이번 달 월간 모드와 같다")
    void summary_yearly_averageUntilEndOfCurrentMonth() {
        transactions(tx(lunch, "2026-02-01", 1000), tx(lunch, "2026-08-31", 2200), tx(lunch, "2026-09-01", 9999));

        // 전년과 비교할 합은 오늘(8/23)까지라 8/31 거래가 빠진다
        assertThat(service.summary(userId, Type.EXPENSE, yearly("2026-03")).comparableTotal()).isEqualTo(1000);
        // 1/1~8/31 합 3200 / 8개월
        assertThat(service.summary(userId, Type.EXPENSE, yearly("2026-03")).yearlyAverage()).isEqualTo(400);
        assertThat(service.summary(userId, Type.EXPENSE, monthly("2026-08")).yearlyAverage()).isEqualTo(400);
    }

    @Test
    @DisplayName("[flowAggregate.test] 연간 모드: 과거 연도는 mm과 무관하게 1~12월 전체, 전년 전체와 비교")
    void summary_yearly_pastYear() {
        transactions(tx(lunch, "2025-01-01", 1000), tx(lunch, "2025-12-31", 2000), tx(lunch, "2024-12-31", 700));

        FlowSummary result = service.summary(userId, Type.EXPENSE, yearly("2025-03"));

        assertThat(result.total()).isEqualTo(3000);
        assertThat(result.count()).isEqualTo(2);
        assertThat(result.previousYearTotal()).isEqualTo(700);
        assertThat(result.comparableTotal()).isEqualTo(3000);
        // [financeSummaryCalc] 과거 연도 월평균 = 연 합계 / 12
        assertThat(result.yearlyAverage()).isEqualTo(250);
    }

    @Test
    @DisplayName("[flowAggregate.test] 월간 모드: 전월 전체 합을 previousTotal로, previousYearTotal은 null")
    void summary_monthly_previousTotal() {
        transactions(tx(lunch, "2026-08-05", 2000), tx(lunch, "2026-07-31", 500), tx(lunch, "2026-06-30", 9999));

        FlowSummary result = service.summary(userId, Type.EXPENSE, monthly("2026-08"));

        assertThat(result.total()).isEqualTo(2000);
        assertThat(result.previousTotal()).isEqualTo(500);
        assertThat(result.previousYearTotal()).isNull();
        assertThat(result.comparableTotal()).isNull();
    }

    @Test
    @DisplayName("[financeSummaryCalc] calcYearlyAverage: 월간 모드는 선택월 말일 기준(선택월 이후는 제외), 분모는 선택월 번호")
    void summary_monthly_yearlyAverageUsesSelectedMonth() {
        transactions(tx(lunch, "2026-01-10", 1000), tx(lunch, "2026-03-10", 2000), tx(lunch, "2026-05-01", 9999));

        FlowSummary result = service.summary(userId, Type.EXPENSE, monthly("2026-03"));

        // 1~3월 합 3000 / 3개월
        assertThat(result.yearlyAverage()).isEqualTo(1000);
    }

    @Test
    @DisplayName("[financeSummaryCalc] calcYearlyAverage: 반올림은 HALF_UP")
    void summary_yearlyAverage_roundsHalfUp() {
        transactions(tx(lunch, "2026-01-10", 5));

        // 5 / 2개월 = 2.5 → 3
        assertThat(service.summary(userId, Type.EXPENSE, monthly("2026-02")).yearlyAverage()).isEqualTo(3);
    }

    @Test
    @DisplayName("[financeSummaryCalc] calcRemainingAmount: 수입 유형만 수입-소비-저축, incomeRatio는 null")
    void summary_income_remaining() {
        transactions(tx(salary, "2026-08-01", 1000), tx(lunch, "2026-08-02", 300), tx(saving, "2026-08-03", 200));

        FlowSummary result = service.summary(userId, Type.INCOME, monthly("2026-08"));

        assertThat(result.remaining()).isEqualTo(500);
        assertThat(result.incomeRatio()).isNull();
    }

    @Test
    @DisplayName("[FinanceSummary] incomeRatio: 수입 외 유형은 total/수입 합계(scale 4), remaining은 null")
    void summary_expense_incomeRatio() {
        transactions(tx(salary, "2026-08-01", 3000), tx(lunch, "2026-08-02", 1000));

        FlowSummary result = service.summary(userId, Type.EXPENSE, monthly("2026-08"));

        assertThat(result.incomeRatio()).isEqualByComparingTo(new BigDecimal("0.3333"));
        assertThat(result.incomeRatio().scale()).isEqualTo(4);
        assertThat(result.remaining()).isNull();
    }

    @Test
    @DisplayName("[FinanceSummary] incomeRatio: 같은 기간 수입이 0이면 null")
    void summary_noIncome_ratioNull() {
        transactions(tx(lunch, "2026-08-02", 1000));

        assertThat(service.summary(userId, Type.EXPENSE, monthly("2026-08")).incomeRatio()).isNull();
    }

    // 삭제된 카테고리의 거래도 자산 집계처럼 루트까지 보충해 합계에 넣는다 — 예전에는 빠졌다(마감된 달 합계가 줄었다)
    @Test
    @DisplayName("선택 목록에 없는(삭제된) 카테고리 거래도 루트까지 보충해 그 유형 합계에 넣는다")
    void summary_includesDeletedCategoryTransactions() {
        FinanceCategory deletedRoot = cat("지운루트", null, Type.EXPENSE, 9);
        FinanceCategory deletedChild = cat("지운하위", deletedRoot.id(), Type.EXPENSE, 1);
        lenient().when(financeCategoryStore.findByIdOrThrow(deletedChild.id())).thenReturn(deletedChild);
        lenient().when(financeCategoryStore.findByIdOrThrow(deletedRoot.id())).thenReturn(deletedRoot);
        transactions(tx(deletedChild, "2026-08-05", 500), tx(lunch, "2026-08-05", 100));

        FlowSummary result = service.summary(userId, Type.EXPENSE, monthly("2026-08"));

        assertThat(result.total()).isEqualTo(600);
        assertThat(result.count()).isEqualTo(2);
        assertThat(service.summary(userId, Type.INCOME, monthly("2026-08")).total()).isZero(); // 유형은 그 카테고리 것
    }

    @Test
    @DisplayName("type=ASSET은 IllegalArgumentException")
    void summary_assetType_rejected() {
        assertThatThrownBy(() -> service.summary(userId, Type.ASSET, monthly("2026-08")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    // ---- trend ----

    @Test
    @DisplayName("[flowAggregate.test] calcFlowTrend 월간: 선택월 기준 최근 limit개월 버킷별 합계·루트별 합계")
    void trend_monthly() {
        transactions(tx(lunch, "2026-07-10", 1000), tx(transport, "2026-07-15", 500), tx(lunch, "2026-08-01", 2000));

        List<FlowTrendPoint> result = service.trend(userId, Type.EXPENSE, monthly("2026-08"), 2);

        assertThat(result).extracting(FlowTrendPoint::period).containsExactly("2026-07", "2026-08");
        assertThat(result.get(0).amount()).isEqualTo(1500);
        // 루트(식비 sortOrder 1, 교통 2) 순서
        assertThat(result.get(0).byCategory()).extracting(FlowTrendPoint.RootAmount::categoryId, FlowTrendPoint.RootAmount::amount)
                .containsExactly(tuple(food.id(), 1000L), tuple(transport.id(), 500L));
        assertThat(result.get(1).byCategory()).hasSize(1);
    }

    @Test
    @DisplayName("[flowAggregate.test] calcFlowTrend 연간: 올해 버킷도 12월까지")
    void trend_yearly() {
        transactions(tx(lunch, "2025-03-01", 1000), tx(lunch, "2025-12-31", 500),
                tx(lunch, "2026-05-01", 3000), tx(lunch, "2026-12-31", 2000));

        List<FlowTrendPoint> result = service.trend(userId, Type.EXPENSE, yearly("2026-08"), 2);

        assertThat(result).extracting(FlowTrendPoint::period).containsExactly("2025", "2026");
        assertThat(result).extracting(FlowTrendPoint::amount).containsExactly(1500L, 5000L);
    }

    @Test
    @DisplayName("[flowAggregate.test] calcFlowTrend 'all': range 생략 시 가장 오래된 거래의 월/연도부터")
    void trend_all() {
        transactions(tx(lunch, "2026-05-10", 1000), tx(lunch, "2024-03-01", 700));

        List<FlowTrendPoint> monthly = service.trend(userId, Type.EXPENSE, monthly("2026-08"), null);
        assertThat(monthly).hasSize(30);
        assertThat(monthly.getFirst().period()).isEqualTo("2024-03");
        assertThat(monthly.getFirst().amount()).isEqualTo(700);

        List<FlowTrendPoint> yearly = service.trend(userId, Type.EXPENSE, yearly("2026-08"), null);
        assertThat(yearly).extracting(FlowTrendPoint::period).containsExactly("2024", "2025", "2026");
    }

    @Test
    @DisplayName("거래가 없으면 'all'은 버킷 1개, range<1은 IllegalArgumentException")
    void trend_emptyAndInvalidRange() {
        transactions();

        assertThat(service.trend(userId, Type.EXPENSE, monthly("2026-08"), null)).hasSize(1);
        assertThatThrownBy(() -> service.trend(userId, Type.EXPENSE, monthly("2026-08"), 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.trend(userId, Type.EXPENSE, monthly("2026-08"), 121))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    @DisplayName("삭제된 카테고리 거래도 추이에 넣고 그 루트로 묶는다")
    void trend_includesDeletedCategoryUnderItsRoot() {
        FinanceCategory deletedChild = cat("지운외식", food.id(), Type.EXPENSE, 9);
        lenient().when(financeCategoryStore.findByIdOrThrow(deletedChild.id())).thenReturn(deletedChild);
        transactions(tx(deletedChild, "2026-08-05", 500), tx(lunch, "2026-08-06", 100));

        List<FlowTrendPoint> result = service.trend(userId, Type.EXPENSE, monthly("2026-08"), 1);

        assertThat(result.getFirst().amount()).isEqualTo(600);
        assertThat(result.getFirst().byCategory()).extracting(FlowTrendPoint.RootAmount::categoryId, FlowTrendPoint.RootAmount::amount)
                .containsExactly(tuple(food.id(), 600L));
    }

    @Test
    @DisplayName("예산 대비 실적: 삭제된 하위 카테고리 실적이 부모 예산 실적에 들어가고, 예산 없는 삭제 카테고리는 미예산 실적에 남는다")
    void budgetProgress_includesDeletedCategories() {
        FinanceCategory deletedChild = cat("지운외식", food.id(), Type.EXPENSE, 9);
        FinanceCategory deletedRoot = cat("지운루트", null, Type.EXPENSE, 9);
        lenient().when(financeCategoryStore.findByIdOrThrow(deletedChild.id())).thenReturn(deletedChild);
        lenient().when(financeCategoryStore.findByIdOrThrow(deletedRoot.id())).thenReturn(deletedRoot);
        lenient().when(budgetStore.findMyScope(new FinanceScope(userId, null), null, null)).thenReturn(List.of(budget(food, "2026-01-01", 1000)));
        transactions(tx(deletedChild, "2026-08-05", 300), tx(deletedRoot, "2026-08-05", 70));

        BudgetProgress result = service.budgetProgress(userId, Type.EXPENSE, monthly("2026-08"));

        assertThat(result.nodes()).singleElement().satisfies(n -> {
            assertThat(n.categoryId()).isEqualTo(food.id());
            assertThat(n.actual()).isEqualTo(300);
        });
        assertThat(result.unbudgeted()).extracting(BudgetProgress.Unbudgeted::categoryId, BudgetProgress.Unbudgeted::amount)
                .containsExactly(tuple(deletedRoot.id(), 70L));
    }

    @Test
    @DisplayName("예산 대비 실적: 삭제된 카테고리의 예산은 기간에 거래가 있을 때만 배정액에 잡힌다")
    void budgetProgress_deletedCategoryBudget_onlyWithTransactions() {
        FinanceCategory deleted = cat("지운외식", null, Type.EXPENSE, 9);
        lenient().when(financeCategoryStore.findByIdOrThrow(deleted.id())).thenReturn(deleted);
        lenient().when(financeCategoryStore.findActiveById(deleted.id())).thenReturn(Optional.empty());
        lenient().when(budgetStore.findMyScope(new FinanceScope(userId, null), null, null)).thenReturn(List.of(budget(deleted, "2026-01-01", 1000)));

        transactions(tx(deleted, "2026-08-05", 300));
        assertThat(service.budgetProgress(userId, Type.EXPENSE, monthly("2026-08")).nodes()).singleElement()
                .satisfies(n -> assertThat(n.allocated()).isEqualTo(1000));

        // 거래가 없는 달에는 무기한 예산이 있어도 빠진다
        assertThat(service.budgetProgress(userId, Type.EXPENSE, monthly("2026-07")).nodes()).isEmpty();
    }

    @Test
    @DisplayName("예산 대비 실적: 목록 밖이어도 살아 있는 카테고리(남의 개인 카테고리)의 예산은 거래가 없어도 보인다")
    void budgetProgress_activeForeignCategoryBudget_kept() {
        FinanceCategory foreign = cat("남의식비", null, Type.EXPENSE, 9);
        lenient().when(financeCategoryStore.findByIdOrThrow(foreign.id())).thenReturn(foreign);
        lenient().when(financeCategoryStore.findActiveById(foreign.id())).thenReturn(Optional.of(foreign));
        lenient().when(budgetStore.findMyScope(new FinanceScope(userId, null), null, null)).thenReturn(List.of(budget(foreign, "2026-01-01", 1000)));
        transactions();

        assertThat(service.budgetProgress(userId, Type.EXPENSE, monthly("2026-08")).nodes()).singleElement()
                .satisfies(n -> assertThat(n.allocated()).isEqualTo(1000));
    }

    // ---- budget-progress ----

    @Test
    @DisplayName("[flowAggregate.test] calcBudgetProgress: 카테고리 순번(sortOrder)으로 정렬한다")
    void budgetProgress_sortedBySortOrder() {
        lenient().when(budgetStore.findMyScope(new FinanceScope(userId, null), null, null))
                .thenReturn(List.of(budget(transport, "2026-01-01", 100), budget(food, "2026-01-01", 100)));
        transactions(tx(food, "2026-08-05", 10), tx(transport, "2026-08-05", 90));

        BudgetProgress result = service.budgetProgress(userId, Type.EXPENSE, monthly("2026-08"));

        assertThat(result.nodes()).extracting(BudgetProgress.Node::categoryId).containsExactly(food.id(), transport.id());
    }

    @Test
    @DisplayName("[flowAggregate.test] calcBudgetProgress 연간: 과거 연도는 mm과 무관하게 12개월을 할당")
    void budgetProgress_yearly_pastYear() {
        FinanceBudget b = budget(food, "2025-01-01", 100);
        lenient().when(budgetStore.findMyScope(new FinanceScope(userId, null), null, null)).thenReturn(List.of(b));
        transactions(tx(food, "2025-03-01", 50), tx(food, "2025-11-01", 50));

        BudgetProgress.Node node = service.budgetProgress(userId, Type.EXPENSE, yearly("2025-03")).nodes().getFirst();

        assertThat(node.allocated()).isEqualTo(1200);
        assertThat(node.actual()).isEqualTo(100);
        assertThat(node.remaining()).isEqualTo(1100);
        assertThat(node.usageRatio()).isEqualByComparingTo(new BigDecimal("0.0833"));
        assertThat(node.budgetId()).isEqualTo(b.id());
    }

    @Test
    @DisplayName("연간 배정액(월 금액 × 개월 수)은 상한 금액에서도 정확하고, long을 넘으면 음수로 뒤집히지 않고 예외")
    void budgetProgress_yearly_allocatedExactOrOverflowFails() {
        lenient().when(budgetStore.findMyScope(new FinanceScope(userId, null), null, null))
                .thenReturn(List.of(budget(food, "2025-01-01", FinanceAmount.MAX)));
        transactions();
        assertThat(service.budgetProgress(userId, Type.EXPENSE, yearly("2025-03")).nodes().getFirst().allocated())
                .isEqualTo(FinanceAmount.MAX * 12);

        // 상한 검증 전 데이터(예전 예산)처럼 큰 월 금액 — 예전엔 -4 같은 음수 배정액이 나왔다
        lenient().when(budgetStore.findMyScope(new FinanceScope(userId, null), null, null))
                .thenReturn(List.of(budget(food, "2025-01-01", Long.MAX_VALUE / 3)));
        assertThatThrownBy(() -> service.budgetProgress(userId, Type.EXPENSE, yearly("2025-03")))
                .isInstanceOf(ArithmeticException.class);
    }

    @Test
    @DisplayName("[flowAggregate.test] 연간: 예산 시작이 6월이면 올해도 12월까지 7개월(6~12월)을 할당하고 실적도 12월 31일까지 센다")
    void budgetProgress_yearly_validMonthsFromStart() {
        lenient().when(budgetStore.findMyScope(new FinanceScope(userId, null), null, null)).thenReturn(List.of(budget(food, "2026-06-01", 100)));
        transactions(tx(food, "2026-08-23", 40), tx(food, "2026-12-31", 60));

        BudgetProgress.Node node = service.budgetProgress(userId, Type.EXPENSE, yearly("2026-03")).nodes().getFirst();
        assertThat(node.allocated()).isEqualTo(700);
        assertThat(node.actual()).isEqualTo(100);
    }

    @Test
    @DisplayName("[flowAggregate.test] 자체 예산 없는 부모는 하위 예산 합을 소계로 갖는 그룹 노드가 된다")
    void budgetProgress_groupNode() {
        lenient().when(budgetStore.findMyScope(new FinanceScope(userId, null), null, null)).thenReturn(List.of(
                budget(lunch, "2026-01-01", 200), budget(dinner, "2026-01-01", 150), budget(grocery, "2026-01-01", 200)));
        transactions(tx(lunch, "2026-08-02", 180), tx(dinner, "2026-08-02", 90), tx(grocery, "2026-08-03", 200));

        BudgetProgress.Node foodNode = service.budgetProgress(userId, Type.EXPENSE, monthly("2026-08")).nodes().getFirst();

        assertThat(foodNode.categoryId()).isEqualTo(food.id());
        assertThat(foodNode.isGroup()).isTrue();
        assertThat(foodNode.budgetId()).isNull();
        assertThat(foodNode.depth()).isZero();
        assertThat(foodNode.allocated()).isEqualTo(550);
        assertThat(foodNode.actual()).isEqualTo(470);
        assertThat(foodNode.remaining()).isEqualTo(80);
        BudgetProgress.Node diningNode = foodNode.children().get(0);
        assertThat(diningNode.isGroup()).isTrue();
        assertThat(diningNode.depth()).isEqualTo(1);
        assertThat(diningNode.allocated()).isEqualTo(350);
        assertThat(diningNode.actual()).isEqualTo(270);
        assertThat(diningNode.children()).extracting(BudgetProgress.Node::categoryId).containsExactly(lunch.id(), dinner.id());
        assertThat(foodNode.children().get(1).isGroup()).isFalse();
        assertThat(foodNode.children().get(1).budgetId()).isNotNull();
    }

    @Test
    @DisplayName("[flowAggregate.test] 부모에 자체 예산이 있으면 그 예산을 노드로 쓰고 하위를 중첩한다(실적은 서브트리 전체)")
    void budgetProgress_ownBudgetWithNestedChildren() {
        lenient().when(budgetStore.findMyScope(new FinanceScope(userId, null), null, null))
                .thenReturn(List.of(budget(food, "2026-01-01", 600), budget(dining, "2026-01-01", 400), budget(lunch, "2026-01-01", 200)));
        transactions(tx(lunch, "2026-08-02", 180), tx(dinner, "2026-08-02", 140), tx(grocery, "2026-08-03", 210));

        BudgetProgress.Node foodNode = service.budgetProgress(userId, Type.EXPENSE, monthly("2026-08")).nodes().getFirst();

        assertThat(foodNode.isGroup()).isFalse();
        assertThat(foodNode.allocated()).isEqualTo(600);
        assertThat(foodNode.actual()).isEqualTo(530);
        BudgetProgress.Node diningNode = foodNode.children().getFirst();
        assertThat(diningNode.isGroup()).isFalse();
        assertThat(diningNode.actual()).isEqualTo(320);
        assertThat(diningNode.children().getFirst().categoryId()).isEqualTo(lunch.id());
        assertThat(diningNode.children().getFirst().isGroup()).isFalse();
    }

    @Test
    @DisplayName("[flowAggregate.test] 예산이 하나도 없는 가지는 제외한다")
    void budgetProgress_prunesBranchesWithoutBudget() {
        lenient().when(budgetStore.findMyScope(new FinanceScope(userId, null), null, null)).thenReturn(List.of(budget(grocery, "2026-01-01", 200)));
        transactions();

        BudgetProgress result = service.budgetProgress(userId, Type.EXPENSE, monthly("2026-08"));

        assertThat(result.nodes()).extracting(BudgetProgress.Node::categoryId).containsExactly(food.id());
        assertThat(result.nodes().getFirst().children()).extracting(BudgetProgress.Node::categoryId).containsExactly(grocery.id());
    }

    @Test
    @DisplayName("[flowAggregate.test] 자체 예산 없고 하위가 1개뿐인 그룹 노드도 생략하지 않는다")
    void budgetProgress_singleChildGroupKept() {
        lenient().when(budgetStore.findMyScope(new FinanceScope(userId, null), null, null)).thenReturn(List.of(budget(lunch, "2026-01-01", 100)));
        transactions(tx(lunch, "2026-08-02", 50));

        BudgetProgress.Node foodNode = service.budgetProgress(userId, Type.EXPENSE, monthly("2026-08")).nodes().getFirst();

        assertThat(foodNode.isGroup()).isTrue();
        assertThat(foodNode.allocated()).isEqualTo(100);
        assertThat(foodNode.children().getFirst().isGroup()).isTrue();
        assertThat(foodNode.children().getFirst().children().getFirst().isGroup()).isFalse();
    }

    @Test
    @DisplayName("[flowAggregate.test] 유효하지 않은 기간의 예산·다른 유형 예산은 제외, 중복 예산은 적용 시작일이 늦은 것")
    void budgetProgress_filtersAndDedupes() {
        FinanceBudget expired = new FinanceBudget(UUID.randomUUID(), null, transport.id(), userId,
                LocalDate.of(2025, 1, 1), LocalDate.of(2025, 12, 31), 100, null);
        FinanceBudget oldBudget = budget(food, "2026-01-01", 100);
        FinanceBudget newBudget = budget(food, "2026-06-01", 300);
        lenient().when(budgetStore.findMyScope(new FinanceScope(userId, null), null, null))
                .thenReturn(List.of(expired, oldBudget, newBudget, budget(salary, "2026-01-01", 999)));
        transactions();

        BudgetProgress result = service.budgetProgress(userId, Type.EXPENSE, monthly("2026-08"));

        assertThat(result.nodes()).hasSize(1);
        assertThat(result.nodes().getFirst().budgetId()).isEqualTo(newBudget.id());
        // 8월에는 두 예산이 모두 유효 — 월 금액 합산
        assertThat(result.nodes().getFirst().allocated()).isEqualTo(400);
    }

    @Test
    @DisplayName("연간: 같은 카테고리 예산이 여럿이면 예산별 금액×유효 개월 합, 대표 id는 시작일이 늦은 것(Store 순서 무관)")
    void budgetProgress_yearly_sumsMultipleBudgets() {
        FinanceBudget a = new FinanceBudget(UUID.randomUUID(), null, food.id(), userId,
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 6, 30), 100_000, null);
        FinanceBudget b = budget(food, "2026-07-01", 200_000);
        for (List<FinanceBudget> order : List.of(List.of(a, b), List.of(b, a))) {
            lenient().when(budgetStore.findMyScope(new FinanceScope(userId, null), null, null)).thenReturn(order);
            transactions();

            BudgetProgress.Node node = service.budgetProgress(userId, Type.EXPENSE, yearly("2026-08")).nodes().getFirst();

            // 올해도 12월까지: A 6개월, B 7~12월 6개월
            assertThat(node.allocated()).isEqualTo(100_000L * 6 + 200_000L * 6);
            assertThat(node.budgetId()).isEqualTo(b.id());
        }
    }

    // 부모가 선택 목록 밖(삭제됐거나 남의 개인 카테고리)인 카테고리 거래도 부모를 보충해 루트까지 잇는다 — 예전에는 고아로 빠졌다
    @Test
    @DisplayName("부모가 selectable에 없는 카테고리 거래도 부모를 보충해 summary·trend에 넣는다")
    void orphanCategoryIncludedThroughSupplementedParent() {
        FinanceCategory missingParent = cat("지운부모", null, Type.EXPENSE, 9);
        FinanceCategory orphan = cat("고아", missingParent.id(), Type.EXPENSE, 9);
        lenient().when(financeCategoryStore.findSelectable(new FinanceScope(userId, null), null))
                .thenReturn(List.of(food, dining, lunch, orphan));
        lenient().when(financeCategoryStore.findByIdOrThrow(missingParent.id())).thenReturn(missingParent);
        transactions(tx(orphan, "2026-08-05", 500), tx(lunch, "2026-08-05", 100));

        assertThat(service.summary(userId, Type.EXPENSE, monthly("2026-08")).total()).isEqualTo(600);
        assertThat(service.trend(userId, Type.EXPENSE, monthly("2026-08"), 1).getFirst().byCategory())
                .extracting(FlowTrendPoint.RootAmount::categoryId).containsExactly(food.id(), missingParent.id());
    }

    @Test
    @DisplayName("[flowAggregate.test] calcUnbudgetedCategories: 예산 서브트리에 덮이지 않은 실적만, 카테고리 표시 순서")
    void budgetProgress_unbudgeted() {
        lenient().when(budgetStore.findMyScope(new FinanceScope(userId, null), null, null)).thenReturn(List.of(budget(dining, "2026-01-01", 100)));
        transactions(tx(lunch, "2026-08-02", 10), tx(grocery, "2026-08-03", 20), tx(transport, "2026-08-04", 30),
                tx(transport, "2026-08-05", 5), tx(grocery, "2026-07-31", 999));

        BudgetProgress result = service.budgetProgress(userId, Type.EXPENSE, monthly("2026-08"));

        assertThat(result.unbudgeted()).extracting(BudgetProgress.Unbudgeted::categoryId, BudgetProgress.Unbudgeted::amount)
                .containsExactly(tuple(grocery.id(), 20L), tuple(transport.id(), 35L));
        assertThat(result.unbudgeted().getFirst().categoryName()).isEqualTo("장보기");
    }

    // ---- budget-progress 총계 ----

    // 총계를 구하면서 같은 조건 요약의 total과 실적이 같은지도 함께 본다
    private BudgetProgress.Total totalOf(FlowPeriod period, FinanceBudget... budgets) {
        lenient().when(budgetStore.findMyScope(new FinanceScope(userId, null), null, null)).thenReturn(List.of(budgets));
        BudgetProgress.Total total = service.budgetProgress(userId, Type.EXPENSE, period).total();
        assertThat(total.actual()).isEqualTo(service.summary(userId, Type.EXPENSE, period).total());
        return total;
    }

    @Test
    @DisplayName("총계: 상·하위에 모두 예산이 있으면 상위만 더하고, 예산 없는 실적은 actual과 unbudgeted에 넣는다")
    void budgetProgress_total_noDoubleCountAndIncludesUnbudgeted() {
        transactions(tx(lunch, "2026-08-02", 180), tx(transport, "2026-08-03", 20), tx(salary, "2026-08-04", 9999));

        assertThat(totalOf(monthly("2026-08"), budget(food, "2026-01-01", 600), budget(dining, "2026-01-01", 400)))
                .isEqualTo(new BudgetProgress.Total(600, 200, 400, new BigDecimal("0.3333"), 20));
    }

    @Test
    @DisplayName("총계: 그룹 노드는 하위 예산 소계로 더하고, 그룹 안 예산 없는 실적도 actual에 넣으며, 초과면 remaining이 음수다")
    void budgetProgress_total_groupNodeAndOverspent() {
        transactions(tx(lunch, "2026-08-02", 300), tx(grocery, "2026-08-03", 50), tx(food, "2026-08-04", 25),
                tx(transport, "2026-08-05", 125));

        assertThat(totalOf(monthly("2026-08"), budget(lunch, "2026-01-01", 200), budget(dinner, "2026-01-01", 100),
                budget(transport, "2026-01-01", 100)))
                .isEqualTo(new BudgetProgress.Total(400, 500, -100, new BigDecimal("1.2500"), 75));
    }

    @Test
    @DisplayName("총계: 예산이 없으면 배정액·사용률 0에 실적만, 거래도 없으면 모두 0으로 내려준다")
    void budgetProgress_total_withoutBudgets() {
        transactions(tx(lunch, "2026-08-02", 70));

        assertThat(totalOf(monthly("2026-08")))
                .isEqualTo(new BudgetProgress.Total(0, 70, -70, new BigDecimal("0.0000"), 70));
        assertThat(totalOf(monthly("2026-07")))
                .isEqualTo(new BudgetProgress.Total(0, 0, 0, new BigDecimal("0.0000"), 0));
    }

    @Test
    @DisplayName("총계 연간: 올해도 12월까지의 배정액과 12월 31일까지의 실적")
    void budgetProgress_total_yearly() {
        transactions(tx(food, "2026-02-01", 100), tx(transport, "2026-12-31", 40), tx(food, "2025-12-31", 9999));

        assertThat(totalOf(yearly("2026-03"), budget(food, "2026-06-01", 100)))
                .isEqualTo(new BudgetProgress.Total(700, 140, 560, new BigDecimal("0.2000"), 40));
    }

    @Test
    @DisplayName("총계: 삭제된 카테고리 실적도 넣고, 그 예산은 기간에 거래가 있을 때만 더한다")
    void budgetProgress_total_deletedCategories() {
        FinanceCategory deleted = cat("지운루트", null, Type.EXPENSE, 9);
        FinanceCategory deletedNoBudget = cat("지운미설정", null, Type.EXPENSE, 9);
        lenient().when(financeCategoryStore.findByIdOrThrow(deleted.id())).thenReturn(deleted);
        lenient().when(financeCategoryStore.findByIdOrThrow(deletedNoBudget.id())).thenReturn(deletedNoBudget);
        lenient().when(financeCategoryStore.findActiveById(deleted.id())).thenReturn(Optional.empty());
        transactions(tx(deleted, "2026-08-05", 300), tx(deletedNoBudget, "2026-08-06", 100));
        FinanceBudget deletedBudget = budget(deleted, "2026-01-01", 1000);

        assertThat(totalOf(monthly("2026-08"), deletedBudget))
                .isEqualTo(new BudgetProgress.Total(1000, 400, 600, new BigDecimal("0.4000"), 100));
        assertThat(totalOf(monthly("2026-07"), deletedBudget).allocated()).isZero();
    }
}
