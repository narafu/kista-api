package com.kista.api.finance.application.service;

import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceCategoryCommand;
import com.kista.api.finance.domain.model.FinanceCategoryNode;
import com.kista.api.finance.application.port.output.FinanceCategoryPort;
import com.kista.api.finance.application.port.output.FinanceGroupPort;
import com.kista.api.finance.application.port.output.FinanceMemberPort;
import com.kista.api.ops.application.event.AdminActionPerformedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class FinanceCategoryService {

    private final FinanceCategoryPort categoryPort;
    private final FinanceGroupPort financeGroupPort;
    private final FinanceMemberPort financeMemberPort; // 복구 시 입력자 탈퇴 여부 확인
    private final ApplicationEventPublisher eventPublisher; // 시스템 카테고리 변경 감사 기록 — ops가 같은 트랜잭션에서 저장

    // 조회 스코프는 항상 호출자의 현재 소속 그룹(서버 판단) — type null이면 전체 타입. sortOrder 순 flat 목록.
    @Transactional(readOnly = true)
    List<FinanceCategory> list(UUID userId, FinanceCategory.Type type) {
        UUID currentGroupId = financeGroupPort.findCurrentGroupId(userId).orElse(null);
        return categoryPort.findSelectable(userId, currentGroupId, type).stream()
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
        UUID currentGroupId = financeGroupPort.findCurrentGroupId(userId).orElse(null);
        FinanceCategory parent = resolveParent(command.parentId(), userId, currentGroupId, command.type());
        // 그룹 공유 생성을 요청했는데 소속 그룹이 없으면 거부
        GroupShareSupport.requireGroupIfSharing(shareToGroup, currentGroupId);
        // 그룹 소유 카테고리는 그룹 소유 부모 아래에만 생성한다 — 개인 부모 아래 그룹 자식은
        // 다른 멤버에게 부모 없는 트리 고아로 보이고, shareToGroup()/unshare()의 "같은 소유자 트리" 전제를 깬다
        if (shareToGroup && parent != null && !currentGroupId.equals(parent.groupId())) {
            throw new IllegalArgumentException("그룹 공유 카테고리는 그룹 공유 부모 아래에만 만들 수 있습니다.");
        }
        UUID ownerGroupId = shareToGroup ? currentGroupId : null;
        FinanceCategory category = new FinanceCategory(null, ownerGroupId, command.parentId(), userId,
                command.type(), command.name(), command.sortOrder(), null);
        FinanceCategory saved = categoryPort.save(category);
        log.info("[userId={}] 카테고리 등록: categoryId={}", userId, saved.id());
        return saved;
    }

    public FinanceCategory update(UUID categoryId, UUID userId, FinanceCategoryCommand command) {
        // findByIdOrThrow(삭제된 카테고리도 조회됨)를 쓰면 안 됨 — FinanceCategory에 deletedAt이 없어
        // save() merge 시 삭제 상태가 조용히 풀려버린다(코드리뷰에서 발견, 2026-08-19, FinanceAccountService와 동일 결함).
        FinanceCategory existing = categoryPort.findActiveByIdOrThrow(categoryId);
        if (existing.isSystem()) {
            throw new SecurityException("시스템 카테고리는 수정할 수 없습니다");
        }
        FinanceAccessSupport.verifyAccessible(existing, userId, financeGroupPort);
        // type·parentId는 생성 후 불변 — 커맨드에 값이 실려와도 무시하고 기존 값을 유지한다(FinanceCategory.with).
        return categoryPort.save(existing.with(command));
    }

    // 개인 소유 카테고리를 소유자가 자신의 현재 그룹으로 전환한다. 하위 카테고리(임의 depth)도 함께 전환된다.
    // 개인 카테고리의 자식은 resolveParent()가 부모 접근권한을 요구해 구조적으로 항상 같은 소유자 트리이므로
    // 벌크 UPDATE에 개별 userId 재검증이 필요 없다.
    public FinanceCategory shareToGroup(UUID categoryId, UUID userId) {
        FinanceCategory existing = categoryPort.findActiveByIdOrThrow(categoryId);
        if (existing.isSystem()) {
            throw new SecurityException("시스템 카테고리는 공유할 수 없습니다");
        }
        UUID currentGroupId = financeGroupPort.findCurrentGroupId(userId).orElse(null);
        // 하위까지 벌크 UPDATE한 뒤 다시 읽어 돌려준다(save 한 건이 아님)
        return GroupShareSupport.share(existing, userId, currentGroupId,
                "본인 소유 카테고리만 그룹에 공유할 수 있습니다", "카테고리(하위 포함)", shared -> {
                    categoryPort.shareToGroupWithChildren(categoryId, shared.groupId());
                    return categoryPort.findByIdOrThrow(categoryId);
                });
    }

    // 그룹 공유 카테고리를 개인 소유로 되돌린다. 하위 카테고리(임의 depth)도 함께 되돌아간다.
    // 같은 그룹 멤버면 누구든 가능
    public FinanceCategory unshare(UUID categoryId, UUID userId) {
        FinanceCategory existing = categoryPort.findActiveByIdOrThrow(categoryId);
        if (existing.isSystem()) {
            throw new SecurityException("시스템 카테고리는 공유 해제할 수 없습니다");
        }
        UUID currentGroupId = financeGroupPort.findCurrentGroupId(userId).orElse(null);
        return GroupShareSupport.unshare(existing, userId, currentGroupId, "카테고리(하위 포함)", personal -> {
            categoryPort.unshareWithChildren(categoryId);
            return categoryPort.findByIdOrThrow(categoryId);
        });
    }

    public void delete(UUID categoryId, UUID userId) {
        FinanceCategory existing = categoryPort.findByIdOrThrow(categoryId);
        if (existing.isSystem()) {
            throw new SecurityException("시스템 카테고리는 삭제할 수 없습니다");
        }
        FinanceAccessSupport.verifyAccessible(existing, userId, financeGroupPort);
        categoryPort.softDeleteWithChildren(categoryId);
        log.info("[userId={}] 카테고리 삭제: categoryId={}", userId, categoryId);
    }

    // 삭제 실행 취소 — 삭제와 같은 검사(시스템 거부·그룹 공유 잠금). 함께 삭제된 하위 세대도 복구한다
    public void restore(UUID categoryId, UUID userId) {
        FinanceCategory existing = categoryPort.findByIdOrThrow(categoryId);
        if (existing.isSystem()) {
            throw new SecurityException("시스템 카테고리는 복구할 수 없습니다");
        }
        FinanceAccessSupport.verifyRestorable(existing, userId, financeGroupPort, financeMemberPort);
        // 부모가 삭제돼 있으면 되살려도 선택 목록에 닿지 않는 고아가 된다
        if (existing.parentId() != null && categoryPort.findActiveById(existing.parentId()).isEmpty()) {
            throw new IllegalStateException("상위 카테고리가 삭제되어 복구할 수 없습니다.");
        }
        categoryPort.restoreWithChildren(existing);
        log.info("[userId={}] 카테고리 복구: categoryId={}", userId, categoryId);
    }

    // 시스템(그룹 공용) 카테고리 admin 관리(listSystem·createSystem·updateSystem·deleteSystem) — /api/admin/finance/categories 전용, 그룹 개념이 없다.
    // type null이면 전체 타입. sortOrder 순 flat 목록.
    @Transactional(readOnly = true)
    List<FinanceCategory> listSystem(FinanceCategory.Type type) {
        // findSelectable(null, null, type)은 (userId IS NULL AND groupId IS NULL) 조건으로 시스템만 정확히 걸러진다.
        return categoryPort.findSelectable(null, null, type).stream()
                .sorted(Comparator.comparingInt(FinanceCategory::sortOrder))
                .toList();
    }

    // listSystem()을 트리로 엮는다 — 관리자 시스템 카테고리 목록 API가 쓴다
    @Transactional(readOnly = true)
    public List<FinanceCategoryNode> listSystemTree(FinanceCategory.Type type) {
        return FinanceCategoryNode.treeOf(listSystem(type));
    }

    public FinanceCategory createSystem(UUID adminId, FinanceCategoryCommand command) {
        resolveParent(command.parentId(), null, null, command.type());
        FinanceCategory category = new FinanceCategory(null, null, command.parentId(), null,
                command.type(), command.name(), command.sortOrder(), null);
        FinanceCategory saved = categoryPort.save(category);
        log.info("시스템 카테고리 등록: adminId={}, categoryId={}", adminId, saved.id());
        audit(adminId, "FINANCE_SYSTEM_CATEGORY_CREATE", saved.id(), Map.of("type", saved.type().name(), "name", saved.name()));
        return saved;
    }

    public FinanceCategory updateSystem(UUID adminId, UUID categoryId, FinanceCategoryCommand command) {
        // requireSystem()이 아닌 삭제된 카테고리를 제외하는 조회 사용 — update()와 동일한 부활 방지 이유
        FinanceCategory existing = requireSystem(categoryPort.findActiveByIdOrThrow(categoryId));
        // type·parentId는 생성 후 불변 — update()와 동일한 정책. 시스템 카테고리는 groupId·userId가 둘 다 null이다
        // (requireSystem + V1 finance_categories_ownership_check)라 기존 값을 그대로 둬도 같다.
        FinanceCategory saved = categoryPort.save(existing.with(command));
        log.info("시스템 카테고리 수정: adminId={}, categoryId={}", adminId, categoryId);
        audit(adminId, "FINANCE_SYSTEM_CATEGORY_UPDATE", categoryId, Map.of("name", saved.name()));
        return saved;
    }

    public void deleteSystem(UUID adminId, UUID categoryId) {
        requireSystem(categoryId);
        categoryPort.softDeleteWithChildren(categoryId);
        log.info("시스템 카테고리 삭제: adminId={}, categoryId={}", adminId, categoryId);
        audit(adminId, "FINANCE_SYSTEM_CATEGORY_DELETE", categoryId, null);
    }

    // 관리자 변경 감사 — 동기 리스너가 이 트랜잭션에 합류하므로 기록이 실패하면 변경도 되돌아간다
    private void audit(UUID adminId, String action, UUID categoryId, @Nullable Map<String, Object> payload) {
        eventPublisher.publishEvent(new AdminActionPerformedEvent(adminId, action, "FINANCE_CATEGORY", categoryId, payload));
    }

    // 대상이 시스템 카테고리가 아니면(즉 그룹 카테고리 id를 잘못 넘기면) 400으로 거부 — update()/delete()의
    // "시스템이면 거부"와 정반대 방향의 가드. deleteSystem()은 이미 삭제된 카테고리를 다시 삭제해도
    // 멱등하게 무해하므로 findByIdOrThrow(삭제 카테고리도 조회됨) 그대로 사용한다.
    private FinanceCategory requireSystem(UUID categoryId) {
        return requireSystem(categoryPort.findByIdOrThrow(categoryId));
    }

    private FinanceCategory requireSystem(FinanceCategory existing) {
        if (!existing.isSystem()) {
            throw new IllegalArgumentException("시스템 카테고리가 아닙니다.");
        }
        return existing;
    }

    // V13 복합 FK(parent_id, group_id) 폐기의 유일한 대체 방어선.
    // 부모는 (같은 type) AND (시스템이거나 접근 가능한 개인/그룹 카테고리)이어야 한다.
    // verifyAccessibleBy가 던지는 SecurityException을 IllegalArgumentException(400)으로 재던진다 —
    // "권한 없음"이 아니라 "잘못된 부모 지정"으로 취급하는 게 이 API의 기존 계약이었다.
    // 부모가 없으면 null, 있으면 검증된 부모 카테고리를 반환한다.
    private FinanceCategory resolveParent(UUID parentId, UUID userId, UUID currentGroupId, FinanceCategory.Type type) {
        if (parentId == null) {
            return null; // 신규 루트 — 허용
        }
        FinanceCategory parent = categoryPort.findByIdOrThrow(parentId);
        if (parent.type() != type) {
            throw new IllegalArgumentException("부모 카테고리와 타입이 일치해야 합니다.");
        }
        try {
            parent.verifyAccessibleBy(userId, currentGroupId);
        } catch (SecurityException _) {
            throw new IllegalArgumentException("다른 그룹의 카테고리를 부모로 지정할 수 없습니다.");
        }
        return parent;
    }
}
