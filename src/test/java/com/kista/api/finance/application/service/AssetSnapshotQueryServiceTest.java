package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.AssetSnapshotStore;
import com.kista.api.finance.adapter.out.persistence.FinanceAccountStore;
import com.kista.api.finance.adapter.out.persistence.FinanceCategoryStore;
import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.domain.model.AssetClass;
import com.kista.api.finance.domain.model.AssetSnapshot;
import com.kista.api.finance.domain.model.AssetSnapshotListFilter;
import com.kista.api.finance.domain.model.AssetSnapshotView;
import com.kista.api.finance.domain.model.FinanceAccount;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.Market;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("AssetSnapshotQueryService 자산 목록·표시 보강 단위 테스트")
class AssetSnapshotQueryServiceTest {

    @Mock AssetSnapshotStore assetSnapshotStore;
    @Mock FinanceGroupStore financeGroupStore;
    @Mock FinanceCategoryStore financeCategoryStore;
    @Mock FinanceAccountStore financeAccountStore;
    @InjectMocks AssetSnapshotQueryService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID groupId = UUID.randomUUID();
    private static final YearMonth AUG = YearMonth.of(2026, 8);

    private final FinanceCategory invest = category(UUID.randomUUID(), null, "투자");
    private final FinanceCategory overseas = category(UUID.randomUUID(), invest.id(), "해외주식");
    private final FinanceCategory us = category(UUID.randomUUID(), overseas.id(), "미국주식");
    private final FinanceCategory savings = category(UUID.randomUUID(), null, "예적금");

    private static FinanceCategory category(UUID id, UUID parentId, String name) {
        return new FinanceCategory(id, null, parentId, null, FinanceCategory.Type.ASSET, name, 0, null);
    }

    private AssetSnapshot snapshot(UUID categoryId, UUID accountId, AssetClass assetClass, Market market, String memo) {
        return new AssetSnapshot(UUID.randomUUID(), null, categoryId, accountId, userId, LocalDate.of(2026, 8, 15),
                assetClass, market, null, memo, 1_000L, null);
    }

    private AssetSnapshot snapshot(UUID categoryId, UUID accountId) {
        return snapshot(categoryId, accountId, AssetClass.EQUITY, Market.GLOBAL, null);
    }

    private FinanceAccount account(UUID id, String name) {
        return new FinanceAccount(id, null, userId, FinanceAccount.Type.SECURITIES, name, null, null, "토스증권", "본인", null);
    }

    private AssetSnapshotListFilter filter(UUID categoryId, AssetClass assetClass, Market market, String memo) {
        return new AssetSnapshotListFilter(AUG, categoryId, assetClass, market, null, memo);
    }

    private void scope(List<AssetSnapshot> snapshots, FinanceCategory... selectable) {
        when(financeGroupStore.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(financeCategoryStore.findSelectable(new FinanceScope(userId, groupId), FinanceCategory.Type.ASSET)).thenReturn(List.of(selectable));
        when(assetSnapshotStore.findMyScope(new FinanceScope(userId, groupId), LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31), null))
                .thenReturn(snapshots);
    }

    @Test
    @DisplayName("list는 month 범위로 조회해 카테고리 경로(루트→자신)를 채운다 — 깊이와 무관하게 루트는 최상위")
    void list_fillsCategoryPathToRoot() {
        AssetSnapshot l1 = snapshot(invest.id(), null);
        AssetSnapshot l3 = snapshot(us.id(), null);
        scope(List.of(l1, l3), invest, overseas, us);

        List<AssetSnapshotView> views = service.list(userId, filter(null, null, null, null));

        assertThat(views).extracting(AssetSnapshotView::snapshot).containsExactly(l1, l3);
        assertThat(views.get(0).rootCategoryId()).isEqualTo(invest.id());
        assertThat(views.get(0).categoryName()).isEqualTo("투자");
        assertThat(views.get(1).categoryPath()).containsExactly(invest, overseas, us);
        assertThat(views.get(1).rootCategoryId()).isEqualTo(invest.id());
        assertThat(views.get(1).categoryName()).isEqualTo("미국주식");
        assertThat(views.get(1).accountName()).isNull();
    }

    @Test
    @DisplayName("list는 행마다 조회하지 않는다 — 카테고리는 선택 가능 목록 1회, 계좌는 한 번에 1회")
    void list_noPerRowLookups() {
        UUID broker = UUID.randomUUID();
        UUID bank = UUID.randomUUID();
        scope(List.of(snapshot(us.id(), broker), snapshot(us.id(), broker), snapshot(invest.id(), bank), snapshot(savings.id(), null)),
                invest, overseas, us, savings);
        when(financeAccountStore.findAllByIds(Set.of(broker, bank))).thenReturn(List.of(account(broker, "증권"), account(bank, "은행")));

        List<AssetSnapshotView> views = service.list(userId, filter(null, null, null, null));

        assertThat(views).extracting(AssetSnapshotView::accountName).containsExactly("증권", "증권", "은행", null);
        assertThat(views.getFirst().accountInstitution()).isEqualTo("토스증권");
        assertThat(views.getFirst().accountOwner()).isEqualTo("본인");
        verify(financeCategoryStore, times(1)).findSelectable(any(), any());
        verify(financeCategoryStore, never()).findByIdOrThrow(any());
        verify(financeAccountStore, times(1)).findAllByIds(any());
        verify(financeAccountStore, never()).findByIdOrThrow(any());
    }

