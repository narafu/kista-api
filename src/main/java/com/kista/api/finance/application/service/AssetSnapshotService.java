package com.kista.api.finance.application.service;

import com.kista.api.finance.domain.model.AssetClass;
import com.kista.api.finance.domain.model.AssetSnapshot;
import com.kista.api.finance.domain.model.AssetSnapshotAggregates.*;
import com.kista.api.finance.application.port.output.FinanceAccountPort;
import com.kista.api.finance.domain.model.AssetSnapshotCommand;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.Market;
import com.kista.api.finance.application.port.output.AssetSnapshotPort;
import com.kista.api.finance.application.port.output.FinanceCategoryPort;
import com.kista.api.finance.application.port.output.FinanceGroupPort;
import com.kista.api.finance.application.port.output.FinanceMemberPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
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

// 구 AssetService 대체 — category/subcategory enum+자유텍스트가 categoryId FK로 승격됐다.
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class AssetSnapshotService {

    private final AssetSnapshotPort assetSnapshotPort;
    private final FinanceGroupPort financeGroupPort;
    private final FinanceCategoryPort financeCategoryPort;
    private final FinanceAccountPort financeAccountPort; // 스냅샷 계좌명 조회
    private final MonthlyClosingGuard monthlyClosingGuard;
    private final FinanceMemberPort financeMemberPort; // 복구 시 입력자 탈퇴 여부 확인

    @Transactional(readOnly = true)
    public List<AssetSnapshot> list(UUID userId, YearMonth month, @Nullable UUID categoryId,
                                    @Nullable AssetClass assetClass, @Nullable Market market, @Nullable UUID filterUserId) {
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupPort);
        // 카테고리 필터는 하위 트리 포함 — 선택 가능한 자산 카테고리에서 후손 id를 구한다
        Set<UUID> categoryIds = categoryId == null ? null : FinanceCategory.subtreeIds(
                financeCategoryPort.findSelectable(userId, scope.groupId(), FinanceCategory.Type.ASSET), categoryId);
        // 한 달치를 읽은 뒤 나머지 조건은 메모리에서 거른다
        return assetSnapshotPort.findMyScope(userId, scope.groupId(), month.atDay(1), month.atEndOfMonth(), filterUserId).stream()
                .filter(a -> categoryIds == null || categoryIds.contains(a.categoryId()))
                .filter(a -> assetClass == null || a.assetClass() == assetClass)
                .filter(a -> market == null || a.market() == market)
                .toList();
    }

    // shareToGroup=true면 소유자의 현재 그룹 소유로, false면 개인 소유로 원자적 생성한다.
    public AssetSnapshot create(UUID userId, boolean shareToGroup, AssetSnapshotCommand command) {
        return create(userId, shareToGroup, command, financeCategoryPort::findActiveByIdOrThrow);
    }

    // 일괄 등록(지난달 자산 이어 등록) 전용 — 삭제된 카테고리도 허용한다(유일한 예외). 자산은 카테고리가 지워져도
    // 집계(루트까지 보충해 포함)와 일괄 등록 미리보기에 남고, 미리보기 항목의 categoryId가 그대로 확정 요청으로 온다.
    // 장부·타입 검사는 그대로다.
    AssetSnapshot createCarriedOver(UUID userId, boolean shareToGroup, AssetSnapshotCommand command) {
        return create(userId, shareToGroup, command, financeCategoryPort::findByIdOrThrow);
    }

    private AssetSnapshot create(UUID userId, boolean shareToGroup, AssetSnapshotCommand command,
                                 Function<UUID, FinanceCategory> categoryFinder) {
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupPort);
        // 그룹 공유를 요청했는데 소속 그룹이 없으면 거부
        UUID ownerGroupId = GroupShareSupport.targetGroupId(shareToGroup, scope);
        verifyAssetCategory(scope, categoryFinder.apply(command.categoryId()), ownerGroupId);
        verifyAccount(scope, command.accountId(), ownerGroupId);
        AssetSnapshot snapshot = new AssetSnapshot(null, ownerGroupId, command.categoryId(), command.accountId(), userId,
                command.entryDate(), command.assetClass(), command.market(), command.strategy(), command.memo(), command.amount(), null);
        // 기록 점검 완료월에는 신규 등록 차단 — 들어갈 장부(그룹/개인) 기준
        monthlyClosingGuard.verifyMonthOpen(scope, snapshot, command.entryDate());
        AssetSnapshot saved = assetSnapshotPort.save(snapshot);
        log.info("[userId={}] 자산 스냅샷 등록: snapshotId={}", userId, saved.id());
        return saved;
    }

    public AssetSnapshot update(UUID snapshotId, UUID userId, AssetSnapshotCommand command) {
        AssetSnapshot existing = assetSnapshotPort.findByIdOrThrow(snapshotId);
        FinanceScope scope = FinanceAccessSupport.verifyAccessible(existing, userId, financeGroupPort);
        // 카테고리를 바꿀 때만 검사한다 — 그대로 두면 새 참조가 아니다. 카테고리가 삭제됐거나 공유 해제·그룹 이탈로
        // 장부 밖이 됐어도 금액·메모는 고칠 수 있어야 한다(유형은 생성 후 불변이라 다시 볼 필요가 없다)
        if (!Objects.equals(command.categoryId(), existing.categoryId())) {
            verifyAssetCategory(scope, financeCategoryPort.findActiveByIdOrThrow(command.categoryId()), existing.groupId());
        }
        // 연결 계좌도 바꿀 때만 검사한다(그룹원이 남의 개인 계좌가 연결된
        // 그룹 기록의 다른 칸을 고칠 수 있어야 한다)
        if (!Objects.equals(command.accountId(), existing.accountId())) {
            verifyAccount(scope, command.accountId(), existing.groupId());
        }
        // 마감월에서 빼내기(existing) + 마감월로 넣기(command) 둘 다 차단 — 기록의 장부 기준
        AssetSnapshot updated = existing.with(command);
        monthlyClosingGuard.verifyMonthOpen(scope, existing, existing.entryDate());
        monthlyClosingGuard.verifyMonthOpen(scope, updated, command.entryDate());
        return assetSnapshotPort.save(updated);
    }

    // 연결 계좌가 있으면 활성 계좌(없거나 삭제됐으면 404)이고 이 기록이 속한 장부에서 연결할 수 있는지 확인한다.
    private void verifyAccount(FinanceScope scope, UUID accountId, UUID recordGroupId) {
        if (accountId != null) {
            scope.verifyReferable(financeAccountPort.findActiveByIdOrThrow(accountId), recordGroupId);
        }
    }

    // 카테고리가 이 기록이 속한 장부에서 쓸 수 있고(시스템이거나 내 장부 것, 그룹 기록이면 그 그룹 것) type=ASSET인지 확인한다.
    // 새 참조는 활성 카테고리만, 공유 전환·이어 등록은 삭제된 카테고리도 되므로 조회는 호출부가 고른다.
    private void verifyAssetCategory(FinanceScope scope, FinanceCategory category, UUID recordGroupId) {
        scope.verifyReferable(category, recordGroupId);
        if (category.type() != FinanceCategory.Type.ASSET) {
            throw new IllegalArgumentException("자산 카테고리만 자산 스냅샷에 사용할 수 있습니다.");
        }
    }

    public void delete(UUID snapshotId, UUID userId) {
        AssetSnapshot existing = assetSnapshotPort.findByIdOrThrow(snapshotId);
        FinanceScope scope = FinanceAccessSupport.verifyAccessible(existing, userId, financeGroupPort);
        // 마감월 기록은 삭제도 차단
        monthlyClosingGuard.verifyMonthOpen(scope, existing, existing.entryDate());
        assetSnapshotPort.softDelete(snapshotId);
        log.info("[userId={}] 자산 스냅샷 삭제: snapshotId={}", userId, snapshotId);
    }

    // 삭제 실행 취소 — 삭제와 같은 접근(그룹 공유 잠금)·마감월 검사. 이미 활성이면 그대로(멱등)
    public void restore(UUID snapshotId, UUID userId) {
        AssetSnapshot existing = assetSnapshotPort.findIncludingDeleted(snapshotId)
                .orElseThrow(() -> new NoSuchElementException("자산 기록을 찾을 수 없습니다: " + snapshotId));
        FinanceScope scope = FinanceAccessSupport.verifyRestorable(existing, userId, financeGroupPort, financeMemberPort);
        monthlyClosingGuard.verifyMonthOpen(scope, existing, existing.entryDate());
        // 계좌 삭제는 활성 스냅샷이 있으면 막힌다 — 그 뒤 스냅샷만 되살려 삭제된 계좌에 묶이지 않게 한다
        if (existing.accountId() != null && financeAccountPort.findActiveById(existing.accountId()).isEmpty()) {
            throw new IllegalStateException("연결된 계좌가 삭제되어 복구할 수 없습니다.");
        }
        assetSnapshotPort.restore(snapshotId);
        log.info("[userId={}] 자산 스냅샷 복구: snapshotId={}", userId, snapshotId);
    }

    // 개인 소유 자산 기록을 소유자가 자신의 현재 그룹으로 전환한다. 본인 것만 전환 가능(그룹 멤버 전체 아님).
    public AssetSnapshot shareToGroup(UUID snapshotId, UUID userId) {
        AssetSnapshot existing = assetSnapshotPort.findByIdOrThrow(snapshotId);
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupPort);
        // 마감월 기록은 그룹 공유 전환도 차단 — 개인 기록 판정이 소유자 현재 그룹 마감까지 보므로 옮겨 갈 그룹 장부도 덮는다
        // 그룹 소유가 되므로 카테고리·연결 계좌도 그 그룹에서 쓸 수 있어야 한다
        return GroupShareSupport.share(existing, scope, "본인 소유 자산 기록만 그룹에 공유할 수 있습니다", "자산 기록", s -> {
            verifyAssetCategory(scope, financeCategoryPort.findByIdOrThrow(s.categoryId()), scope.groupId());
            verifyAccount(scope, s.accountId(), scope.groupId());
            monthlyClosingGuard.verifyMonthOpen(scope, s, s.entryDate());
        }, assetSnapshotPort::save);
    }

    // 그룹 공유 자산 기록을 개인 소유로 되돌린다. 소유자는 그대로 유지, groupId만 null로.
    // 같은 그룹 멤버면 누구든 가능(소유자 한정 아님).
    public AssetSnapshot unshare(UUID snapshotId, UUID userId) {
        AssetSnapshot existing = assetSnapshotPort.findByIdOrThrow(snapshotId);
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupPort);
        // 마감월 기록은 귀속 해제도 차단 — 나가는 그룹 장부와 들어갈 소유자 개인 장부 둘 다
        return GroupShareSupport.unshare(existing, scope, "자산 기록", s -> {
            monthlyClosingGuard.verifyMonthOpen(scope, s, s.entryDate());
            monthlyClosingGuard.verifyMonthOpen(scope, s.withGroupId(null), s.entryDate());
        }, assetSnapshotPort::save);
    }

    // ---- 집계 (UI entities/finance/lib/aggregate.ts와 같은 값) ----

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
    // sortOrder·이름 순으로 붙인다 — 카테고리 내역 합계가 총자산·부채와 맞는다. checkedRoots: 고정 L1 + 활성 루트(삭제된 루트 제외)
    private record AssetRows(Map<YearMonth, List<Row>> byMonth, List<UUID> rootOrder, List<UUID> checkedRoots) {}

    @Transactional(readOnly = true)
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

    @Transactional(readOnly = true)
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

    @Transactional(readOnly = true)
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

    @Transactional(readOnly = true)
    public AssetCheckResult check(UUID userId, YearMonth month) {
        AssetRows assetRows = rowsByMonth(userId);
        Map<YearMonth, List<Row>> byMonth = assetRows.byMonth();
        List<Row> rows = byMonth.getOrDefault(month, List.of());
        YearMonth previous = previousMonthOf(new ArrayList<>(byMonth.keySet()), month);

        // 이번 달 기록이 없는 루트 — 고정 L1과 활성 사용자 루트
        List<UUID> present = rows.stream().map(Row::rootId).distinct().toList();
        List<UUID> missingCategoryIds = assetRows.checkedRoots().stream()
                .filter(id -> !present.contains(id)).toList();

        // 전월에는 있었지만 이번 달에 없는 (계좌명, 카테고리명, 자산군) — 키별 한 건, 전월 등장 순서
        List<MissingAccount> missingAccounts = List.of();
        if (previous != null) {
            Map<UUID, String> accountNames = new HashMap<>();
            Set<AccountKey> current = rows.stream().map(r -> accountKey(r, accountNames)).collect(Collectors.toSet());
            Map<AccountKey, Row> missing = new LinkedHashMap<>();
            for (Row r : byMonth.get(previous)) {
                AccountKey key = accountKey(r, accountNames);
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

    private AccountKey accountKey(Row row, Map<UUID, String> accountNames) {
        UUID accountId = row.snapshot().accountId();
        String name = null;
        if (accountId != null) {
            name = accountNames.computeIfAbsent(accountId, id -> financeAccountPort.findByIdOrThrow(id).name());
        }
        return new AccountKey(name, row.categoryName(), row.snapshot().assetClass());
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
            // 임의 depth 트리 루트까지 거슬러 올라감(AssetSnapshotController.enrich와 같은 규칙)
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
