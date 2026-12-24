package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.FinanceCategoryStore;
import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.adapter.out.persistence.FinanceTransactionStore;
import com.kista.api.finance.adapter.out.user.FinanceMemberAdapter;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.FinanceTransaction;
import com.kista.api.finance.domain.model.FinanceTransactionCommand;
import com.kista.api.finance.domain.model.FinanceTransactionCursor;
import com.kista.api.finance.domain.model.FinanceTransactionListFilter;
import com.kista.api.finance.domain.model.FinanceTransactionPageQuery;
import com.kista.api.finance.domain.model.FinanceTransactionPageRow;
import com.kista.api.finance.domain.model.FinanceTransactionSort;
import com.kista.api.finance.domain.model.MemoSearch;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class FinanceTransactionService {

    private final FinanceTransactionStore transactionStore;
    private final FinanceGroupStore financeGroupStore;
    private final FinanceCategoryStore financeCategoryStore;
    private final MonthlyClosingGuard monthlyClosingGuard;
    private final FinanceMemberAdapter financeMemberAdapter; // 복구 시 입력자 탈퇴 여부 확인

    @Transactional(readOnly = true)
    public CursorPage<FinanceTransaction> list(UUID userId, FinanceTransactionListFilter filter,
                                               FinanceTransactionSort sort, PageQuery page) {
        // 커서는 같은 sort로 만든 것만 받는다
        FinanceTransactionCursor cursor = page.cursor() == null ? null : FinanceTransactionCursor.decode(page.cursor(), sort);
        return CursorPage.of(findRows(userId, filter, sort, cursor, page.fetchSize()), page.size(), r -> cursorOf(sort, r).encode())
                .map(FinanceTransactionPageRow::transaction);
    }

    // CSV 내보내기 — 목록과 같은 필터·정렬로 전 건(카테고리 이름·유형 포함)
    // ponytail: 한 번에 전량 조회, 사용자당 거래가 수만 건 규모가 되면 스트리밍으로
    @Transactional(readOnly = true)
    public List<FinanceTransactionPageRow> export(UUID userId, FinanceTransactionListFilter filter, FinanceTransactionSort sort) {
        return findRows(userId, filter, sort, null, Integer.MAX_VALUE);
    }

    // 목록·내보내기 공용 조회 — 필터 해석(type·카테고리 하위 트리·메모)의 단일 지점
    private List<FinanceTransactionPageRow> findRows(UUID userId, FinanceTransactionListFilter filter,
                                                     FinanceTransactionSort sort, FinanceTransactionCursor cursor, int limit) {
        if (filter.type() == FinanceCategory.Type.ASSET) {
            throw new IllegalArgumentException("자산 유형은 거래 목록에 사용할 수 없습니다.");
        }
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupStore);
        // 유형은 거래 카테고리의 유형으로 거른다. 카테고리는 삭제된 하위까지 든다 — 집계(추이·예산 대비 실적)가 그 기록을 상위 합계에 넣으므로 목록도 같아야 한다
        Set<UUID> categoryIds = filter.categoryId() == null ? null : financeCategoryStore.findSubtreeIds(filter.categoryId());
        if (categoryIds != null && categoryIds.isEmpty()) {
            return List.of(); // 없는 카테고리
        }
        MemoSearch memo = MemoSearch.of(filter.memo()); // 자산 내보내기와 같은 메모 검색 규칙
        return transactionStore.findPage(new FinanceTransactionPageQuery(userId, scope.groupId(), filter.from(), filter.to(),
                categoryIds, filter.type(), filter.filterUserId(), memo == null ? null : memo.text(), sort, cursor, limit));
    }

    // 마지막 행의 정렬 값 — 값 없음(null·빈 메모, 이름 없는 카테고리)은 null
    private FinanceTransactionCursor cursorOf(FinanceTransactionSort sort, FinanceTransactionPageRow row) {
        FinanceTransaction t = row.transaction();
        String value = switch (sort.key()) {
            case TRANSACTION_DATE -> t.transactionDate().toString();
            case AMOUNT -> String.valueOf(t.amount());
            case MEMO -> t.memo() == null || t.memo().isEmpty() ? null : t.memo();
            case CATEGORY -> row.categoryName();
        };
        return new FinanceTransactionCursor(sort, value, t.id());
    }

    // shareToGroup=true면 소유자의 현재 그룹 소유로, false면 개인 소유로 원자적 생성한다.
    public FinanceTransaction create(UUID userId, boolean shareToGroup, FinanceTransactionCommand command) {
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupStore);
        // 그룹 공유 생성을 요청했는데 소속 그룹이 없으면 거부
        UUID ownerGroupId = GroupShareSupport.targetGroupId(shareToGroup, scope);
        verifyCategory(scope, financeCategoryStore.findActiveByIdOrThrow(command.categoryId()), ownerGroupId);
        FinanceTransaction transaction = new FinanceTransaction(null, ownerGroupId, command.categoryId(), userId,
                command.transactionDate(), command.amount(), command.memo(), null);
        // 기록 점검 완료월에는 신규 등록 차단 — 들어갈 장부(그룹/개인) 기준
        monthlyClosingGuard.verifyMonthOpen(scope, transaction, command.transactionDate());
        FinanceTransaction saved = transactionStore.save(transaction);
        log.info("[userId={}] 거래내역 등록: transactionId={}", userId, saved.id());
        return saved;
    }

    public FinanceTransaction update(UUID transactionId, UUID userId, FinanceTransactionCommand command) {
        FinanceTransaction existing = transactionStore.findByIdOrThrow(transactionId);
        FinanceScope scope = FinanceAccessSupport.verifyAccessible(existing, userId, financeGroupStore);
        // 카테고리를 바꿀 때만 검사한다 — 그대로 두면 새 참조가 아니다. 카테고리가 삭제됐거나 공유 해제·그룹 이탈로
        // 장부 밖이 됐어도 금액·메모는 고칠 수 있어야 한다(유형은 생성 후 불변이라 다시 볼 필요가 없다)
        if (!Objects.equals(command.categoryId(), existing.categoryId())) {
            verifyCategory(scope, financeCategoryStore.findActiveByIdOrThrow(command.categoryId()), existing.groupId());
        }
        // 마감월에서 빼내기(existing) + 마감월로 넣기(command) 둘 다 차단 — 기록의 장부 기준
        FinanceTransaction updated = existing.with(command);
        monthlyClosingGuard.verifyMonthOpen(scope, existing, existing.transactionDate());
        monthlyClosingGuard.verifyMonthOpen(scope, updated, command.transactionDate());
        return transactionStore.save(updated);
    }

    // 카테고리가 이 거래가 속한 장부에서 쓸 수 있는지(시스템이거나 내 장부 것, 그룹 거래면 그 그룹 것)와,
    // 자산 스냅샷 전용 타입이 아닌지 확인한다. 새 참조는 활성 카테고리만, 공유 전환은 삭제된 카테고리도 되므로 조회는 호출부가 고른다.
    private void verifyCategory(FinanceScope scope, FinanceCategory category, UUID recordGroupId) {
        scope.verifyReferable(category, recordGroupId);
        if (category.type() == FinanceCategory.Type.ASSET) {
            throw new IllegalArgumentException("자산 카테고리는 거래내역에 사용할 수 없습니다.");
        }
    }

    public void delete(UUID transactionId, UUID userId) {
        FinanceTransaction existing = transactionStore.findByIdOrThrow(transactionId);
        FinanceScope scope = FinanceAccessSupport.verifyAccessible(existing, userId, financeGroupStore);
        // 마감월 거래는 삭제도 차단
        monthlyClosingGuard.verifyMonthOpen(scope, existing, existing.transactionDate());
        transactionStore.softDelete(transactionId);
        log.info("[userId={}] 거래내역 삭제: transactionId={}", userId, transactionId);
    }

    // 삭제 실행 취소 — 삭제와 같은 접근(그룹 공유 잠금)·마감월 검사. 이미 활성이면 그대로(멱등)
    public void restore(UUID transactionId, UUID userId) {
        FinanceTransaction existing = transactionStore.findIncludingDeleted(transactionId)
                .orElseThrow(() -> new NoSuchElementException("거래내역을 찾을 수 없습니다: " + transactionId));
        FinanceScope scope = FinanceAccessSupport.verifyRestorable(existing, userId, financeGroupStore, financeMemberAdapter);
        monthlyClosingGuard.verifyMonthOpen(scope, existing, existing.transactionDate());
        transactionStore.restore(transactionId);
        log.info("[userId={}] 거래내역 복구: transactionId={}", userId, transactionId);
    }

    // 개인 소유 거래를 소유자가 자신의 현재 그룹으로 전환한다. 본인 것만 전환 가능(그룹 멤버 전체 아님).
    public FinanceTransaction shareToGroup(UUID transactionId, UUID userId) {
        FinanceTransaction existing = transactionStore.findByIdOrThrow(transactionId);
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupStore);
        // 마감월 거래는 그룹 공유 전환도 차단 — 개인 기록 판정이 소유자 현재 그룹 마감까지 보므로 옮겨 갈 그룹 장부도 덮는다
        // 그룹 소유가 되므로 카테고리도 시스템이거나 그 그룹 것이어야 한다
        return GroupShareSupport.share(existing, scope, "본인 소유 거래내역만 그룹에 공유할 수 있습니다", "거래내역", t -> {
            verifyCategory(scope, financeCategoryStore.findByIdOrThrow(t.categoryId()), scope.groupId());
            monthlyClosingGuard.verifyMonthOpen(scope, t, t.transactionDate());
        }, transactionStore::save);
    }

    // 그룹 공유 거래내역을 개인 소유로 되돌린다. 소유자는 그대로 유지, groupId만 null로.
    public FinanceTransaction unshare(UUID transactionId, UUID userId) {
        FinanceTransaction existing = transactionStore.findByIdOrThrow(transactionId);
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupStore);
        // 마감월 거래는 귀속 해제도 차단 — 나가는 그룹 장부와 들어갈 소유자 개인 장부 둘 다
        return GroupShareSupport.unshare(existing, scope, financeGroupStore, "거래내역", t -> {
            monthlyClosingGuard.verifyMonthOpen(scope, t, t.transactionDate());
            monthlyClosingGuard.verifyMonthOpen(scope, t.withGroupId(null), t.transactionDate());
        }, transactionStore::save);
    }
}
