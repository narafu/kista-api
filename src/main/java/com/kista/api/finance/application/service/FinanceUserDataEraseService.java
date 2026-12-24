package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.AssetSnapshotStore;
import com.kista.api.finance.adapter.out.persistence.FinanceAccountStore;
import com.kista.api.finance.adapter.out.persistence.FinanceBudgetStore;
import com.kista.api.finance.adapter.out.persistence.FinanceCategoryStore;
import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.adapter.out.persistence.FinanceTransactionStore;
import com.kista.api.finance.adapter.out.persistence.MonthlyClosingStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

// 사용자 탈퇴 cascade — finance 소유 재무 기록(userId 축) + 그룹 멤버십 정리.
// 그룹 승계는 read-write-read-write라 저장소 호출이 한 트랜잭션 안에서 원자적으로 실행돼야 한다 —
// 경계는 FinanceUserCascadeListener(REQUIRES_NEW)가 열고 여기선 합류한다. 다시 돌려도 결과가 같다(멱등).
@Slf4j
@Service
@RequiredArgsConstructor
public class FinanceUserDataEraseService {

    private final FinanceTransactionStore financeTransactionStore;
    private final AssetSnapshotStore assetSnapshotStore;
    private final FinanceAccountStore financeAccountStore;
    private final FinanceCategoryStore financeCategoryStore;
    private final FinanceBudgetStore financeBudgetStore;
    private final FinanceGroupStore financeGroupStore;
    private final MonthlyClosingStore monthlyClosingStore;

    // 호출자 트랜잭션 합류 — 리스너가 REQUIRES_NEW로 경계를 연다
    @Transactional
    public void eraseUserData(UUID userId) {
        // 1) 그룹 멤버십 정리 — 이 사용자가 속한 모든 그룹에서 멤버십을 소프트 삭제하고, 그 결과 활성 멤버가 0명이 된
        // 그룹은 그룹 자체도 소프트 삭제, OWNER였으면 승계까지 처리한다(FinanceGroupService.leaveGroup과 동일 규칙 —
        // GroupMembershipSupport로 공유). 이관 대상 OWNER가 정해지도록 구조 데이터 이관보다 먼저 한다.
        for (var group : financeGroupStore.findByMemberUserId(userId)) {
            financeGroupStore.lockGroup(group.id()); // 동시 이탈과 승계 판정이 엇갈리지 않게
            GroupMembershipSupport.removeMemberAndHandleSuccession(financeGroupStore, group.id(), userId);
        }

        // 2) 그룹 구조 데이터 이관 — 탈퇴자가 만든 그룹 카테고리·공유 계좌·그룹 예산은 남은 그룹원의 장부 뼈대라
        // 지우지 않고 그 그룹의 현재 OWNER에게 넘긴다(이미 떠난 그룹 몫 포함). 남은 멤버가 없어 사라진 그룹 몫만 3)에서 지운다.
        for (var handover : financeGroupStore.findHandovers(userId)) {
            financeCategoryStore.reassignGroupOwned(handover);
            financeAccountStore.reassignGroupOwned(handover);
            financeBudgetStore.reassignGroupOwned(handover);
        }

        // 3) 재무 기록 — userId(입력자) 단위로 정리한다. 그룹을 통째로 지우면 배우자 등 다른 그룹원의 데이터까지 함께
        // 삭제되므로, 소유 축인 group_id가 아니라 입력자 축으로 스코프한다. 거래·자산은 그룹 공유분도 입력자 기준으로
        // 소프트 삭제한다(문서화된 결정). 구조 데이터는 2)에서 넘기지 못한 개인·사라진 그룹 몫만 남아 있다.
        financeTransactionStore.softDeleteByUserId(userId);
        assetSnapshotStore.softDeleteByUserId(userId);
        financeAccountStore.softDeleteByUserId(userId);
        financeCategoryStore.softDeleteByUserId(userId);
        financeBudgetStore.deleteByUserId(userId);
    }

    // 탈퇴 30일 뒤 — eraseUserData가 소프트 삭제한 행을 하드 삭제한다. 그룹 OWNER에게 넘긴 구조 데이터는 입력자가 이미 바뀌어 대상이 아니다.
    // 참조하는 쪽(기록)부터 지운다. 다시 돌려도 결과가 같다(멱등)
    @Transactional
    public void purgeUserData(UUID userId) {
        eraseUserData(userId); // 탈퇴 때 정리가 실패했거나 누락된 사용자도 여기서 마저 지운다 — 비식별화된 사용자는 다시 대상이 되지 않는다
        assetSnapshotStore.purgeByUserId(userId);
        financeTransactionStore.purgeByUserId(userId);
        int keptAccounts = financeAccountStore.purgeByUserId(userId);
        int keptCategories = financeCategoryStore.purgeByUserId(userId);
        financeGroupStore.deleteInvitationsByUserId(userId);
        monthlyClosingStore.deletePersonalByUserId(userId);
        if (keptAccounts > 0 || keptCategories > 0) {
            log.info("[userId={}] 다른 사용자가 참조해 남긴 가계부 계좌 {}건, 카테고리 {}건", userId, keptAccounts, keptCategories);
        }
    }
}
