package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.AssetSnapshotStore;
import com.kista.api.finance.adapter.out.persistence.FinanceAccountStore;
import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.adapter.out.user.FinanceMemberAdapter;
import com.kista.api.finance.domain.model.FinanceAccount;
import com.kista.api.finance.domain.model.FinanceAccountCommand;
import com.kista.api.finance.domain.model.FinanceScope;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class FinanceAccountService {

    private final FinanceAccountStore accountStore;
    private final FinanceGroupStore financeGroupStore;
    private final AssetSnapshotStore assetSnapshotStore;
    private final FinanceMemberAdapter financeMemberAdapter; // 복구 시 입력자 탈퇴 여부 확인

    @Transactional(readOnly = true)
    public List<FinanceAccount> list(UUID userId) {
        return accountStore.findMyScope(FinanceAccessSupport.scopeOf(userId, financeGroupStore));
    }

    // 활성 계좌 단건 — 수정과 같은 접근 검사(내 개인 계좌 또는 현재 그룹 공유 계좌)
    @Transactional(readOnly = true)
    public FinanceAccount get(UUID accountId, UUID userId) {
        return FinanceAccessSupport.loadAccessible(
                accountStore::findActiveByIdOrThrow, accountId, userId, financeGroupStore);
    }

    // 신규 등록은 기본 개인 소유. shareToGroup=true면 등록자의 현재 그룹 소유로 원자적 생성.
    public FinanceAccount create(UUID userId, boolean shareToGroup, FinanceAccountCommand command) {
        // 대상 그룹은 클라가 아닌 서버가 현재 그룹으로 해석 — 단건 share PATCH와 동일 모델
        UUID ownerGroupId = GroupShareSupport.targetGroupId(shareToGroup, FinanceAccessSupport.scopeOf(userId, financeGroupStore));
        verifyAccountNoFree(command.accountNo(), userId, ownerGroupId, null);
        FinanceAccount account = new FinanceAccount(null, ownerGroupId, userId, command.accountType(),
                command.name(), command.accountNo(), command.memo(), command.institution(), command.owner(), null);
        FinanceAccount saved = accountStore.save(account);
        log.info("[userId={}] 계좌 등록: accountId={}", userId, saved.id());
        return saved;
    }

    public FinanceAccount update(UUID accountId, UUID userId, FinanceAccountCommand command) {
        // findByIdOrThrow(삭제된 계좌도 조회됨)를 쓰면 안 됨 — FinanceAccount에 deletedAt이 없어
        // save() merge 시 삭제 상태가 조용히 풀려버린다(코드리뷰에서 발견, 2026-08-19).
        FinanceAccount existing = FinanceAccessSupport.loadAccessible(
                accountStore::findActiveByIdOrThrow, accountId, userId, financeGroupStore);
        verifyAccountNoFree(command.accountNo(), existing.userId(), existing.groupId(), accountId);
        return accountStore.save(existing.with(command));
    }

    // 내가 볼 수 있는 활성 자산 기록이 연결돼 있으면 409. 볼 수 없는 연결(그룹 이탈 뒤 남은 것)은 막지 않고 끊지도 않는다 —
    // 요청자가 풀 방법이 없고, 계좌는 소프트 삭제라 그 기록은 계좌 이름을 그대로 보여 준다(AssetSnapshotStore.existsVisibleByAccountId)
    public void delete(UUID accountId, UUID userId) {
        FinanceAccount existing = accountStore.findByIdOrThrow(accountId);
        FinanceScope scope = FinanceAccessSupport.verifyAccessible(existing, userId, financeGroupStore);
        if (assetSnapshotStore.existsVisibleByAccountId(accountId, scope)) {
            throw new FinanceAccount.LinkedAssetSnapshotsException();
        }
        accountStore.softDelete(accountId);
        log.info("[userId={}] 계좌 삭제: accountId={}", userId, accountId);
    }

    // 삭제 실행 취소 — 삭제와 같은 접근(그룹 공유 잠금) 검사. 삭제 뒤 같은 장부에 같은 계좌번호가 새로 등록됐으면 409
    public void restore(UUID accountId, UUID userId) {
        FinanceAccount existing = accountStore.findByIdOrThrow(accountId);
        FinanceAccessSupport.verifyRestorable(existing, userId, financeGroupStore, financeMemberAdapter);
        verifyAccountNoFree(existing.accountNo(), existing.userId(), existing.groupId(), accountId);
        accountStore.restore(accountId);
        log.info("[userId={}] 계좌 복구: accountId={}", userId, accountId);
    }

    // 개인 소유 계좌를 소유자가 자신의 현재 그룹으로 전환한다. 본인 것만 전환 가능(그룹 멤버 전체 아님).
    public FinanceAccount shareToGroup(UUID accountId, UUID userId) {
        FinanceAccount existing = accountStore.findActiveByIdOrThrow(accountId);
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupStore);
        // 그룹 장부로 옮기므로 그 그룹에 같은 계좌번호가 있으면 409
        return GroupShareSupport.share(existing, scope, "본인 소유 계좌만 그룹에 공유할 수 있습니다", "계좌",
                a -> verifyAccountNoFree(a.accountNo(), a.userId(), scope.groupId(), a.id()), accountStore::save);
    }

    // 그룹 공유 계좌를 개인 소유로 되돌린다. 소유자는 그대로 유지, groupId만 null로.
    public FinanceAccount unshare(UUID accountId, UUID userId) {
        FinanceAccount existing = accountStore.findActiveByIdOrThrow(accountId);
        // 소유자 개인 장부로 옮기므로 그 장부에 같은 계좌번호가 있으면 409
        return GroupShareSupport.unshare(existing, FinanceAccessSupport.scopeOf(userId, financeGroupStore), financeGroupStore, "계좌",
                a -> verifyAccountNoFree(a.accountNo(), a.userId(), null, a.id()), accountStore::save);
    }

    // 계좌번호가 들어갈 장부(ledgerGroupId가 있으면 그 그룹, 없으면 ledgerUserId의 개인 장부)에서 겹치지 않는지 — 겹치면 409.
    // 다른 장부·다른 사용자의 같은 번호는 허용한다. 계좌번호 없는 계좌는 검사하지 않는다
    private void verifyAccountNoFree(String accountNo, UUID ledgerUserId, UUID ledgerGroupId, UUID excludeId) {
        if (accountNo != null && accountStore.existsByAccountNo(accountNo, ledgerUserId, ledgerGroupId, excludeId)) {
            throw new FinanceAccount.DuplicateAccountNoException();
        }
    }
}
