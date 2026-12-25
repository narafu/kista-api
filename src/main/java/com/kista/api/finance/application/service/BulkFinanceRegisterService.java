package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.AssetSnapshotStore;
import com.kista.api.finance.adapter.out.persistence.FinanceCategoryStore;
import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.adapter.out.persistence.FinanceTransactionStore;
import com.kista.api.finance.domain.model.AssetSnapshot;
import com.kista.api.finance.domain.model.AssetSnapshotCommand;
import com.kista.api.finance.domain.model.AssetSnapshotView;
import com.kista.api.finance.domain.model.BulkFinanceRegisterResult.FailedItem;
import com.kista.api.finance.domain.model.BulkFinanceRegisterResult.FailureCode;
import com.kista.api.finance.domain.model.BulkFinanceRegisterResult.Kind;
import com.kista.api.finance.domain.model.BulkFinanceRegisterResult;
import com.kista.api.finance.domain.model.BulkRegisterPreview.GroupNode;
import com.kista.api.finance.domain.model.BulkRegisterPreview.Item;
import com.kista.api.finance.domain.model.BulkRegisterPreview.PathSegment;
import com.kista.api.finance.domain.model.BulkRegisterPreview;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.FinanceTransaction;
import com.kista.api.finance.domain.model.FinanceTransactionCommand;
import com.kista.api.finance.domain.model.MonthlyClosing;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.text.Collator;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.function.Consumer;

// 항목별 독립 처리 — AssetSnapshotService/FinanceTransactionService의 create()가 이미 자체 트랜잭션 경계라
// 여기서 전체를 하나의 @Transactional로 묶지 않는다. 한 항목 실패가 나머지 항목 등록을 막지 않기 위함.
// shareToGroup=true면 각 create가 원자적으로 그룹 소유로 생성한다(별도 share 전환 단계 없음).
@Slf4j
@Service
@RequiredArgsConstructor
public class BulkFinanceRegisterService {

    private final AssetSnapshotService assetSnapshotService;
    private final FinanceTransactionService financeTransactionService;
    private final FinanceGroupStore financeGroupStore;
    private final AssetSnapshotStore assetSnapshotStore; // 소스월 자산 스냅샷 조회
    private final FinanceTransactionStore transactionStore; // 소스월 거래 조회
    private final FinanceCategoryStore categoryStore; // 카테고리 인덱스·삭제 카테고리 폴백 조회
    private final AssetSnapshotQueryService assetSnapshotQueryService; // 자산 표시 보강(카테고리 경로·계좌)

    private static final Collator KO = Collator.getInstance(Locale.KOREAN); // 가나다순 비교

    // shareToGroup=true면 각 항목을 등록자의 현재 그룹 소유로 원자적 생성한다.
    // 무그룹 유저가 true를 넘기면 IllegalStateException(400).
    public BulkFinanceRegisterResult register(UUID userId, boolean shareToGroup,
                                               List<AssetSnapshotCommand> assets,
                                               List<FinanceTransactionCommand> transactions) {
        // 무그룹 유저의 공유 요청은 항목마다 실패시키지 않고 진입에서 차단 (kista-ui가 토글을 숨기므로 방어용)
        // shareToGroup=false면 그룹 조회 자체를 하지 않는다 — GroupShareSupport.targetGroupId는
        // 이미 해석된 범위를 받아 이 단락평가를 못 하므로 여기서는 직접 조건문을 유지한다.
        if (shareToGroup) {
            GroupShareSupport.requireCurrentGroup(financeGroupStore.findCurrentGroupId(userId));
        }

        List<FailedItem> failed = new ArrayList<>();
        // 자산은 지난달 기록을 이어 등록하는 경로라 삭제된 카테고리도 받는다(createCarriedOver — 미리보기가 그 항목을 포함한다)
        int assetSuccess = processAll(userId, assets, c -> assetSnapshotService.createCarriedOver(userId, shareToGroup, c),
                Kind.ASSET, failed);
        int txSuccess = processAll(userId, transactions, c -> financeTransactionService.create(userId, shareToGroup, c),
                Kind.TRANSACTION, failed);

        return new BulkFinanceRegisterResult(assetSuccess, txSuccess, failed);
    }

    // 항목별 독립 처리 — 하나 실패해도 나머지는 계속 진행하고 실패를 (종류, 요청 내 순번, 코드, 문구)로 수집
    private <T> int processAll(UUID userId, List<T> items, Consumer<T> create, Kind kind, List<FailedItem> failed) {
        int success = 0;
        for (int index = 0; index < items.size(); index++) {
            try {
                create.accept(items.get(index));
                success++;
            } catch (Exception e) {
                failed.add(failure(userId, kind, index, e));
            }
        }
        return success;
    }

