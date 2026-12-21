package com.kista.api.finance.application.service;

import com.kista.api.finance.domain.model.AssetClass;
import com.kista.api.finance.domain.model.AssetSnapshot;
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

import java.time.YearMonth;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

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
        return create(userId, shareToGroup, command, null);
    }

    // 일괄 등록(지난달 자산 이어 등록) 전용 — 삭제된 카테고리도 허용한다(L8의 유일한 예외). 자산은 카테고리가 지워져도
    // 집계(루트까지 보충해 포함)와 일괄 등록 미리보기에 남고, 미리보기 항목의 categoryId가 그대로 확정 요청으로 온다.
    // 장부·타입 검사는 그대로다.
    AssetSnapshot createCarriedOver(UUID userId, boolean shareToGroup, AssetSnapshotCommand command) {
        return create(userId, shareToGroup, command, command.categoryId());
    }

    private AssetSnapshot create(UUID userId, boolean shareToGroup, AssetSnapshotCommand command, UUID keptCategoryId) {
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupPort);
        // 그룹 공유를 요청했는데 소속 그룹이 없으면 거부
        UUID ownerGroupId = GroupShareSupport.targetGroupId(shareToGroup, scope);
        verifyAssetCategory(scope, command.categoryId(), ownerGroupId, keptCategoryId);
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
        verifyAssetCategory(scope, command.categoryId(), existing.groupId(), existing.categoryId());
        // 연결 계좌를 바꿀 때만 검사한다 — 그대로 두는 계좌는 새 참조가 아니다(그룹원이 남의 개인 계좌가 연결된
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

    // 연결 계좌가 있으면 활성 계좌(없거나 삭제됐으면 404)이고 이 기록이 속한 장부에서 연결할 수 있는지 확인한다(L5).
    private void verifyAccount(FinanceScope scope, UUID accountId, UUID recordGroupId) {
        if (accountId != null) {
            scope.verifyReferable(financeAccountPort.findActiveByIdOrThrow(accountId), recordGroupId);
        }
    }

    // categoryId가 이 기록이 속한 장부에서 쓸 수 있고(시스템이거나 내 장부 것, 그룹 기록이면 그 그룹 것) type=ASSET인지 확인한다.
    // 새로 참조하는 카테고리는 활성이어야 한다(keptId — FinanceAccessSupport.referenceCategory)
    private void verifyAssetCategory(FinanceScope scope, UUID categoryId, UUID recordGroupId, UUID keptId) {
        FinanceCategory category = FinanceAccessSupport.referenceCategory(financeCategoryPort, categoryId, keptId);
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
            verifyAssetCategory(scope, s.categoryId(), scope.groupId(), s.categoryId());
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
}
