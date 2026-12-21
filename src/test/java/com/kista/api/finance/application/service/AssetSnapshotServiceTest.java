package com.kista.api.finance.application.service;

import com.kista.api.finance.domain.model.AssetClass;
import com.kista.api.finance.domain.model.AssetSnapshot;
import com.kista.api.finance.domain.model.AssetSnapshotCommand;
import com.kista.api.finance.domain.model.FinanceAccount;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.Market;
import com.kista.api.finance.domain.model.MonthlyClosing;
import com.kista.api.finance.application.port.output.AssetSnapshotPort;
import com.kista.api.finance.application.port.output.FinanceCategoryPort;
import com.kista.api.finance.application.port.output.FinanceGroupPort;
import com.kista.api.finance.application.port.output.FinanceMemberPort;
import com.kista.api.finance.application.port.output.FinanceAccountPort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("AssetSnapshotService 단위 테스트")
class AssetSnapshotServiceTest {

    @Mock AssetSnapshotPort assetSnapshotPort;
    @Mock FinanceGroupPort financeGroupPort;
    @Mock FinanceCategoryPort financeCategoryPort;
    @Mock MonthlyClosingGuard monthlyClosingGuard;
    @Mock FinanceMemberPort financeMemberPort;
    @Mock FinanceAccountPort financeAccountPort;
    @InjectMocks AssetSnapshotService assetSnapshotService;

    private static final LocalDate CLOSED_DATE = LocalDate.of(2026, 1, 1);   // personalSnapshot의 entryDate
    private static final LocalDate COMMAND_DATE = LocalDate.of(2026, 2, 1);  // command()의 entryDate

    private final UUID userId = UUID.randomUUID();
    private final UUID groupId = UUID.randomUUID();
    private final UUID snapshotId = UUID.randomUUID();
    private final UUID categoryId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();

    private AssetSnapshot personalSnapshot() {
        return new AssetSnapshot(snapshotId, null, categoryId, accountId, userId,
                LocalDate.of(2026, 1, 1), AssetClass.CASH, Market.DOMESTIC, null, null, 1_000_000L, null);
    }

    private AssetSnapshotCommand command() {
        return new AssetSnapshotCommand(categoryId, accountId, LocalDate.of(2026, 2, 1),
                AssetClass.EQUITY, Market.GLOBAL, "장기투자", null, 2_000_000L);
    }

    private FinanceCategory usableCategory() {
        // 시스템 카테고리 — 개인·그룹 기록 어디서나 쓸 수 있다(그룹 기록은 시스템이거나 그 그룹 카테고리만, L2)
        return new FinanceCategory(categoryId, null, null, null, FinanceCategory.Type.ASSET, "투자", 0, null);
    }

    // 요청자 본인의 개인 계좌 — 개인·그룹 기록 어디에나 연결할 수 있다(L5)
    private FinanceAccount ownAccount() {
        return new FinanceAccount(accountId, null, userId, FinanceAccount.Type.SECURITIES, "토스증권", null, null, null, null, null);
    }

    private AssetSnapshot snapshotOf(UUID category, AssetClass assetClass, Market market) {
        return new AssetSnapshot(UUID.randomUUID(), null, category, null, userId,
                LocalDate.of(2026, 8, 15), assetClass, market, null, null, 1_000L, null);
    }

    private FinanceCategory assetCategory(UUID id, UUID parentId) {
        return new FinanceCategory(id, null, parentId, null, FinanceCategory.Type.ASSET, "c", 0, null);
    }