    // 실패 분류 — 마감·권한·검증 예외는 도메인 문구(사용자용 한국어 문장, ExceptionMessageFormatTest)를 그대로 싣는다.
    // 없음은 id가 실린 문구라 고정 문구로, 그 밖의 예외(DB 오류 등)는 SQL·테이블명이 응답에 실리지 않게 고정 문구 + 서버 로그
    private static FailedItem failure(UUID userId, Kind kind, int index, Exception e) {
        return switch (e) {
            case MonthlyClosing.MonthClosedException closed -> new FailedItem(kind, index, FailureCode.MONTH_CLOSED, closed.getMessage());
            case SecurityException denied -> new FailedItem(kind, index, FailureCode.ACCESS_DENIED, denied.getMessage());
            case NoSuchElementException _ -> new FailedItem(kind, index, FailureCode.NOT_FOUND, "카테고리나 계좌를 찾을 수 없습니다.");
            case IllegalArgumentException invalid -> new FailedItem(kind, index, FailureCode.INVALID, invalid.getMessage());
            case IllegalStateException invalid -> new FailedItem(kind, index, FailureCode.INVALID, invalid.getMessage());
            default -> {
                log.error("[userId={}] 일괄 등록 항목 실패: kind={}, index={}", userId, kind, index, e);
                yield new FailedItem(kind, index, FailureCode.FAILED, "등록하지 못했습니다. 잠시 후 다시 시도해 주세요.");
            }
        };
    }

    // 소스월의 거래·스냅샷을 카테고리 계층 그룹 트리로 묶는다 (kista-ui bulkRegisterPreview.ts 이식)
    @Transactional(readOnly = true)
    public BulkRegisterPreview preview(UUID userId, YearMonth sourceMonth) {
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupStore);
        var from = sourceMonth.atDay(1);
        var to = sourceMonth.atEndOfMonth();

        // 4유형 selectable 카테고리 인덱스(삭제된 카테고리는 없음) — 한 번에 조회
        List<FinanceCategory> selectable = categoryStore.findSelectable(scope, null);
        Map<UUID, FinanceCategory> byId = new HashMap<>();
        selectable.forEach(c -> byId.put(c.id(), c));

        List<Item> income = new ArrayList<>();
        List<Item> expense = new ArrayList<>();
        List<Item> saving = new ArrayList<>();
        int excluded = 0; // 새 기록에 쓸 수 없는 카테고리라 뺀 거래 수
        for (FinanceTransaction t : transactionStore.findMyScope(scope, from, to)) {
            FinanceCategory category = byId.get(t.categoryId());
            List<PathSegment> path = category == null ? null : indexedPath(category, byId);
            if (path == null) { // 삭제되거나 공유가 해제된 카테고리의 거래는 어느 섹션에도 넣지 않고 건수만 알린다
                excluded++;
                continue;
            }
            Item item = new Item(t.id(), t.groupId(), t.categoryId(), category.name(), path, t.memo(), t.amount(),
                    null, null, null, null, null, null, null);
            switch (category.type()) {
                case INCOME -> income.add(item);
                case EXPENSE -> expense.add(item);
                case SAVING -> saving.add(item);
                default -> { }
            }
        }

        // 자산은 목록과 같은 표시 보강(카테고리 경로·계좌, AssetSnapshotQueryService.views)을 쓴다
        List<Item> asset = new ArrayList<>();
        List<AssetSnapshotView> views = assetSnapshotQueryService.views(assetSnapshotStore.findMyScope(scope, from, to, null),
                new FinanceCategoryLookup(categoryStore, selectable));
        for (AssetSnapshotView v : views) {
            AssetSnapshot s = v.snapshot();
            asset.add(new Item(s.id(), s.groupId(), s.categoryId(), v.categoryName(), assetPath(v, byId), s.memo(), s.amount(),
                    s.assetClass(), s.market(), s.strategy(), s.accountId(),
                    v.accountName(), v.accountInstitution(), v.accountOwner()));
        }

