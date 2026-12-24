package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.AssetSnapshotStore;
import com.kista.api.finance.adapter.out.persistence.FinanceAccountStore;
import com.kista.api.finance.adapter.out.persistence.FinanceCategoryStore;
import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.adapter.out.user.FinanceMemberAdapter;
import com.kista.api.finance.domain.model.AssetSnapshot;
import com.kista.api.finance.domain.model.AssetSnapshotCommand;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.RestoreBlockedException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.UUID;

// 구 AssetService 대체 — category/subcategory enum+자유텍스트가 categoryId FK로 승격됐다.
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class AssetSnapshotService {

    private final AssetSnapshotStore assetSnapshotStore;
    private final FinanceGroupStore financeGroupStore;
    private final FinanceCategoryStore financeCategoryStore;
    private final FinanceAccountStore financeAccountStore; // 스냅샷 계좌명 조회
    private final MonthlyClosingGuard monthlyClosingGuard;
    private final FinanceMemberAdapter financeMemberAdapter; // 복구 시 입력자 탈퇴 여부 확인

    // shareToGroup=true면 소유자의 현재 그룹 소유로, false면 개인 소유로 원자적 생성한다.
    public AssetSnapshot create(UUID userId, boolean shareToGroup, AssetSnapshotCommand command) {
        return create(userId, shareToGroup, command, false);
    }

    // 일괄 등록(지난달 자산 이어 등록) 전용 — 단건 등록과 다른 예외가 둘 있다. 장부·타입 검사는 그대로다.
    // 1) 삭제된 카테고리도 허용한다. 자산은 카테고리가 지워져도 집계(루트까지 보충해 포함)와 일괄 등록 미리보기에 남고, 미리보기 항목의 categoryId가 그대로 확정 요청으로 온다.
    // 2) 그룹 기록에는 그 그룹의 기록에 이미 연결된 다른 그룹원의 개인 계좌도 허용한다(linkedInGroup). 부부 중 한 명이
    // 지난달 그룹 자산을 이어 등록할 때 배우자 계좌가 연결된 항목만 403으로 빠지지 않게.
    AssetSnapshot createCarriedOver(UUID userId, boolean shareToGroup, AssetSnapshotCommand command) {
        return create(userId, shareToGroup, command, true);
    }

    private AssetSnapshot create(UUID userId, boolean shareToGroup, AssetSnapshotCommand command,
                                 boolean carriedOver) {
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupStore);
        // 그룹 공유를 요청했는데 소속 그룹이 없으면 거부
        UUID ownerGroupId = GroupShareSupport.targetGroupId(shareToGroup, scope);
        verifyAssetCategory(scope, carriedOver ? financeCategoryStore.findByIdOrThrow(command.categoryId())
                : financeCategoryStore.findActiveByIdOrThrow(command.categoryId()), ownerGroupId);
        if (!carriedOver || !linkedInGroup(command.accountId(), ownerGroupId)) {
            verifyAccount(scope, command.accountId(), ownerGroupId);
        }
        AssetSnapshot snapshot = new AssetSnapshot(null, ownerGroupId, command.categoryId(), command.accountId(), userId,
                command.entryDate(), command.assetClass(), command.market(), command.strategy(), command.memo(), command.amount(), null);
        // 기록 점검 완료월에는 신규 등록 차단 — 들어갈 장부(그룹/개인) 기준
        monthlyClosingGuard.verifyMonthOpen(scope, snapshot, command.entryDate());
        AssetSnapshot saved = assetSnapshotStore.save(snapshot);
        log.info("[userId={}] 자산 스냅샷 등록: snapshotId={}", userId, saved.id());
        return saved;
    }

    public AssetSnapshot update(UUID snapshotId, UUID userId, AssetSnapshotCommand command) {
        AssetSnapshot existing = assetSnapshotStore.findByIdOrThrow(snapshotId);
        FinanceScope scope = FinanceAccessSupport.verifyAccessible(existing, userId, financeGroupStore);
        // 카테고리를 바꿀 때만 검사한다 — 그대로 두면 새 참조가 아니다. 카테고리가 삭제됐거나 공유 해제·그룹 이탈로
        // 장부 밖이 됐어도 금액·메모는 고칠 수 있어야 한다(유형은 생성 후 불변이라 다시 볼 필요가 없다)
        if (!Objects.equals(command.categoryId(), existing.categoryId())) {
            verifyAssetCategory(scope, financeCategoryStore.findActiveByIdOrThrow(command.categoryId()), existing.groupId());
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
        return assetSnapshotStore.save(updated);
    }

    // 지금 그룹원의 활성 개인 계좌이고 그 그룹의 기록에 이미 연결돼 있는가 — 그룹원에게 이미 보이는 연결만 이어 간다.
    // 내 개인 기록에만 연결된 계좌(예전 그룹 계좌, 공유 해제된 계좌)는 여기 들지 않아 그룹에 새로 드러나지 않는다
    private boolean linkedInGroup(UUID accountId, UUID groupId) {
        return accountId != null && groupId != null
                && financeAccountStore.findActiveById(accountId)
                .filter(account -> account.groupId() == null)
                .flatMap(account -> financeGroupStore.findCurrentGroupId(account.userId()))
                .filter(groupId::equals)
                .isPresent()
                && assetSnapshotStore.existsInGroupByAccountId(accountId, groupId);
    }

    // 연결 계좌가 있으면 활성 계좌(없거나 삭제됐으면 404)이고 이 기록이 속한 장부에서 연결할 수 있는지 확인한다.
    private void verifyAccount(FinanceScope scope, UUID accountId, UUID recordGroupId) {
        if (accountId != null) {
            scope.verifyReferable(financeAccountStore.findActiveByIdOrThrow(accountId), recordGroupId);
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
        AssetSnapshot existing = assetSnapshotStore.findByIdOrThrow(snapshotId);
        FinanceScope scope = FinanceAccessSupport.verifyAccessible(existing, userId, financeGroupStore);
        // 마감월 기록은 삭제도 차단
        monthlyClosingGuard.verifyMonthOpen(scope, existing, existing.entryDate());
        assetSnapshotStore.softDelete(snapshotId);
        log.info("[userId={}] 자산 스냅샷 삭제: snapshotId={}", userId, snapshotId);
    }

    // 삭제 실행 취소 — 삭제와 같은 접근(그룹 공유 잠금)·마감월 검사. 이미 활성이면 그대로(멱등)
    public void restore(UUID snapshotId, UUID userId) {
        AssetSnapshot existing = assetSnapshotStore.findIncludingDeleted(snapshotId)
                .orElseThrow(() -> new NoSuchElementException("자산 기록을 찾을 수 없습니다: " + snapshotId));
        FinanceScope scope = FinanceAccessSupport.verifyRestorable(existing, userId, financeGroupStore, financeMemberAdapter);
        monthlyClosingGuard.verifyMonthOpen(scope, existing, existing.entryDate());
        // 계좌 삭제는 활성 스냅샷이 있으면 막힌다 — 그 뒤 스냅샷만 되살려 삭제된 계좌에 묶이지 않게 한다
        if (existing.accountId() != null && financeAccountStore.findActiveById(existing.accountId()).isEmpty()) {
            throw new RestoreBlockedException("연결된 계좌가 삭제되어 복구할 수 없습니다.");
        }
        assetSnapshotStore.restore(snapshotId);
        log.info("[userId={}] 자산 스냅샷 복구: snapshotId={}", userId, snapshotId);
    }

    // 개인 소유 자산 기록을 소유자가 자신의 현재 그룹으로 전환한다. 본인 것만 전환 가능(그룹 멤버 전체 아님).
    public AssetSnapshot shareToGroup(UUID snapshotId, UUID userId) {
        AssetSnapshot existing = assetSnapshotStore.findByIdOrThrow(snapshotId);
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupStore);
        // 마감월 기록은 그룹 공유 전환도 차단 — 개인 기록 판정이 소유자 현재 그룹 마감까지 보므로 옮겨 갈 그룹 장부도 덮는다
        // 그룹 소유가 되므로 카테고리·연결 계좌도 그 그룹에서 쓸 수 있어야 한다
        return GroupShareSupport.share(existing, scope, "본인 소유 자산 기록만 그룹에 공유할 수 있습니다", "자산 기록", s -> {
            verifyAssetCategory(scope, financeCategoryStore.findByIdOrThrow(s.categoryId()), scope.groupId());
            verifyAccount(scope, s.accountId(), scope.groupId());
            monthlyClosingGuard.verifyMonthOpen(scope, s, s.entryDate());
        }, assetSnapshotStore::save);
    }

    // 그룹 공유 자산 기록을 개인 소유로 되돌린다. 소유자는 그대로 유지, groupId만 null로.
    // 같은 그룹 멤버면 누구든 가능(소유자 한정 아님).
    public AssetSnapshot unshare(UUID snapshotId, UUID userId) {
        AssetSnapshot existing = assetSnapshotStore.findByIdOrThrow(snapshotId);
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupStore);
        // 마감월 기록은 귀속 해제도 차단 — 나가는 그룹 장부와 들어갈 소유자 개인 장부 둘 다
        return GroupShareSupport.unshare(existing, scope, financeGroupStore, "자산 기록", s -> {
            monthlyClosingGuard.verifyMonthOpen(scope, s, s.entryDate());
            monthlyClosingGuard.verifyMonthOpen(scope, s.withGroupId(null), s.entryDate());
        }, assetSnapshotStore::save);
    }
}