    @Test
    @DisplayName("list는 month 범위(1일~말일)로 포트를 조회하고 필터 없으면 그대로 반환")
    void list_queriesWithMonthRange() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(assetSnapshotPort.findMyScope(userId, groupId, LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31), null))
                .thenReturn(List.of(personalSnapshot()));

        List<AssetSnapshot> result = assetSnapshotService.list(userId, YearMonth.of(2026, 8), null, null, null, null);

        assertThat(result).hasSize(1);
        verifyNoInteractions(financeCategoryPort);
    }

    @Test
    @DisplayName("list는 categoryId 하위 트리를 포함하고 형제 카테고리는 제외")
    void list_categoryFilter_includesSubtreeExcludesSibling() {
        UUID l2 = UUID.randomUUID();
        UUID l3 = UUID.randomUUID();
        UUID sibling = UUID.randomUUID();
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(financeCategoryPort.findSelectable(userId, groupId, FinanceCategory.Type.ASSET))
                .thenReturn(List.of(assetCategory(categoryId, null), assetCategory(l2, categoryId),
                        assetCategory(l3, l2), assetCategory(sibling, null)));
        AssetSnapshot self = snapshotOf(categoryId, AssetClass.CASH, Market.DOMESTIC);
        AssetSnapshot child = snapshotOf(l3, AssetClass.CASH, Market.DOMESTIC);
        when(assetSnapshotPort.findMyScope(any(), any(), any(), any(), any()))
                .thenReturn(List.of(self, child, snapshotOf(sibling, AssetClass.CASH, Market.DOMESTIC)));

        List<AssetSnapshot> result = assetSnapshotService.list(userId, YearMonth.of(2026, 8), categoryId, null, null, null);

        assertThat(result).containsExactly(self, child);
    }

    @Test
    @DisplayName("list는 assetClass·market으로 메모리 필터링")
    void list_assetClassAndMarketFilter() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        AssetSnapshot match = snapshotOf(categoryId, AssetClass.EQUITY, Market.GLOBAL);
        when(assetSnapshotPort.findMyScope(any(), any(), any(), any(), any()))
                .thenReturn(List.of(match,
                        snapshotOf(categoryId, AssetClass.CASH, Market.GLOBAL),
                        snapshotOf(categoryId, AssetClass.EQUITY, Market.DOMESTIC)));

        List<AssetSnapshot> result = assetSnapshotService.list(userId, YearMonth.of(2026, 8), null,
                AssetClass.EQUITY, Market.GLOBAL, null);

        assertThat(result).containsExactly(match);
    }

    @Test
    @DisplayName("create는 shareToGroup=false면 개인 소유(groupId=null)로 저장")
    void create_shareToGroupFalse_savesAsPersonalOwnership() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(financeCategoryPort.findActiveByIdOrThrow(categoryId)).thenReturn(usableCategory());
        when(financeAccountPort.findActiveByIdOrThrow(accountId)).thenReturn(ownAccount());
        when(assetSnapshotPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AssetSnapshot result = assetSnapshotService.create(userId, false, command());

        assertThat(result.groupId()).isNull();
        assertThat(result.userId()).isEqualTo(userId);
        assertThat(result.amount()).isEqualTo(2_000_000L);
    }

    @Test
    @DisplayName("create는 shareToGroup=true면 현재 그룹 소유(groupId=currentGroupId)로 저장")
    void create_shareToGroupTrue_savesAsGroupOwnership() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(financeCategoryPort.findActiveByIdOrThrow(categoryId)).thenReturn(usableCategory());
        when(financeAccountPort.findActiveByIdOrThrow(accountId)).thenReturn(ownAccount());
        when(assetSnapshotPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AssetSnapshot result = assetSnapshotService.create(userId, true, command());

        assertThat(result.groupId()).isEqualTo(groupId);
        assertThat(result.userId()).isEqualTo(userId);
    }

    @Test
    @DisplayName("create는 shareToGroup=true인데 소속 그룹이 없으면 IllegalStateException")
    void create_shareToGroupTrue_noCurrentGroup_throwsIllegalState() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> assetSnapshotService.create(userId, true, command()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("소속된 그룹이 없습니다.");
        verify(assetSnapshotPort, never()).save(any());
    }

    @Test
    @DisplayName("create는 command.memo()를 그대로 저장")
    void create_savesMemo() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(financeCategoryPort.findActiveByIdOrThrow(categoryId)).thenReturn(usableCategory());
        when(financeAccountPort.findActiveByIdOrThrow(accountId)).thenReturn(ownAccount());
        when(assetSnapshotPort.save(any())).thenAnswer(inv -> inv.getArgument(0));
        AssetSnapshotCommand commandWithMemo = new AssetSnapshotCommand(categoryId, accountId, LocalDate.of(2026, 2, 1),
                AssetClass.EQUITY, Market.GLOBAL, "장기투자", "비상금 별도 관리", 2_000_000L);

        AssetSnapshot result = assetSnapshotService.create(userId, false, commandWithMemo);

        assertThat(result.memo()).isEqualTo("비상금 별도 관리");
    }

    @Test
    @DisplayName("update는 load-then-verify 패턴")
    void update_loadsThenVerifiesAccess() {
        when(assetSnapshotPort.findByIdOrThrow(snapshotId)).thenReturn(personalSnapshot());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        when(financeCategoryPort.findByIdOrThrow(categoryId)).thenReturn(usableCategory());
        when(assetSnapshotPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AssetSnapshot result = assetSnapshotService.update(snapshotId, userId, command());

        assertThat(result.amount()).isEqualTo(2_000_000L);
        assertThat(result.userId()).isEqualTo(userId); // 기존 소유자 유지
    }

    @Test
    @DisplayName("ASSET이 아닌 카테고리는 자산 스냅샷에 사용할 수 없음")
    void create_nonAssetTypeCategory_rejected() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        FinanceCategory expenseCategory = new FinanceCategory(categoryId, null, null, userId,
                FinanceCategory.Type.EXPENSE, "식비", 0, null);
        when(financeCategoryPort.findActiveByIdOrThrow(categoryId)).thenReturn(expenseCategory);

        assertThatThrownBy(() -> assetSnapshotService.create(userId, false, command()))
                .isInstanceOf(IllegalArgumentException.class);
        verify(assetSnapshotPort, never()).save(any());
    }

    @Test
    @DisplayName("접근 불가한 카테고리를 지정하면 SecurityException")
    void create_inaccessibleCategory_rejected() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        FinanceCategory othersPersonalCategory = new FinanceCategory(categoryId, null, null, UUID.randomUUID(),
                FinanceCategory.Type.ASSET, "투자", 0, null);
        when(financeCategoryPort.findActiveByIdOrThrow(categoryId)).thenReturn(othersPersonalCategory);

        assertThatThrownBy(() -> assetSnapshotService.create(userId, false, command()))
                .isInstanceOf(SecurityException.class);
        verify(assetSnapshotPort, never()).save(any());
    }

    @Test
    @DisplayName("delete는 load-then-verify 후 softDelete 호출")
    void delete_callsSoftDelete() {
        when(assetSnapshotPort.findByIdOrThrow(snapshotId)).thenReturn(personalSnapshot());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());

        assetSnapshotService.delete(snapshotId, userId);

        verify(assetSnapshotPort).softDelete(snapshotId);
    }

    @Test
    @DisplayName("delete 시 접근 불가한 스냅샷이면 SecurityException")
    void delete_notAccessible_throwsSecurityException() {
        AssetSnapshot othersSnapshot = new AssetSnapshot(snapshotId, null, categoryId, accountId, UUID.randomUUID(),
                LocalDate.of(2026, 1, 1), AssetClass.CASH, Market.DOMESTIC, null, null, 1_000_000L, null);
        when(assetSnapshotPort.findByIdOrThrow(snapshotId)).thenReturn(othersSnapshot);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> assetSnapshotService.delete(snapshotId, userId))
                .isInstanceOf(SecurityException.class);

        verify(assetSnapshotPort, never()).softDelete(any());
    }

    // ----- shareToGroup -----

    @Test
    @DisplayName("shareToGroup은 본인 소유 개인 자산 기록을 현재 그룹으로 전환")
    void shareToGroup_ownedPersonalSnapshot_movesToCurrentGroup() {
        when(assetSnapshotPort.findByIdOrThrow(snapshotId)).thenReturn(personalSnapshot());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(financeCategoryPort.findByIdOrThrow(categoryId)).thenReturn(usableCategory());
        when(financeAccountPort.findActiveByIdOrThrow(accountId)).thenReturn(ownAccount());
        when(assetSnapshotPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AssetSnapshot result = assetSnapshotService.shareToGroup(snapshotId, userId);

        assertThat(result.groupId()).isEqualTo(groupId);
    }

    @Test
    @DisplayName("shareToGroup은 본인 소유가 아니면 SecurityException")
    void shareToGroup_notOwner_throwsSecurityException() {
        AssetSnapshot othersSnapshot = new AssetSnapshot(snapshotId, null, categoryId, accountId, UUID.randomUUID(),
                LocalDate.of(2026, 1, 1), AssetClass.CASH, Market.DOMESTIC, null, null, 1_000_000L, null);
        when(assetSnapshotPort.findByIdOrThrow(snapshotId)).thenReturn(othersSnapshot);

        assertThatThrownBy(() -> assetSnapshotService.shareToGroup(snapshotId, userId))
                .isInstanceOf(SecurityException.class);

        verify(assetSnapshotPort, never()).save(any());
    }

    @Test
    @DisplayName("shareToGroup은 무그룹 유저면 IllegalStateException")
    void shareToGroup_noCurrentGroup_throwsIllegalState() {
        when(assetSnapshotPort.findByIdOrThrow(snapshotId)).thenReturn(personalSnapshot());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> assetSnapshotService.shareToGroup(snapshotId, userId))
                .isInstanceOf(IllegalStateException.class);

        verify(assetSnapshotPort, never()).save(any());
    }

    @Test
    @DisplayName("shareToGroup은 떠난 그룹에 남은 내 기록이면 내 장부가 아니라 403(L1, 예전엔 409 충돌)")
    void shareToGroup_recordLeftInAnotherGroup_throwsSecurity() {
        AssetSnapshot alreadyShared = new AssetSnapshot(snapshotId, UUID.randomUUID(), categoryId, accountId, userId,
                LocalDate.of(2026, 1, 1), AssetClass.CASH, Market.DOMESTIC, null, null, 1_000_000L, null);
        when(assetSnapshotPort.findByIdOrThrow(snapshotId)).thenReturn(alreadyShared);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));

        assertThatThrownBy(() -> assetSnapshotService.shareToGroup(snapshotId, userId))
                .isInstanceOf(SecurityException.class);

        verify(assetSnapshotPort, never()).save(any());
    }

    // ----- unshare -----

    @Test
    @DisplayName("unshare는 그룹 공유 자산 기록을 개인 소유로 되돌리고 소유자는 유지")
    void unshare_groupSharedSnapshot_movesToPersonalKeepingOwner() {
        UUID ownerId = UUID.randomUUID();
        AssetSnapshot sharedSnapshot = new AssetSnapshot(snapshotId, groupId, categoryId, accountId, ownerId,
                LocalDate.of(2026, 1, 1), AssetClass.CASH, Market.DOMESTIC, null, null, 1_000_000L, null);
        when(assetSnapshotPort.findByIdOrThrow(snapshotId)).thenReturn(sharedSnapshot);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(assetSnapshotPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AssetSnapshot result = assetSnapshotService.unshare(snapshotId, userId);

        assertThat(result.groupId()).isNull();
        assertThat(result.userId()).isEqualTo(ownerId);
    }

    @Test
    @DisplayName("unshare는 같은 그룹 소속이면 소유자가 아니어도 허용")
    void unshare_nonOwnerSameGroupMember_allowed() {
        UUID ownerId = UUID.randomUUID();
        AssetSnapshot sharedSnapshot = new AssetSnapshot(snapshotId, groupId, categoryId, accountId, ownerId,
                LocalDate.of(2026, 1, 1), AssetClass.CASH, Market.DOMESTIC, null, null, 1_000_000L, null);
        when(assetSnapshotPort.findByIdOrThrow(snapshotId)).thenReturn(sharedSnapshot);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(assetSnapshotPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        AssetSnapshot result = assetSnapshotService.unshare(snapshotId, userId);

        assertThat(result.groupId()).isNull();
    }

    @Test
    @DisplayName("unshare는 소유자도 아니고 같은 그룹도 아니면 SecurityException")
    void unshare_notOwnerAndNotSameGroup_throwsSecurityException() {
        AssetSnapshot sharedSnapshot = new AssetSnapshot(snapshotId, UUID.randomUUID(), categoryId, accountId, UUID.randomUUID(),
                LocalDate.of(2026, 1, 1), AssetClass.CASH, Market.DOMESTIC, null, null, 1_000_000L, null);
        when(assetSnapshotPort.findByIdOrThrow(snapshotId)).thenReturn(sharedSnapshot);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));

        assertThatThrownBy(() -> assetSnapshotService.unshare(snapshotId, userId))
                .isInstanceOf(SecurityException.class);

        verify(assetSnapshotPort, never()).save(any());
    }

    @Test
    @DisplayName("unshare는 이미 개인 소유면 그대로 반환(멱등)")
    void unshare_alreadyPersonal_isIdempotent() {
        when(assetSnapshotPort.findByIdOrThrow(snapshotId)).thenReturn(personalSnapshot());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));

        AssetSnapshot result = assetSnapshotService.unshare(snapshotId, userId);

        assertThat(result.groupId()).isNull();
        verify(assetSnapshotPort, never()).save(any());
    }

    // ----- 기록 점검 완료월 쓰기 차단 -----

    @Test
    @DisplayName("create는 대상 월이 마감됐으면 MonthClosedException")
    void create_closedMonth_throwsMonthClosed() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        when(financeCategoryPort.findActiveByIdOrThrow(categoryId)).thenReturn(usableCategory());
        when(financeAccountPort.findActiveByIdOrThrow(accountId)).thenReturn(ownAccount());
        doThrow(new MonthlyClosing.MonthClosedException("2026-02"))
                .when(monthlyClosingGuard).verifyMonthOpen(any(), any(), eq(COMMAND_DATE));

        assertThatThrownBy(() -> assetSnapshotService.create(userId, false, command()))
                .isInstanceOf(MonthlyClosing.MonthClosedException.class);
        verify(assetSnapshotPort, never()).save(any());
    }

    @Test
    @DisplayName("update는 기존 기록이 마감월에 있으면 차단(마감월에서 빼내기 방지)")
    void update_existingInClosedMonth_throwsMonthClosed() {
        when(assetSnapshotPort.findByIdOrThrow(snapshotId)).thenReturn(personalSnapshot());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        when(financeCategoryPort.findByIdOrThrow(categoryId)).thenReturn(usableCategory());
        doThrow(new MonthlyClosing.MonthClosedException("2026-01"))
                .when(monthlyClosingGuard).verifyMonthOpen(any(), any(), eq(CLOSED_DATE));

        assertThatThrownBy(() -> assetSnapshotService.update(snapshotId, userId, command()))
                .isInstanceOf(MonthlyClosing.MonthClosedException.class);
        verify(assetSnapshotPort, never()).save(any());
    }

    @Test
    @DisplayName("update는 대상 월(command)이 마감됐으면 차단(마감월로 넣기 방지)")
    void update_commandTargetsClosedMonth_throwsMonthClosed() {
        when(assetSnapshotPort.findByIdOrThrow(snapshotId)).thenReturn(personalSnapshot());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        when(financeCategoryPort.findByIdOrThrow(categoryId)).thenReturn(usableCategory());
        doNothing().when(monthlyClosingGuard).verifyMonthOpen(any(), any(), eq(CLOSED_DATE)); // 기존 기록 월은 정상
        doThrow(new MonthlyClosing.MonthClosedException("2026-02"))
                .when(monthlyClosingGuard).verifyMonthOpen(any(), any(), eq(COMMAND_DATE));

        assertThatThrownBy(() -> assetSnapshotService.update(snapshotId, userId, command()))
                .isInstanceOf(MonthlyClosing.MonthClosedException.class);
        verify(assetSnapshotPort, never()).save(any());
    }

    @Test
    @DisplayName("delete는 기록이 마감월에 있으면 차단")
    void delete_closedMonth_throwsMonthClosed() {
        when(assetSnapshotPort.findByIdOrThrow(snapshotId)).thenReturn(personalSnapshot());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        doThrow(new MonthlyClosing.MonthClosedException("2026-01"))
                .when(monthlyClosingGuard).verifyMonthOpen(any(), any(), eq(CLOSED_DATE));

        assertThatThrownBy(() -> assetSnapshotService.delete(snapshotId, userId))
                .isInstanceOf(MonthlyClosing.MonthClosedException.class);
        verify(assetSnapshotPort, never()).softDelete(any());
    }

    @Test
    @DisplayName("shareToGroup은 기록이 마감월에 있으면 차단")
    void shareToGroup_closedMonth_throwsMonthClosed() {
        when(assetSnapshotPort.findByIdOrThrow(snapshotId)).thenReturn(personalSnapshot());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(financeCategoryPort.findByIdOrThrow(categoryId)).thenReturn(usableCategory());
        when(financeAccountPort.findActiveByIdOrThrow(accountId)).thenReturn(ownAccount());
        doThrow(new MonthlyClosing.MonthClosedException("2026-01"))
                .when(monthlyClosingGuard).verifyMonthOpen(any(), any(), eq(CLOSED_DATE));

        assertThatThrownBy(() -> assetSnapshotService.shareToGroup(snapshotId, userId))
                .isInstanceOf(MonthlyClosing.MonthClosedException.class);
        verify(assetSnapshotPort, never()).save(any());
    }

    @Test
    @DisplayName("unshare는 기록이 마감월에 있으면 차단")
    void unshare_closedMonth_throwsMonthClosed() {
        AssetSnapshot sharedSnapshot = new AssetSnapshot(snapshotId, groupId, categoryId, accountId, userId,
                CLOSED_DATE, AssetClass.CASH, Market.DOMESTIC, null, null, 1_000_000L, null);
        when(assetSnapshotPort.findByIdOrThrow(snapshotId)).thenReturn(sharedSnapshot);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        doThrow(new MonthlyClosing.MonthClosedException("2026-01"))
                .when(monthlyClosingGuard).verifyMonthOpen(any(), any(), eq(CLOSED_DATE));

        assertThatThrownBy(() -> assetSnapshotService.unshare(snapshotId, userId))
                .isInstanceOf(MonthlyClosing.MonthClosedException.class);
        verify(assetSnapshotPort, never()).save(any());
    }

    // ----- restore (삭제 실행 취소) -----

    @Test
    @DisplayName("restore는 삭제된 기록을 조회해 접근·마감월 검사 후 포트 restore 호출")
    void restore_callsPortRestore() {
        when(assetSnapshotPort.findIncludingDeleted(snapshotId)).thenReturn(Optional.of(personalSnapshot()));
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        when(financeAccountPort.findActiveById(accountId)).thenReturn(Optional.of(new FinanceAccount(accountId, null, userId,
                FinanceAccount.Type.BANK, "은행", null, null, null, null, null)));

        assetSnapshotService.restore(snapshotId, userId);

        verify(monthlyClosingGuard).verifyMonthOpen(any(), any(), eq(CLOSED_DATE));
        verify(assetSnapshotPort).restore(snapshotId);
    }

    @Test
    @DisplayName("restore는 마감월이면 MonthClosedException, restore 미호출")
    void restore_closedMonth_throwsMonthClosed() {
        when(assetSnapshotPort.findIncludingDeleted(snapshotId)).thenReturn(Optional.of(personalSnapshot()));
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        doThrow(new MonthlyClosing.MonthClosedException("2026-01"))
                .when(monthlyClosingGuard).verifyMonthOpen(any(), any(), eq(CLOSED_DATE));

        assertThatThrownBy(() -> assetSnapshotService.restore(snapshotId, userId))
                .isInstanceOf(MonthlyClosing.MonthClosedException.class);
        verify(assetSnapshotPort, never()).restore(any());
    }

    @Test
    @DisplayName("restore는 다른 사용자 개인 기록이면 SecurityException")
    void restore_othersPersonal_throwsSecurityException() {
        AssetSnapshot others = new AssetSnapshot(snapshotId, null, categoryId, accountId, UUID.randomUUID(),
                CLOSED_DATE, AssetClass.CASH, Market.DOMESTIC, null, null, 1_000_000L, null);
        when(assetSnapshotPort.findIncludingDeleted(snapshotId)).thenReturn(Optional.of(others));
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> assetSnapshotService.restore(snapshotId, userId))
                .isInstanceOf(SecurityException.class);
        verify(assetSnapshotPort, never()).restore(any());
    }

    @Test
    @DisplayName("restore는 내 그룹이 아닌 그룹 공유 기록이면 SecurityException(그룹 공유 잠금)")
    void restore_otherGroupShared_throwsSecurityException() {
        AssetSnapshot shared = new AssetSnapshot(snapshotId, UUID.randomUUID(), categoryId, accountId, UUID.randomUUID(),
                CLOSED_DATE, AssetClass.CASH, Market.DOMESTIC, null, null, 1_000_000L, null);
        when(assetSnapshotPort.findIncludingDeleted(snapshotId)).thenReturn(Optional.of(shared));
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));

        assertThatThrownBy(() -> assetSnapshotService.restore(snapshotId, userId))
                .isInstanceOf(SecurityException.class);
        verify(assetSnapshotPort, never()).restore(any());
    }

    @Test
    @DisplayName("restore는 없는 id면 NoSuchElementException")
    void restore_unknownId_throwsNoSuchElement() {
        when(assetSnapshotPort.findIncludingDeleted(snapshotId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> assetSnapshotService.restore(snapshotId, userId))
                .isInstanceOf(java.util.NoSuchElementException.class);
        verify(assetSnapshotPort, never()).restore(any());
    }

    @Test
    @DisplayName("restore는 같은 그룹 공유 기록의 입력자가 탈퇴했으면 IllegalStateException, restore 미호출")
    void restore_leftMemberShared_throwsIllegalState() {
        UUID leaver = UUID.randomUUID();
        when(assetSnapshotPort.findIncludingDeleted(snapshotId)).thenReturn(Optional.of(new AssetSnapshot(snapshotId, groupId,
                categoryId, null, leaver, CLOSED_DATE, AssetClass.CASH, Market.DOMESTIC, null, null, 1_000_000L, null)));
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(financeMemberPort.exists(leaver)).thenReturn(false);

        assertThatThrownBy(() -> assetSnapshotService.restore(snapshotId, userId))
                .isInstanceOf(IllegalStateException.class);
        verify(assetSnapshotPort, never()).restore(any());
    }

    @Test
    @DisplayName("restore는 연결 계좌가 삭제돼 있으면 IllegalStateException, restore 미호출")
    void restore_linkedAccountDeleted_throwsIllegalState() {
        when(assetSnapshotPort.findIncludingDeleted(snapshotId)).thenReturn(Optional.of(personalSnapshot()));
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        when(financeAccountPort.findActiveById(accountId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> assetSnapshotService.restore(snapshotId, userId))
                .isInstanceOf(IllegalStateException.class);
        verify(assetSnapshotPort, never()).restore(any());
    }
}