        return new BulkRegisterPreview(
                buildGroupTree(asset, BulkFinanceRegisterService::compareAssetDetail),
                buildGroupTree(income, BulkFinanceRegisterService::compareFlowItem),
                buildGroupTree(expense, BulkFinanceRegisterService::compareFlowItem),
                buildGroupTree(saving, BulkFinanceRegisterService::compareFlowItem),
                excluded);
    }

    // 루트→자신 경로. 조상이 인덱스에 없으면 null(UI 트리에도 없는 카테고리)
    private static List<PathSegment> indexedPath(FinanceCategory category, Map<UUID, FinanceCategory> byId) {
        List<PathSegment> path = new ArrayList<>();
        for (FinanceCategory c = category; c != null; c = c.parentId() == null ? null : byId.get(c.parentId())) {
            path.add(0, new PathSegment(c.id(), c.name(), c.sortOrder()));
            if (c.parentId() != null && !byId.containsKey(c.parentId())) return null;
        }
        return path;
    }

    // 자산 항목 경로 — 경로 전체가 선택 가능 카테고리면 각자의 sortOrder로, 삭제된 카테고리가 끼면 루트·자기 이름으로
    // 1~2단 경로를 만들어 포함한다(sortOrder 미상이라 맨 뒤)
    private static List<PathSegment> assetPath(AssetSnapshotView view, Map<UUID, FinanceCategory> byId) {
        if (view.categoryPath().stream().allMatch(c -> byId.containsKey(c.id()))) {
            return view.categoryPath().stream().map(c -> new PathSegment(c.id(), c.name(), c.sortOrder())).toList();
        }
        FinanceCategory root = view.root();
        FinanceCategory category = view.category();
        List<PathSegment> path = new ArrayList<>(List.of(new PathSegment(root.id(), root.name(), Integer.MAX_VALUE)));
        if (!category.id().equals(root.id())) {
            path.add(new PathSegment(category.id(), category.name(), Integer.MAX_VALUE));
        }
        return path;
    }

    // 수입·소비·저축 항목 순서 — 메모 가나다(null은 "") → 금액 오름차순 → id(코드 단위 — 조회 순서에 기대지 않는다)
    private static int compareFlowItem(Item a, Item b) {
        int c = KO.compare(a.memo() == null ? "" : a.memo(), b.memo() == null ? "" : b.memo());
        if (c == 0) c = Long.compare(a.amount(), b.amount());
        return c != 0 ? c : a.id().toString().compareTo(b.id().toString());
    }

    // 자산 항목 순서(assetSort.ts compareAssetDetail) — 소유자·기관·계좌명·전략(빈 값 뒤) → 시장·자산군(enum 순) → 금액 큰 순 → 메모 → id
    private static int compareAssetDetail(Item a, Item b) {
        int c = compareText(a.accountOwner(), b.accountOwner());
        if (c == 0) c = compareText(a.accountInstitution(), b.accountInstitution());
        if (c == 0) c = compareText(a.accountName(), b.accountName());
        if (c == 0) c = compareText(a.strategy(), b.strategy());
        if (c == 0) c = Integer.compare(rank(a.market()), rank(b.market()));
        if (c == 0) c = Integer.compare(rank(a.assetClass()), rank(b.assetClass()));
        if (c == 0) c = Long.compare(b.amount(), a.amount());
        if (c == 0) c = compareText(a.memo(), b.memo());
        return c != 0 ? c : a.id().toString().compareTo(b.id().toString()); // 코드 단위 비교
    }

    // 빈 값(null·"")은 맨 뒤
    private static int compareText(String a, String b) {
        boolean aBlank = a == null || a.isEmpty();
        boolean bBlank = b == null || b.isEmpty();
        if (aBlank || bBlank) return Boolean.compare(aBlank, bBlank);
        return KO.compare(a, b);
    }

    // enum 선언 순서, null은 맨 뒤
    private static int rank(Enum<?> e) {
        return e == null ? Integer.MAX_VALUE : e.ordinal();
    }

    private static final class MutableNode {
        final PathSegment seg;
        final List<Item> items = new ArrayList<>();
        final Map<UUID, MutableNode> children = new LinkedHashMap<>();

        MutableNode(PathSegment seg) {
            this.seg = seg;
        }
    }

    // item.categoryPath를 트리 경로로 삼아 항목을 중첩 그룹으로 묶는다
    private static List<GroupNode> buildGroupTree(List<Item> items, Comparator<Item> compare) {
        Map<UUID, MutableNode> roots = new LinkedHashMap<>();
        for (Item item : items) {
            Map<UUID, MutableNode> siblings = roots;
            MutableNode node = null;
            for (PathSegment seg : item.categoryPath()) {
                node = siblings.computeIfAbsent(seg.id(), id -> new MutableNode(seg));
                siblings = node.children;
            }
            if (node != null) node.items.add(item);
        }
        return finalizeTree(roots, compare);
    }

    // 노드 정렬: sortOrder 오름차순 → 이름 가나다
    private static List<GroupNode> finalizeTree(Map<UUID, MutableNode> map, Comparator<Item> compare) {
        return map.values().stream()
                .map(n -> new GroupNode(n.seg.id(), n.seg.name(), n.seg.sortOrder(),
                        n.items.stream().sorted(compare).toList(), finalizeTree(n.children, compare)))
                .sorted(Comparator.comparingInt(GroupNode::sortOrder).thenComparing(GroupNode::name, KO))
                .toList();
    }
}
