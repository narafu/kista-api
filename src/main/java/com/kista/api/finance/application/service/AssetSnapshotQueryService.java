package com.kista.api.finance.application.service;

import com.kista.api.finance.application.port.output.AssetSnapshotPort;
import com.kista.api.finance.application.port.output.FinanceAccountPort;
import com.kista.api.finance.application.port.output.FinanceCategoryPort;
import com.kista.api.finance.application.port.output.FinanceGroupPort;
import com.kista.api.finance.domain.model.AssetClass;
import com.kista.api.finance.domain.model.AssetSnapshot;
import com.kista.api.finance.domain.model.AssetSnapshotAggregates.*;
import com.kista.api.finance.domain.model.AssetSnapshotListFilter;
import com.kista.api.finance.domain.model.AssetSnapshotView;
import com.kista.api.finance.domain.model.FinanceAccount;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceScope;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Collator;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.Stream;

// 자산 집계 조회(월 요약·추이·구성비·기록 점검) — 자산 기록 쓰기(AssetSnapshotService)와 나눈 읽기 전용 서비스(D2)
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class AssetSnapshotQueryService {

    private final AssetSnapshotPort assetSnapshotPort;
    private final FinanceGroupPort financeGroupPort;
    private final FinanceCategoryPort financeCategoryPort;
    private final FinanceAccountPort financeAccountPort; // 표시 보강·기록 점검의 계좌 조회

    // 한 달치 자산 기록(기준 날짜 최신순, 동일하면 id 역순) + 표시 보강. 카테고리 필터는 하위 트리 포함,
    // 나머지 조건(자산군·시장·메모)은 한 달치를 읽은 뒤 메모리에서 거른다
    public List<AssetSnapshotView> list(UUID userId, AssetSnapshotListFilter filter) {
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupPort);
        List<FinanceCategory> selectable = financeCategoryPort.findSelectable(userId, scope.groupId(), FinanceCategory.Type.ASSET);
        Set<UUID> categoryIds = filter.categoryId() == null ? null : FinanceCategory.subtreeIds(selectable, filter.categoryId());
        // ui 목록의 메모 검색과 같은 규칙 — JS trim()처럼 NBSP·BOM까지 자르고 대소문자 무시 부분 일치(메모 없는 행 제외)
        String memo = filter.memo() == null ? "" : filter.memo().replaceAll("^[\\s\\p{Zs}\\uFEFF]+|[\\s\\p{Zs}\\uFEFF]+$", "").toLowerCase(Locale.ROOT);
        List<AssetSnapshot> snapshots = assetSnapshotPort.findMyScope(userId, scope.groupId(),
                        filter.month().atDay(1), filter.month().atEndOfMonth(), filter.filterUserId()).stream()
                .filter(a -> categoryIds == null || categoryIds.contains(a.categoryId()))
                .filter(a -> filter.assetClass() == null || a.assetClass() == filter.assetClass())
                .filter(a -> filter.market() == null || a.market() == filter.market())
                .filter(a -> memo.isEmpty() || (a.memo() != null && a.memo().toLowerCase(Locale.ROOT).contains(memo)))
                .toList();
        return views(snapshots, new FinanceCategoryLookup(financeCategoryPort, selectable));
    }

    // 쓰기(등록·수정·공유 전환·해제) 응답용 한 건 보강
    public AssetSnapshotView view(AssetSnapshot snapshot) {
        return views(List.of(snapshot), new FinanceCategoryLookup(financeCategoryPort, List.of())).getFirst();
    }

    // 자산 기록 표시 보강의 단일 지점 — 카테고리 경로는 lookup(선택 가능 카테고리로 시드, 목록 밖·삭제 카테고리는 보충),
    // 계좌는 한 번에 조회한다. 목록·내보내기·쓰기 응답·일괄 등록 미리보기가 쓴다
    List<AssetSnapshotView> views(List<AssetSnapshot> snapshots, FinanceCategoryLookup lookup) {
        Map<UUID, FinanceAccount> accounts = accountsOf(snapshots);
        return snapshots.stream().map(s -> new AssetSnapshotView(s, lookup.pathOf(s.categoryId()),
                s.accountId() == null ? null : accounts.get(s.accountId()))).toList();
    }

    // 기록들이 가리키는 계좌(삭제된 것 포함) — 한 번에 조회, 없는 id는 404(FK가 막아 실제로는 없다)
    private Map<UUID, FinanceAccount> accountsOf(List<AssetSnapshot> snapshots) {
        Set<UUID> ids = snapshots.stream().map(AssetSnapshot::accountId).filter(Objects::nonNull).collect(Collectors.toSet());
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<UUID, FinanceAccount> accounts = financeAccountPort.findAllByIds(ids).stream()
                .collect(Collectors.toMap(FinanceAccount::id, Function.identity()));
        ids.stream().filter(id -> !accounts.containsKey(id)).findFirst().ifPresent(id -> {
            throw new NoSuchElementException("계좌를 찾을 수 없습니다: " + id);
        });
        return accounts;
    }

    // 집계 값은 UI entities/finance/lib/aggregate.ts와 같다

    // 스냅샷 + 루트(L1) 카테고리 id + 자기 카테고리명 — 집계 입력 단위
    private record Row(AssetSnapshot snapshot, UUID rootId, String categoryName) {
        boolean liability() {
            return FinanceCategory.SYSTEM_LOAN_ID.equals(rootId);
        }

        YearMonth month() {
            return YearMonth.from(snapshot.entryDate());
        }

        long amount() {
            return snapshot.amount();
        }
    }

    private record AccountKey(String accountName, String categoryName, AssetClass assetClass) {}

    // 범위의 스냅샷을 월별로 묶은 것 + 카테고리 내역의 루트 순서 + 기록 점검이 챙길 루트.
    // rootOrder: 고정 L1 4개 뒤에 그 밖의 루트(사용자가 만든 자산 루트, 관리자가 더한 시스템 루트, 기록이 가리키는 삭제된 루트)를
    // sortOrder·이름 순으로 붙인다(L22) — 카테고리 내역 합계가 총자산·부채와 맞는다. checkedRoots: 고정 L1 + 활성 루트(삭제된 루트 제외)
    private record AssetRows(Map<YearMonth, List<Row>> byMonth, List<UUID> rootOrder, List<UUID> checkedRoots) {}

    public AssetSummaryResult summary(UUID userId, YearMonth month) {
        AssetRows assetRows = rowsByMonth(userId);
        Map<YearMonth, List<Row>> byMonth = assetRows.byMonth();
        // 내림차순 기록 월
        List<YearMonth> available = new ArrayList<>(byMonth.keySet());
        available.sort(Comparator.reverseOrder());
        YearMonth target = month != null ? month : available.stream().findFirst().orElse(null);
        if (target == null) {
            return new AssetSummaryResult(null, available, null, null);
        }
        YearMonth previous = previousMonthOf(available, target);
        return new AssetSummaryResult(target, available,
                summarize(target, byMonth.getOrDefault(target, List.of()), assetRows.rootOrder()),
                previous != null ? summarize(previous, byMonth.get(previous), assetRows.rootOrder()) : null);
    }

    public List<TrendPoint> trend(UUID userId, Integer months, YearMonth endMonth) {
        AssetRows assetRows = rowsByMonth(userId);
        Map<YearMonth, List<Row>> byMonth = assetRows.byMonth();
        return selectMonths(byMonth, months, endMonth).stream().map(m -> {
            List<Row> rows = byMonth.get(m);
            long totalAssets = sum(rows, r -> !r.liability());
            return new TrendPoint(m, totalAssets - sum(rows, Row::liability), totalAssets,
                    categoryAmounts(rows, assetRows.rootOrder()), assetClassAmounts(rows, true));
        }).toList();
    }

    public List<CompositionColumn> composition(UUID userId, Basis basis, Integer months, YearMonth endMonth) {
        AssetRows assetRows = rowsByMonth(userId);
        Map<YearMonth, List<Row>> byMonth = assetRows.byMonth();
        return selectMonths(byMonth, months, endMonth).stream().map(m -> {
            List<Row> rows = byMonth.get(m);
            // 항목별 금액 — 카테고리는 대출 포함, 자산군은 대출 제외
            Map<String, Long> amounts = new LinkedHashMap<>();
            if (basis == Basis.CATEGORY) {
                categoryAmounts(rows, assetRows.rootOrder()).forEach(c -> amounts.put(c.categoryId().toString(), c.amount()));
            } else {
                assetClassAmounts(rows, true).forEach(c -> amounts.put(c.assetClass().name(), c.amount()));
            }
            long total = amounts.values().stream().mapToLong(Long::longValue).sum();
            List<CompositionEntry> entries = amounts.entrySet().stream()
                    .map(e -> new CompositionEntry(e.getKey(), e.getValue(), percent(e.getValue(), total)))
                    .toList();
            return new CompositionColumn(m, total, entries);
        }).toList();
    }

    public AssetCheckResult check(UUID userId, YearMonth month) {
        AssetRows assetRows = rowsByMonth(userId);
        Map<YearMonth, List<Row>> byMonth = assetRows.byMonth();
        List<Row> rows = byMonth.getOrDefault(month, List.of());
        YearMonth previous = previousMonthOf(new ArrayList<>(byMonth.keySet()), month);

        // 이번 달 기록이 없는 루트 — 고정 L1과 활성 사용자 루트(L22)
        List<UUID> present = rows.stream().map(Row::rootId).distinct().toList();
        List<UUID> missingCategoryIds = assetRows.checkedRoots().stream()
                .filter(id -> !present.contains(id)).toList();

        // 전월에는 있었지만 이번 달에 없는 (계좌명, 카테고리명, 자산군) — 키별 한 건, 전월 등장 순서
        List<MissingAccount> missingAccounts = List.of();
        if (previous != null) {
            // 두 달치 기록의 계좌를 한 번에 조회한다(삭제된 계좌도 이름을 보인다)
            Map<UUID, FinanceAccount> accounts = accountsOf(Stream.concat(rows.stream(), byMonth.get(previous).stream())
                    .map(Row::snapshot).toList());
            Set<AccountKey> current = rows.stream().map(r -> accountKey(r, accounts)).collect(Collectors.toSet());
            Map<AccountKey, Row> missing = new LinkedHashMap<>();
            for (Row r : byMonth.get(previous)) {
                AccountKey key = accountKey(r, accounts);
                if (!current.contains(key)) {
                    missing.put(key, r);
                }
            }
            missingAccounts = missing.keySet().stream()
                    .map(k -> new MissingAccount(k.accountName(), k.categoryName(), k.assetClass())).toList();
        }

        // 날짜 오름차순 건수
        Map<LocalDate, Long> counts = new TreeMap<>();
        rows.forEach(r -> counts.merge(r.snapshot().entryDate(), 1L, Long::sum));
        List<DateGroup> dateGroups = counts.entrySet().stream().map(e -> new DateGroup(e.getKey(), e.getValue())).toList();
        return new AssetCheckResult(month, previous, missingCategoryIds, missingAccounts, dateGroups);
    }

    private AccountKey accountKey(Row row, Map<UUID, FinanceAccount> accounts) {
        UUID accountId = row.snapshot().accountId();
        return new AccountKey(accountId == null ? null : accounts.get(accountId).name(), row.categoryName(), row.snapshot().assetClass());
    }

    // 스코프 전체 스냅샷을 루트 판정해 기록 월별로 묶는다(월 오름차순). 삭제된 카테고리는 FinanceCategoryLookup이
    // 루트까지 보충한다(수입·소비·저축 집계와 같은 규칙)
    private AssetRows rowsByMonth(UUID userId) {
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupPort);
        List<FinanceCategory> selectable = financeCategoryPort.findSelectable(userId, scope.groupId(), FinanceCategory.Type.ASSET);
        FinanceCategoryLookup lookup = new FinanceCategoryLookup(financeCategoryPort, selectable);
        Map<YearMonth, List<Row>> byMonth = new TreeMap<>();
        Map<UUID, FinanceCategory> rowRoots = new LinkedHashMap<>(); // 기록이 닿는 루트(삭제된 것 포함)
        for (AssetSnapshot s : assetSnapshotPort.findMyScope(userId, scope.groupId(), null, null, null)) {
            // 임의 depth 트리 루트까지 거슬러 올라감(AssetSnapshotQueryService.views와 같은 lookup 규칙)
            FinanceCategory root = lookup.rootOf(s.categoryId());
            rowRoots.putIfAbsent(root.id(), root);
            Row row = new Row(s, root.id(), lookup.get(s.categoryId()).name());
            byMonth.computeIfAbsent(row.month(), m -> new ArrayList<>()).add(row);
        }
        // 고정 L1 밖 루트 — 활성 루트(선택 가능 목록의 최상위)와 기록이 닿는 루트, sortOrder·이름 순
        List<FinanceCategory> activeExtraRoots = selectable.stream()
                .filter(c -> c.parentId() == null && !FinanceCategory.ASSET_L1_DISPLAY_ORDER.contains(c.id())).toList();
        Map<UUID, FinanceCategory> extraRoots = new LinkedHashMap<>();
        activeExtraRoots.forEach(c -> extraRoots.put(c.id(), c));
        rowRoots.values().stream().filter(c -> !FinanceCategory.ASSET_L1_DISPLAY_ORDER.contains(c.id()))
                .forEach(c -> extraRoots.putIfAbsent(c.id(), c));
        Comparator<FinanceCategory> order = Comparator.comparingInt(FinanceCategory::sortOrder)
                .thenComparing(FinanceCategory::name, Collator.getInstance(Locale.KOREAN))
                .thenComparing(FinanceCategory::id);
        List<UUID> rootOrder = Stream.concat(FinanceCategory.ASSET_L1_DISPLAY_ORDER.stream(),
                extraRoots.values().stream().sorted(order).map(FinanceCategory::id)).toList();
        List<UUID> checkedRoots = Stream.concat(FinanceCategory.ASSET_L1_DISPLAY_ORDER.stream(),
                activeExtraRoots.stream().sorted(order).map(FinanceCategory::id)).toList();
        return new AssetRows(byMonth, rootOrder, checkedRoots);
    }

    private static MonthlyAssetSummary summarize(YearMonth month, List<Row> rows, List<UUID> rootOrder) {
        long totalAssets = sum(rows, r -> !r.liability());
        long totalLiabilities = sum(rows, Row::liability);
        // 대출 제외 자산군 최대 — 동액이면 먼저 나온 자산군(엄격한 > 비교)
        Map<AssetClass, Long> byClass = new LinkedHashMap<>();
        rows.stream().filter(r -> !r.liability())
                .forEach(r -> byClass.merge(r.snapshot().assetClass(), r.amount(), Long::sum));
        AssetClassAmount largest = null;
        for (Map.Entry<AssetClass, Long> e : byClass.entrySet()) {
            if (largest == null || e.getValue() > largest.amount()) {
                largest = new AssetClassAmount(e.getKey(), e.getValue());
            }
        }
        return new MonthlyAssetSummary(month, totalAssets - totalLiabilities, totalAssets, totalLiabilities, largest,
                rows.size(), categoryAmounts(rows, rootOrder), assetClassAmounts(rows, false));
    }

    // 루트 순서(고정 L1 4개 + 그 밖의 루트), 0 포함
    private static List<CategoryAmount> categoryAmounts(List<Row> rows, List<UUID> rootOrder) {
        return rootOrder.stream()
                .map(id -> new CategoryAmount(id, sum(rows, r -> id.equals(r.rootId())))).toList();
    }

    // 부채 제외, enum 순서. includeZero=false면 0원 제외
    private static List<AssetClassAmount> assetClassAmounts(List<Row> rows, boolean includeZero) {
        return Arrays.stream(AssetClass.values())
                .map(c -> new AssetClassAmount(c, sum(rows, r -> !r.liability() && r.snapshot().assetClass() == c)))
                .filter(a -> includeZero || a.amount() > 0).toList();
    }

    private static long sum(List<Row> rows, Predicate<Row> filter) {
        return rows.stream().filter(filter).mapToLong(Row::amount).sum();
    }

    private static BigDecimal percent(long amount, long total) {
        if (total == 0) {
            return BigDecimal.ZERO.setScale(2);
        }
        return BigDecimal.valueOf(amount).multiply(BigDecimal.valueOf(100))
                .divide(BigDecimal.valueOf(total), 2, RoundingMode.HALF_UP);
    }

    // month보다 작은 월 중 가장 최근(UI previousMonthOf)
    private static YearMonth previousMonthOf(List<YearMonth> months, YearMonth month) {
        return months.stream().filter(m -> m.isBefore(month)).max(Comparator.naturalOrder()).orElse(null);
    }

    // 기록 월 중 endMonth 이하의 최근 months개(오름차순). months<1이면 400
    private static List<YearMonth> selectMonths(Map<YearMonth, List<Row>> byMonth, Integer months, YearMonth endMonth) {
        if (months != null && months < 1) {
            throw new IllegalArgumentException("조회 개월 수는 1 이상이어야 합니다.");
        }
        List<YearMonth> selected = byMonth.keySet().stream()
                .filter(m -> endMonth == null || !m.isAfter(endMonth)).toList();
        return months == null || months >= selected.size() ? selected : selected.subList(selected.size() - months, selected.size());
    }
}