    @Test
    @DisplayName("list는 선택 목록 밖(삭제된) 카테고리를 루트까지 보충해 이름을 보인다")
    void list_deletedCategory_fallsBackToLookup() {
        FinanceCategory deletedLeaf = category(UUID.randomUUID(), savings.id(), "지운 예금");
        when(financeCategoryStore.findByIdOrThrow(deletedLeaf.id())).thenReturn(deletedLeaf);
        scope(List.of(snapshot(deletedLeaf.id(), null)), invest, savings);

        AssetSnapshotView view = service.list(userId, filter(null, null, null, null)).getFirst();

        assertThat(view.categoryName()).isEqualTo("지운 예금");
        assertThat(view.rootCategoryId()).isEqualTo(savings.id());
    }

    @Test
    @DisplayName("list는 categoryId 하위 트리를 포함하고 형제 카테고리는 제외")
    void list_categoryFilter_includesSubtreeExcludesSibling() {
        AssetSnapshot self = snapshot(invest.id(), null);
        AssetSnapshot child = snapshot(us.id(), null);
        scope(List.of(self, child, snapshot(savings.id(), null)), invest, overseas, us, savings);

        assertThat(service.list(userId, filter(invest.id(), null, null, null)))
                .extracting(AssetSnapshotView::snapshot).containsExactly(self, child);
    }

    @Test
    @DisplayName("list는 assetClass·market으로 메모리 필터링")
    void list_assetClassAndMarketFilter() {
        AssetSnapshot match = snapshot(invest.id(), null, AssetClass.EQUITY, Market.GLOBAL, null);
        scope(List.of(match, snapshot(invest.id(), null, AssetClass.CASH, Market.GLOBAL, null),
                snapshot(invest.id(), null, AssetClass.EQUITY, Market.DOMESTIC, null)), invest);

        assertThat(service.list(userId, filter(null, AssetClass.EQUITY, Market.GLOBAL, null)))
                .extracting(AssetSnapshotView::snapshot).containsExactly(match);
    }

    @Test
    @DisplayName("list의 memo는 앞뒤 공백(NBSP 포함)을 자르고 대소문자 무시 부분 일치 — 메모 없는 행 제외")
    void list_memoFilter_caseInsensitivePartial_excludesNullMemo() {
        AssetSnapshot hit = snapshot(invest.id(), null, AssetClass.EQUITY, Market.GLOBAL, "ISA 계좌 Rebalance");
        scope(List.of(snapshot(invest.id(), null), hit, snapshot(invest.id(), null, AssetClass.EQUITY, Market.GLOBAL, "연금")), invest);

        assertThat(service.list(userId, filter(null, null, null, "\u00A0 REBAL ")))
                .extracting(AssetSnapshotView::snapshot).containsExactly(hit);
    }

    @Test
    @DisplayName("list의 공백뿐인 memo는 필터 없음 — 메모 없는 행도 남는다")
    void list_blankMemo_noFilter() {
        scope(List.of(snapshot(invest.id(), null)), invest);

        assertThat(service.list(userId, filter(null, null, null, "  "))).hasSize(1);
    }

    @Test
    @DisplayName("view는 한 건을 같은 규칙으로 보강한다 — 삭제된 계좌도 이름을 보인다")
    void view_singleSnapshot() {
        UUID accountId = UUID.randomUUID();
        when(financeCategoryStore.findByIdOrThrow(overseas.id())).thenReturn(overseas);
        when(financeCategoryStore.findByIdOrThrow(invest.id())).thenReturn(invest);
        when(financeAccountStore.findAllByIds(Set.of(accountId))).thenReturn(List.of(account(accountId, "토스증권 일반계좌")));

        AssetSnapshotView view = service.view(snapshot(overseas.id(), accountId));

        assertThat(view.rootCategoryId()).isEqualTo(invest.id());
        assertThat(view.categoryName()).isEqualTo("해외주식");
        assertThat(view.accountName()).isEqualTo("토스증권 일반계좌");
        verifyNoInteractions(financeGroupStore);
    }

    @Test
    @DisplayName("없는 계좌 id는 404(NoSuchElementException) — FK가 막아 실제로는 없다")
    void view_missingAccount_throwsNotFound() {
        UUID accountId = UUID.randomUUID();
        when(financeAccountStore.findAllByIds(Set.of(accountId))).thenReturn(List.of());

        assertThatThrownBy(() -> service.view(snapshot(invest.id(), accountId)))
                .isInstanceOf(NoSuchElementException.class);
    }
}
