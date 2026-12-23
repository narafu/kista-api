package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.AssetSnapshotStore;
import com.kista.api.finance.adapter.out.persistence.FinanceAccountStore;
import com.kista.api.finance.adapter.out.persistence.FinanceBudgetStore;
import com.kista.api.finance.adapter.out.persistence.FinanceCategoryStore;
import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.adapter.out.persistence.FinanceTransactionStore;
import com.kista.api.finance.domain.model.FinanceGroup;
import com.kista.api.finance.domain.model.FinanceGroupMember;
import com.kista.api.finance.domain.model.GroupHandover;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("FinanceUserDataEraseService 단위 테스트")
class FinanceUserDataEraseServiceTest {

    @Mock FinanceTransactionStore financeTransactionStore;
    @Mock AssetSnapshotStore assetSnapshotStore;
    @Mock FinanceAccountStore financeAccountStore;
    @Mock FinanceCategoryStore financeCategoryStore;
    @Mock FinanceBudgetStore financeBudgetStore;
    @Mock FinanceGroupStore financeGroupStore;

    @InjectMocks FinanceUserDataEraseService service;

    private final UUID userId = UUID.randomUUID();
    private final UUID groupId = UUID.randomUUID();

    private FinanceGroup sharedGroup() {
        return new FinanceGroup(groupId, null);
    }

    private void fire() {
        service.eraseUserData(userId);
    }

    @Test
    @DisplayName("userId 단위로 재무 기록을 정리하고, 그룹 통째 삭제 대신 멤버십만 정리한다")
    void onUserDeleted_scopesFinanceCleanupByUserId() {
        when(financeGroupStore.findByMemberUserId(userId)).thenReturn(List.of());

        fire();

        verify(financeTransactionStore).softDeleteByUserId(userId);
        verify(assetSnapshotStore).softDeleteByUserId(userId);
        verify(financeAccountStore).softDeleteByUserId(userId);
        verify(financeCategoryStore).softDeleteByUserId(userId);
        verify(financeBudgetStore).deleteByUserId(userId);
    }

    @Test
    @DisplayName("마지막 멤버가 탈퇴하면(남은 활성 멤버 0명) 그룹도 소프트 삭제된다")
    void onUserDeleted_lastMemberOfGroup_softDeletesGroup() {
        when(financeGroupStore.findByMemberUserId(userId)).thenReturn(List.of(sharedGroup()));
        when(financeGroupStore.findRole(groupId, userId)).thenReturn(Optional.of(FinanceGroup.MemberRole.OWNER));
        when(financeGroupStore.findActiveMembers(groupId)).thenReturn(List.of());

        fire();

        verify(financeGroupStore).softDeleteMembership(groupId, userId);
        verify(financeGroupStore).softDelete(groupId);
        verify(financeGroupStore, never()).updateMemberRole(any(), any(), any());
    }

    @Test
    @DisplayName("탈퇴 사용자가 유일한 OWNER였고 다른 멤버가 남아 있으면 가장 먼저 합류한 멤버가 새 OWNER로 승격된다")
    void onUserDeleted_soleOwnerWithRemainingMembers_promotesEarliestMember() {
        UUID remainingUserId = UUID.randomUUID();
        when(financeGroupStore.findByMemberUserId(userId)).thenReturn(List.of(sharedGroup()));
        when(financeGroupStore.findRole(groupId, userId)).thenReturn(Optional.of(FinanceGroup.MemberRole.OWNER));
        when(financeGroupStore.findActiveMembers(groupId)).thenReturn(List.of(
                new FinanceGroupMember(UUID.randomUUID(), groupId, remainingUserId,
                        FinanceGroup.MemberRole.MEMBER, Instant.now(), null)));

        fire();

        verify(financeGroupStore).updateMemberRole(groupId, remainingUserId, FinanceGroup.MemberRole.OWNER);
        verify(financeGroupStore, never()).softDelete(any());
    }

    @Test
    @DisplayName("탈퇴 사용자가 일반 MEMBER였고 다른 멤버가 남아 있으면 승격도 그룹 삭제도 없다")
    void onUserDeleted_plainMemberWithRemainingMembers_noPromotionNoDeletion() {
        UUID remainingOwnerId = UUID.randomUUID();
        when(financeGroupStore.findByMemberUserId(userId)).thenReturn(List.of(sharedGroup()));
        when(financeGroupStore.findRole(groupId, userId)).thenReturn(Optional.of(FinanceGroup.MemberRole.MEMBER));
        when(financeGroupStore.findActiveMembers(groupId)).thenReturn(List.of(
                new FinanceGroupMember(UUID.randomUUID(), groupId, remainingOwnerId,
                        FinanceGroup.MemberRole.OWNER, Instant.now(), null)));

        fire();

        verify(financeGroupStore, never()).updateMemberRole(any(), any(), any());
        verify(financeGroupStore, never()).softDelete(any());
    }

    @Test
    @DisplayName("멤버십 정리·승계 → 그룹 구조 데이터 OWNER 이관 → 입력자 기준 정리 순서로 실행한다")
    void onUserDeleted_reassignsGroupStructureAfterSuccessionBeforeDeletion() {
        when(financeGroupStore.findByMemberUserId(userId)).thenReturn(List.of(sharedGroup()));
        when(financeGroupStore.findRole(groupId, userId)).thenReturn(Optional.of(FinanceGroup.MemberRole.OWNER));
        when(financeGroupStore.findActiveMembers(groupId)).thenReturn(List.of(
                new FinanceGroupMember(UUID.randomUUID(), groupId, UUID.randomUUID(), FinanceGroup.MemberRole.MEMBER, Instant.now(), null)));
        GroupHandover handover = new GroupHandover(groupId, userId, UUID.randomUUID());
        when(financeGroupStore.findHandovers(userId)).thenReturn(List.of(handover));

        fire();

        InOrder order = inOrder(financeGroupStore, financeCategoryStore, financeAccountStore, financeBudgetStore);
        order.verify(financeGroupStore).updateMemberRole(any(), any(), any());
        order.verify(financeCategoryStore).reassignGroupOwned(handover);
        order.verify(financeAccountStore).reassignGroupOwned(handover);
        order.verify(financeBudgetStore).reassignGroupOwned(handover);
        order.verify(financeAccountStore).softDeleteByUserId(userId);
        order.verify(financeCategoryStore).softDeleteByUserId(userId);
        order.verify(financeBudgetStore).deleteByUserId(userId);
    }
}
