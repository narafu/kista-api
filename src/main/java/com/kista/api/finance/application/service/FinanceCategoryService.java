package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.FinanceCategoryStore;
import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.adapter.out.user.FinanceMemberAdapter;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceCategoryCommand;
import com.kista.api.finance.domain.model.FinanceCategoryNode;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.RestoreBlockedException;
import com.kista.api.ops.application.event.AdminActionPerformedEvent;
import com.kista.api.ops.domain.model.AuditAction;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class FinanceCategoryService {

    private final FinanceCategoryStore categoryStore;
    private final FinanceGroupStore financeGroupStore;
    private final FinanceMemberAdapter financeMemberAdapter; // 복구 시 입력자 탈퇴 여부 확인
    private final ApplicationEventPublisher eventPublisher; // 시스템 카테고리 변경 감사 기록 — ops가 같은 트랜잭션에서 저장

    // 조회 스코프는 항상 호출자의 현재 소속 그룹(서버 판단) — type null이면 전체 타입. sortOrder 순 flat 목록.
    @Transactional(readOnly = true)
    List<FinanceCategory> list(UUID userId, FinanceCategory.Type type) {
        return categoryStore.findSelectable(FinanceAccessSupport.scopeOf(userId, financeGroupStore), type).stream()
                .sorted(Comparator.comparingInt(FinanceCategory::sortOrder))
                .toList();
    }

    // list()를 트리로 엮는다 — 사용자 카테고리 목록 API가 쓴다
    @Transactional(readOnly = true)
    public List<FinanceCategoryNode> listTree(UUID userId, FinanceCategory.Type type) {
        return FinanceCategoryNode.treeOf(list(userId, type));
    }

    // shareToGroup=true면 현재 소속 그룹 소유로, false면 개인 소유로 생성한다.
    // 무그룹인데 shareToGroup=true면 거부.
    public FinanceCategory create(UUID userId, boolean shareToGroup, FinanceCategoryCommand command) {
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupStore);
        FinanceCategory parent = resolveParent(command.parentId(), scope, command.type());
        // 그룹 공유 생성을 요청했는데 소속 그룹이 없으면 거부
        UUID ownerGroupId = GroupShareSupport.targetGroupId(shareToGroup, scope);
        // 하위는 부모와 같은 장부에만 만든다 — 그룹 부모 아래는 그 그룹 하위, 개인 부모 아래는 본인 개인 하위,
        // 시스템 부모 아래는 어느 쪽이든. 다른 장부 하위가 섞이면 공유 해제·삭제가 남의 카테고리를 함께 바꾸거나 고아를 만든다
        if (parent != null && !parent.canParent(userId, ownerGroupId)) {
            throw new IllegalArgumentException(parent.groupId() != null
                    ? "그룹 공유 카테고리 아래에는 그 그룹 공유 카테고리만 만들 수 있습니다."
                    : "개인 카테고리 아래에는 본인 개인 카테고리만 만들 수 있습니다.");
        }
        FinanceCategory category = new FinanceCategory(null, ownerGroupId, command.parentId(), userId,
                command.type(), command.name(), command.sortOrder(), null);
        FinanceCategory saved = categoryStore.save(category);
        log.info("[userId={}] 카테고리 등록: categoryId={}", userId, saved.id());
        return saved;
    }

    public FinanceCategory update(UUID categoryId, UUID userId, FinanceCategoryCommand command) {
        // findByIdOrThrow(삭제된 카테고리도 조회됨)를 쓰면 안 됨 — FinanceCategory에 deletedAt이 없어
        // save() merge 시 삭제 상태가 조용히 풀려버린다(코드리뷰에서 발견, 2026-08-19, FinanceAccountService와 동일 결함).
        FinanceCategory existing = categoryStore.findActiveByIdOrThrow(categoryId);
        if (existing.isSystem()) {
            throw new SecurityException("시스템 카테고리는 수정할 수 없습니다");
        }
        FinanceAccessSupport.verifyAccessible(existing, userId, financeGroupStore);
        // type·parentId는 생성 후 불변 — 커맨드에 값이 실려와도 무시하고 기존 값을 유지한다(FinanceCategory.with).
        return categoryStore.save(existing.with(command));
    }

    // 개인 소유 카테고리를 소유자가 자신의 현재 그룹으로 전환한다. 같은 장부(본인 개인)의 활성 하위(임의 depth)도 함께 옮긴다 —
    // 삭제된 하위와 다른 장부 하위(하위 소유 강제 이전 데이터)는 남는다. 옮겼을 때 그룹에 같은 부모·같은 이름이 있으면 409
    public FinanceCategory shareToGroup(UUID categoryId, UUID userId) {
        FinanceCategory existing = categoryStore.findActiveByIdOrThrow(categoryId);
        if (existing.isSystem()) {
            throw new SecurityException("시스템 카테고리는 공유할 수 없습니다");
        }
        FinanceScope scope = FinanceAccessSupport.scopeOf(userId, financeGroupStore);
        Set<UUID> ids = sameLedgerSubtree(existing, categoryStore.findActiveDescendants(categoryId));
        return GroupShareSupport.share(existing, scope, "본인 소유 카테고리만 그룹에 공유할 수 있습니다", "카테고리(하위 포함)",
                c -> {
                    verifyParentLedger(c, scope.groupId(), "상위 카테고리가 이 그룹에 공유돼 있지 않아 하위만 공유할 수 없습니다: ");
                    verifyNoNameConflict(ids, scope.groupId());
                },
                shared -> {
                    categoryStore.moveToLedger(shared, ids);
                    return shared;
                });
    }

    // 그룹 공유 카테고리를 입력자 개인 소유로 되돌린다. 같은 그룹 멤버면 누구든 가능. 활성 하위(임의 depth)도 함께 되돌아가는데,
    // 하위에 다른 사람이 만든 것(또는 다른 장부 것)이 있으면 그 사람 카테고리가 남의 개인 트리 아래 고아가 되므로 409로 거부한다.
    // 되돌렸을 때 입력자 개인 장부에 같은 부모·같은 이름이 있으면 409
    public FinanceCategory unshare(UUID categoryId, UUID userId) {
        FinanceCategory existing = categoryStore.findActiveByIdOrThrow(categoryId);
        if (existing.isSystem()) {
            throw new SecurityException("시스템 카테고리는 공유 해제할 수 없습니다");
        }
        List<FinanceCategory> descendants = categoryStore.findActiveDescendants(categoryId);
        Set<UUID> ids = sameLedgerSubtree(existing, descendants);
        return GroupShareSupport.unshare(existing, FinanceAccessSupport.scopeOf(userId, financeGroupStore), financeGroupStore, "카테고리(하위 포함)", c -> {
            verifyParentLedger(c, null, "상위 카테고리가 개인 소유가 아니라 하위만 공유 해제할 수 없습니다: ");
            verifyNoForeignDescendant(descendants, d -> c.sameLedgerAs(d) && c.isOwnedBy(d.userId()),
                    "다른 사람이 만든 하위 카테고리가 있어 공유 해제할 수 없습니다: ");
            verifyNoNameConflict(ids, null);
        }, personal -> {
            categoryStore.moveToLedger(personal, ids);
            return personal;
        });
    }

    // 같은 장부의 활성 하위(임의 depth)도 함께 소프트 삭제한다. 다른 장부 하위가 섞여 있으면 남의 카테고리까지 지우게 되므로 409
    public void delete(UUID categoryId, UUID userId) {
        FinanceCategory existing = categoryStore.findByIdOrThrow(categoryId);
        if (existing.isSystem()) {
            throw new SecurityException("시스템 카테고리는 삭제할 수 없습니다");
        }
        FinanceAccessSupport.verifyAccessible(existing, userId, financeGroupStore);
        List<FinanceCategory> descendants = categoryStore.findActiveDescendants(categoryId);
        verifyNoForeignDescendant(descendants, existing::sameLedgerAs, "다른 장부의 하위 카테고리가 있어 삭제할 수 없습니다: ");
        categoryStore.softDeleteAll(sameLedgerSubtree(existing, descendants));
        log.info("[userId={}] 카테고리 삭제: categoryId={}", userId, categoryId);
    }

    // 삭제 실행 취소 — 삭제와 같은 검사(시스템 거부·그룹 공유 잠금). 함께 삭제된 같은 장부 하위 세대도 복구한다
    public void restore(UUID categoryId, UUID userId) {
        FinanceCategory existing = categoryStore.findByIdOrThrow(categoryId);
        if (existing.isSystem()) {
            throw new SecurityException("시스템 카테고리는 복구할 수 없습니다");
        }
        FinanceAccessSupport.verifyRestorable(existing, userId, financeGroupStore, financeMemberAdapter);
        if (existing.parentId() != null) {
            // 부모가 삭제돼 있으면 되살려도 선택 목록에 닿지 않는 고아가 된다
            FinanceCategory parent = categoryStore.findActiveById(existing.parentId())
                    .orElseThrow(() -> new RestoreBlockedException("상위 카테고리가 삭제되어 복구할 수 없습니다."));
            // 삭제된 뒤 부모가 공유 전환·해제됐으면 장부가 달라 트리에 섞인다
            if (!parent.canParent(existing.userId(), existing.groupId())) {
                throw new RestoreBlockedException("상위 카테고리와 공유 상태가 달라 복구할 수 없습니다.");
            }
        }
        categoryStore.restoreWithChildren(existing);
        log.info("[userId={}] 카테고리 복구: categoryId={}", userId, categoryId);
    }

    // 대상과 함께 바꿀 id(공유 전환·해제·삭제 공용) — 대상 + 같은 장부의 활성 하위만 따라 내려간 것
    private static Set<UUID> sameLedgerSubtree(FinanceCategory root, List<FinanceCategory> descendants) {
        return FinanceCategory.subtreeIds(descendants.stream().filter(root::sameLedgerAs).toList(), root.id());
    }

    // 하위 중 함께 바꿀 수 없는 것이 있으면 이름을 담아 409
    private static void verifyNoForeignDescendant(List<FinanceCategory> descendants, Predicate<FinanceCategory> movable, String message) {
        String foreign = descendants.stream().filter(movable.negate()).map(FinanceCategory::name).distinct()
                .collect(Collectors.joining(", "));
        if (!foreign.isEmpty()) {
            throw new FinanceCategory.SubtreeConflictException(message + foreign);
        }
    }

    // 옮긴 뒤에도 부모와 같은 장부(또는 시스템 부모)인지 — 하위만 옮기면 다른 그룹원의 트리에서 사라지고, 부모의 삭제·해제도 막힌다.
    // 부모와 갈라진 예전 데이터를 부모 장부로 되돌리는 방향은 통과한다
    private void verifyParentLedger(FinanceCategory moved, UUID targetGroupId, String message) {
        if (moved.parentId() == null || Objects.equals(moved.groupId(), targetGroupId)) {
            return; // 루트이거나 이미 목표 장부(멱등)
        }
        FinanceCategory parent = categoryStore.findByIdOrThrow(moved.parentId());
        if (!parent.canParent(moved.userId(), targetGroupId)) {
            throw new FinanceCategory.SubtreeConflictException(message + parent.name());
        }
    }

    // 옮길 카테고리가 대상 장부(targetGroupId, null이면 입력자 개인)에서 같은 부모·같은 이름과 겹치면 겹친 이름을 담아 409
    private void verifyNoNameConflict(Set<UUID> ids, UUID targetGroupId) {
        List<String> conflicts = categoryStore.findNameConflicts(ids, targetGroupId);
        if (!conflicts.isEmpty()) {
            throw new FinanceCategory.DuplicateNameException(String.join(", ", conflicts));
        }
    }

    // 시스템(그룹 공용) 카테고리 admin 관리(listSystem·createSystem·updateSystem·deleteSystem) — /api/admin/finance/categories 전용, 그룹 개념이 없다.
    // type null이면 전체 타입. sortOrder 순 flat 목록.
    @Transactional(readOnly = true)
    List<FinanceCategory> listSystem(FinanceCategory.Type type) {
        return categoryStore.findSystem(type).stream()
                .sorted(Comparator.comparingInt(FinanceCategory::sortOrder))
                .toList();
    }

    // listSystem()을 트리로 엮는다 — 관리자 시스템 카테고리 목록 API가 쓴다
    @Transactional(readOnly = true)
    public List<FinanceCategoryNode> listSystemTree(FinanceCategory.Type type) {
        return FinanceCategoryNode.treeOf(listSystem(type));
    }

    public FinanceCategory createSystem(UUID adminId, FinanceCategoryCommand command) {
        FinanceCategory parent = findParent(command.parentId(), command.type());
        if (parent != null && !parent.isSystem()) {
            throw new IllegalArgumentException("다른 그룹의 카테고리를 부모로 지정할 수 없습니다.");
        }
        FinanceCategory category = new FinanceCategory(null, null, command.parentId(), null,
                command.type(), command.name(), command.sortOrder(), null);
        FinanceCategory saved = categoryStore.save(category);
        log.info("시스템 카테고리 등록: adminId={}, categoryId={}", adminId, saved.id());
        audit(adminId, AuditAction.FINANCE_SYSTEM_CATEGORY_CREATE, saved.id(), Map.of("type", saved.type().name(), "name", saved.name()));
        return saved;
    }

    public FinanceCategory updateSystem(UUID adminId, UUID categoryId, FinanceCategoryCommand command) {
        // requireSystem()이 아닌 삭제된 카테고리를 제외하는 조회 사용 — update()와 동일한 부활 방지 이유
        FinanceCategory existing = requireSystem(categoryStore.findActiveByIdOrThrow(categoryId));
        // type·parentId는 생성 후 불변 — update()와 동일한 정책. 시스템 카테고리는 groupId·userId가 둘 다 null이다
        // (requireSystem + V1 finance_categories_ownership_check)라 기존 값을 그대로 둬도 같다.
        FinanceCategory saved = categoryStore.save(existing.with(command));
        log.info("시스템 카테고리 수정: adminId={}, categoryId={}", adminId, categoryId);
        audit(adminId, AuditAction.FINANCE_SYSTEM_CATEGORY_UPDATE, categoryId, Map.of("name", saved.name()));
        return saved;
    }

    // 시스템 하위만 연쇄 삭제한다. 사용자(개인·그룹) 하위가 달려 있으면 그 사람들의 카테고리를 지우게 되므로 409
    public void deleteSystem(UUID adminId, UUID categoryId) {
        FinanceCategory existing = requireSystem(categoryId);
        List<FinanceCategory> descendants = categoryStore.findActiveDescendants(categoryId);
        verifyNoForeignDescendant(descendants, existing::sameLedgerAs, "사용자가 만든 하위 카테고리가 있어 삭제할 수 없습니다: ");
        categoryStore.softDeleteAll(sameLedgerSubtree(existing, descendants));
        log.info("시스템 카테고리 삭제: adminId={}, categoryId={}", adminId, categoryId);
        audit(adminId, AuditAction.FINANCE_SYSTEM_CATEGORY_DELETE, categoryId, null);
    }

    // 관리자 변경 감사 — 동기 리스너가 이 트랜잭션에 합류하므로 기록이 실패하면 변경도 되돌아간다
    private void audit(UUID adminId, AuditAction action, UUID categoryId, @Nullable Map<String, Object> payload) {
        eventPublisher.publishEvent(new AdminActionPerformedEvent(adminId, action, categoryId, payload));
    }

    // 대상이 시스템 카테고리가 아니면(즉 그룹 카테고리 id를 잘못 넘기면) 400으로 거부 — update()/delete()의
    // "시스템이면 거부"와 정반대 방향의 가드. deleteSystem()은 이미 삭제된 카테고리를 다시 삭제해도
    // 멱등하게 무해하므로 findByIdOrThrow(삭제 카테고리도 조회됨) 그대로 사용한다.
    private FinanceCategory requireSystem(UUID categoryId) {
        return requireSystem(categoryStore.findByIdOrThrow(categoryId));
    }

    private FinanceCategory requireSystem(FinanceCategory existing) {
        if (!existing.isSystem()) {
            throw new IllegalArgumentException("시스템 카테고리가 아닙니다.");
        }
        return existing;
    }

    // V13 복합 FK(parent_id, group_id) 폐기의 유일한 대체 방어선.
    // 부모는 (같은 type) AND (시스템이거나 접근 가능한 개인/그룹 카테고리)이어야 한다.
    // 접근 검사가 던지는 SecurityException을 IllegalArgumentException(400)으로 재던진다 —
    // "권한 없음"이 아니라 "잘못된 부모 지정"으로 취급하는 게 이 API의 기존 계약이었다.
    // 부모가 없으면 null, 있으면 검증된 부모 카테고리를 반환한다.
    private FinanceCategory resolveParent(UUID parentId, FinanceScope scope, FinanceCategory.Type type) {
        FinanceCategory parent = findParent(parentId, type);
        if (parent == null) {
            return null;
        }
        try {
            scope.verifyReferable(parent, null); // 그룹 자식의 그룹 부모 조건은 create()가 따로 본다
        } catch (SecurityException _) {
            throw new IllegalArgumentException("다른 그룹의 카테고리를 부모로 지정할 수 없습니다.");
        }
        return parent;
    }

    // 부모 조회 + 유형 일치 확인 — 사용자·관리자 경로 공용. parentId가 null이면 신규 루트라 null
    private FinanceCategory findParent(UUID parentId, FinanceCategory.Type type) {
        if (parentId == null) {
            return null;
        }
        // 삭제된 카테고리 아래에는 만들지 않는다 — 선택 목록에 닿지 않는 고아가 된다. 없거나 삭제면 404
        FinanceCategory parent = categoryStore.findActiveByIdOrThrow(parentId);
        if (parent.type() != type) {
            throw new IllegalArgumentException("부모 카테고리와 타입이 일치해야 합니다.");
        }
        return parent;
    }
}
