package com.kista.api.finance.application.service;

import com.kista.api.finance.domain.model.RestoreBlockedException;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceCategoryCommand;
import com.kista.api.finance.application.port.output.FinanceCategoryPort;
import com.kista.api.finance.application.port.output.FinanceGroupPort;
import com.kista.api.finance.application.port.output.FinanceMemberPort;
import com.kista.api.ops.application.event.AdminActionPerformedEvent;
import com.kista.api.ops.domain.model.AuditAction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("FinanceCategoryService 단위 테스트")
class FinanceCategoryServiceTest {

    @Mock FinanceCategoryPort categoryPort;
    @Mock FinanceGroupPort financeGroupPort;
    @Mock FinanceMemberPort financeMemberPort;
    @Mock ApplicationEventPublisher eventPublisher;
    @InjectMocks FinanceCategoryService categoryService;

    private final UUID userId = UUID.randomUUID();
    private final UUID adminId = UUID.randomUUID();
    private final UUID groupId = UUID.randomUUID();
    private final UUID categoryId = UUID.randomUUID();

    private FinanceCategory systemCategory() {
        return new FinanceCategory(categoryId, null, null, null,
                FinanceCategory.Type.INCOME, "근로소득", 10, null);
    }

    private FinanceCategory groupCategory(UUID ownerGroupId) {
        return new FinanceCategory(categoryId, ownerGroupId, null, userId,
                FinanceCategory.Type.EXPENSE, "식비", 10, null);
    }

    private FinanceCategory personalCategory() {
        return new FinanceCategory(categoryId, null, null, userId,
                FinanceCategory.Type.EXPENSE, "개인카테고리", 10, null);
    }

    @Test
    @DisplayName("시스템 카테고리 수정 시 SecurityException — isSystem 체크가 그룹 조회보다 먼저 실행됨")
    void update_systemCategory_throwsSecurityException_beforeGroupLookup() {
        when(categoryPort.findActiveByIdOrThrow(categoryId)).thenReturn(systemCategory());

        assertThatThrownBy(() -> categoryService.update(categoryId, userId,
                new FinanceCategoryCommand(null, FinanceCategory.Type.INCOME, "변경명", 20)))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("시스템");

        verify(financeGroupPort, never()).findCurrentGroupId(any());
        verify(categoryPort, never()).save(any());
    }

    @Test
    @DisplayName("시스템 카테고리 삭제 시 SecurityException — isSystem 체크가 그룹 조회보다 먼저 실행됨")
    void delete_systemCategory_throwsSecurityException_beforeGroupLookup() {
        when(categoryPort.findByIdOrThrow(categoryId)).thenReturn(systemCategory());

        assertThatThrownBy(() -> categoryService.delete(categoryId, userId))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("시스템");

        verify(financeGroupPort, never()).findCurrentGroupId(any());
        verify(categoryPort, never()).softDeleteAll(any());
    }

    @Test
    @DisplayName("생성 시 parentId가 타 그룹 소유 카테고리를 가리키면 IllegalArgumentException")
    void create_parentBelongsToDifferentGroup_throws() {
        UUID otherGroupId = UUID.randomUUID();
        UUID otherOwnerId = UUID.randomUUID(); // 부모를 소유하지 않아야 owned=false로 verifyAccessibleBy가 거부한다
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        FinanceCategory otherGroupParent = new FinanceCategory(UUID.randomUUID(), otherGroupId, null, otherOwnerId,
                FinanceCategory.Type.EXPENSE, "타그룹부모", 10, null);
        when(categoryPort.findActiveByIdOrThrow(otherGroupParent.id())).thenReturn(otherGroupParent);

        FinanceCategoryCommand command = new FinanceCategoryCommand(
                otherGroupParent.id(), FinanceCategory.Type.EXPENSE, "새카테고리", 10);

        assertThatThrownBy(() -> categoryService.create(userId, false, command))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("다른 그룹");

        verify(categoryPort, never()).save(any());
    }

    // 회귀(플랜 항목 8): 부모로 개인 카테고리(groupId=null, userId 있음)를 지정해도 verifyAccessibleBy 내부에서
    // NPE 없이 정상 판정돼야 한다 — 본인 소유면 통과, 타인 소유면 IllegalArgumentException으로 거부.
    @Test
    @DisplayName("생성 시 parentId가 본인의 개인 카테고리를 가리키면 NPE 없이 정상 생성됨")
    void create_parentIsOwnPersonalCategory_noNpe_succeeds() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        FinanceCategory personalParent = personalCategory();
        when(categoryPort.findActiveByIdOrThrow(personalParent.id())).thenReturn(personalParent);
        FinanceCategory saved = new FinanceCategory(UUID.randomUUID(), null, personalParent.id(), userId,
                FinanceCategory.Type.EXPENSE, "새카테고리", 10, null);
        when(categoryPort.save(any())).thenReturn(saved);

        FinanceCategoryCommand command = new FinanceCategoryCommand(
                personalParent.id(), FinanceCategory.Type.EXPENSE, "새카테고리", 10);

        assertThat(categoryService.create(userId, false, command)).isEqualTo(saved);
        verify(categoryPort).save(any());
    }

    @Test
    @DisplayName("생성 시 parentId가 타인의 개인 카테고리를 가리키면 NPE 없이 IllegalArgumentException으로 거부됨")
    void create_parentIsOthersPersonalCategory_noNpe_rejected() {
        UUID otherUserId = UUID.randomUUID();
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        FinanceCategory othersPersonalParent = new FinanceCategory(UUID.randomUUID(), null, null, otherUserId,
                FinanceCategory.Type.EXPENSE, "타인개인카테고리", 10, null);
        when(categoryPort.findActiveByIdOrThrow(othersPersonalParent.id())).thenReturn(othersPersonalParent);

        FinanceCategoryCommand command = new FinanceCategoryCommand(
                othersPersonalParent.id(), FinanceCategory.Type.EXPENSE, "새카테고리", 10);

        assertThatThrownBy(() -> categoryService.create(userId, false, command))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("다른 그룹");

        verify(categoryPort, never()).save(any());
    }

    @Test
    @DisplayName("생성 시 parentId가 다른 type의 카테고리를 가리키면 IllegalArgumentException")
    void create_parentTypeMismatch_throws() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        FinanceCategory incomeParent = new FinanceCategory(UUID.randomUUID(), groupId, null, userId,
                FinanceCategory.Type.INCOME, "수입부모", 10, null);
        when(categoryPort.findActiveByIdOrThrow(incomeParent.id())).thenReturn(incomeParent);

        FinanceCategoryCommand command = new FinanceCategoryCommand(
                incomeParent.id(), FinanceCategory.Type.EXPENSE, "새카테고리", 10);

        assertThatThrownBy(() -> categoryService.create(userId, false, command))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("타입");

        verify(categoryPort, never()).save(any());
    }

    // shareToGroup=false면 그룹 소속 여부와 무관하게 개인 소유(groupId=null)로 저장한다.
    @Test
    @DisplayName("생성 시 shareToGroup=false면 개인 소유(groupId=null)로 저장된다")
    void create_shareToGroupFalse_savesAsPersonalOwnership() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        FinanceCategoryCommand command = new FinanceCategoryCommand(null, FinanceCategory.Type.EXPENSE, "새카테고리", 10);
        when(categoryPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        FinanceCategory result = categoryService.create(userId, false, command);

        assertThat(result.groupId()).isNull();
        assertThat(result.userId()).isEqualTo(userId);
        verify(categoryPort).save(argThat(c -> c.groupId() == null && userId.equals(c.userId())));
    }

    // shareToGroup=true + 그룹 소속이면 현재 그룹 소유(groupId=currentGroupId)로 원자적 생성한다.
    @Test
    @DisplayName("생성 시 shareToGroup=true + 그룹 소속이면 그룹 소유(groupId=currentGroupId)로 저장된다")
    void create_shareToGroupTrue_withGroup_savesAsGroupOwnership() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        FinanceCategoryCommand command = new FinanceCategoryCommand(null, FinanceCategory.Type.EXPENSE, "새카테고리", 10);
        when(categoryPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        FinanceCategory result = categoryService.create(userId, true, command);

        assertThat(result.groupId()).isEqualTo(groupId);
        assertThat(result.userId()).isEqualTo(userId);
        verify(categoryPort).save(argThat(c -> groupId.equals(c.groupId()) && userId.equals(c.userId())));
    }

    // shareToGroup=true인데 부모가 개인 소유면 트리 고아가 되므로 거부한다.
    @Test
    @DisplayName("생성 시 shareToGroup=true + 개인 소유 부모면 IllegalArgumentException")
    void create_shareToGroupTrue_personalParent_throws() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        FinanceCategory personalParent = personalCategory();
        when(categoryPort.findActiveByIdOrThrow(personalParent.id())).thenReturn(personalParent);
        FinanceCategoryCommand command = new FinanceCategoryCommand(
                personalParent.id(), FinanceCategory.Type.EXPENSE, "새카테고리", 10);

        assertThatThrownBy(() -> categoryService.create(userId, true, command))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("개인 카테고리 아래에는 본인 개인 카테고리만");

        verify(categoryPort, never()).save(any());
    }

    // shareToGroup=true + 부모도 같은 그룹 소유면 정상 생성된다.
    @Test
    @DisplayName("생성 시 shareToGroup=true + 같은 그룹 소유 부모면 그룹 소유로 저장된다")
    void create_shareToGroupTrue_groupParent_succeeds() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        FinanceCategory groupParent = groupCategory(groupId);
        when(categoryPort.findActiveByIdOrThrow(groupParent.id())).thenReturn(groupParent);
        when(categoryPort.save(any())).thenAnswer(inv -> inv.getArgument(0));
        FinanceCategoryCommand command = new FinanceCategoryCommand(
                groupParent.id(), FinanceCategory.Type.EXPENSE, "새카테고리", 10);

        FinanceCategory result = categoryService.create(userId, true, command);

        assertThat(result.groupId()).isEqualTo(groupId);
        verify(categoryPort).save(argThat(c -> groupId.equals(c.groupId())));
    }

    // shareToGroup=true인데 소속 그룹이 없으면 IllegalStateException으로 거부하고 저장하지 않는다.
    @Test
    @DisplayName("생성 시 shareToGroup=true + 무그룹 유저면 IllegalStateException")
    void create_shareToGroupTrue_noGroup_throws() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        FinanceCategoryCommand command = new FinanceCategoryCommand(null, FinanceCategory.Type.EXPENSE, "새카테고리", 10);

        assertThatThrownBy(() -> categoryService.create(userId, true, command))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("소속된 그룹이 없습니다.");

        verify(categoryPort, never()).save(any());
    }

    @Test
    @DisplayName("삭제는 대상과 같은 장부 하위를 한 번에 지운다")
    void delete_callsSoftDeleteAll() {
        when(categoryPort.findByIdOrThrow(categoryId)).thenReturn(groupCategory(groupId));
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));

        categoryService.delete(categoryId, userId);

        verify(categoryPort).softDeleteAll(java.util.Set.of(categoryId));
        verify(categoryPort, never()).save(any());
    }

    @Test
    @DisplayName("삭제 시 접근 불가한 카테고리면 SecurityException")
    void delete_notAccessible_throwsSecurityException() {
        FinanceCategory othersGroupCategory = new FinanceCategory(categoryId, UUID.randomUUID(), null,
                UUID.randomUUID(), FinanceCategory.Type.EXPENSE, "식비", 10, null);
        when(categoryPort.findByIdOrThrow(categoryId)).thenReturn(othersGroupCategory);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> categoryService.delete(categoryId, userId))
                .isInstanceOf(SecurityException.class);

        verify(categoryPort, never()).softDeleteAll(any());
    }

    @Test
    @DisplayName("list는 findSelectable(scope, type) 결과를 sortOrder 오름차순으로 정렬해 반환")
    void list_sortsBySortOrder() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        FinanceCategory c30 = new FinanceCategory(UUID.randomUUID(), groupId, null, userId, FinanceCategory.Type.EXPENSE, "c30", 30, null);
        FinanceCategory c10 = new FinanceCategory(UUID.randomUUID(), groupId, null, userId, FinanceCategory.Type.EXPENSE, "c10", 10, null);
        FinanceCategory c20 = new FinanceCategory(UUID.randomUUID(), groupId, null, userId, FinanceCategory.Type.EXPENSE, "c20", 20, null);
        when(categoryPort.findSelectable(new FinanceScope(userId, groupId), FinanceCategory.Type.EXPENSE))
                .thenReturn(List.of(c30, c10, c20));

        List<FinanceCategory> result = categoryService.list(userId, FinanceCategory.Type.EXPENSE);

        assertThat(result).extracting(FinanceCategory::sortOrder).containsExactly(10, 20, 30);
        verify(categoryPort).findSelectable(new FinanceScope(userId, groupId), FinanceCategory.Type.EXPENSE);
    }

    // 회귀(플랜 항목 1): 타 사용자의 개인 카테고리가 findSelectable에 유출되면 안 된다 — 서비스는 port에
    // 정확히 (userId, currentGroupId)만 넘긴다는 계약을 검증한다(실제 유출 차단은 어댑터/DB 레벨 테스트가 담당).
    @Test
    @DisplayName("list는 무그룹 유저에 대해 currentGroupId=null로 조회해 개인 데이터만 노출한다")
    void list_noCurrentGroup_queriesWithNullGroupId() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        when(categoryPort.findSelectable(new FinanceScope(userId, null), null)).thenReturn(List.of());

        categoryService.list(userId, null);

        verify(categoryPort).findSelectable(new FinanceScope(userId, null), null);
    }

    // ── 시스템 카테고리 admin 관리 ──────────────────────────────────────────────

    @Test
    @DisplayName("listSystem은 findSystem(type)을 호출하고 sortOrder로 정렬")
    void listSystem_queriesWithNullUserAndGroupId_andSorts() {
        FinanceCategory c20 = new FinanceCategory(UUID.randomUUID(), null, null, null, FinanceCategory.Type.INCOME, "c20", 20, null);
        FinanceCategory c10 = new FinanceCategory(UUID.randomUUID(), null, null, null, FinanceCategory.Type.INCOME, "c10", 10, null);
        when(categoryPort.findSystem(FinanceCategory.Type.INCOME)).thenReturn(List.of(c20, c10));

        List<FinanceCategory> result = categoryService.listSystem(FinanceCategory.Type.INCOME);

        assertThat(result).extracting(FinanceCategory::sortOrder).containsExactly(10, 20);
        verifyNoInteractions(financeGroupPort);
    }

    @Test
    @DisplayName("createSystem은 groupId=null, userId=null로 저장하고 그룹 조회를 하지 않음")
    void createSystem_savesWithNullGroupAndUserId() {
        FinanceCategoryCommand command = new FinanceCategoryCommand(null, FinanceCategory.Type.EXPENSE, "새시스템카테고리", 10);
        FinanceCategory saved = new FinanceCategory(UUID.randomUUID(), null, null, null,
                FinanceCategory.Type.EXPENSE, "새시스템카테고리", 10, null);
        when(categoryPort.save(any())).thenReturn(saved);

        FinanceCategory result = categoryService.createSystem(adminId, command);

        assertThat(result).isEqualTo(saved);
        verify(categoryPort).save(argThat(c -> c.groupId() == null && c.userId() == null));
        verifyNoInteractions(financeGroupPort);
        verify(eventPublisher).publishEvent(new AdminActionPerformedEvent(adminId, AuditAction.FINANCE_SYSTEM_CATEGORY_CREATE, saved.id(), Map.of("type", "EXPENSE", "name", "새시스템카테고리")));
    }

    @Test
    @DisplayName("createSystem 시 parentId가 시스템이 아닌(그룹 소유) 카테고리를 가리키면 IllegalArgumentException")
    void createSystem_parentNotSystem_throws() {
        FinanceCategory groupParent = groupCategory(groupId);
        when(categoryPort.findActiveByIdOrThrow(groupParent.id())).thenReturn(groupParent);
        FinanceCategoryCommand command = new FinanceCategoryCommand(
                groupParent.id(), FinanceCategory.Type.EXPENSE, "새카테고리", 10);

        assertThatThrownBy(() -> categoryService.createSystem(adminId, command))
                .isInstanceOf(IllegalArgumentException.class);

        verify(categoryPort, never()).save(any());
    }

    @Test
    @DisplayName("updateSystem은 대상이 시스템 카테고리면 이름·정렬만 갱신")
    void updateSystem_updatesNameAndSortOrder() {
        when(categoryPort.findActiveByIdOrThrow(categoryId)).thenReturn(systemCategory());
        when(categoryPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        FinanceCategory result = categoryService.updateSystem(adminId, categoryId,
                new FinanceCategoryCommand(null, FinanceCategory.Type.INCOME, "변경명", 20));

        assertThat(result.name()).isEqualTo("변경명");
        assertThat(result.sortOrder()).isEqualTo(20);
        assertThat(result.groupId()).isNull();
        verify(eventPublisher).publishEvent(new AdminActionPerformedEvent(adminId, AuditAction.FINANCE_SYSTEM_CATEGORY_UPDATE, categoryId, Map.of("name", "변경명")));
    }

    @Test
    @DisplayName("updateSystem 대상이 그룹 카테고리면 IllegalArgumentException")
    void updateSystem_targetIsGroupCategory_throws() {
        when(categoryPort.findActiveByIdOrThrow(categoryId)).thenReturn(groupCategory(groupId));

        assertThatThrownBy(() -> categoryService.updateSystem(adminId, categoryId,
                new FinanceCategoryCommand(null, FinanceCategory.Type.EXPENSE, "변경명", 20)))
                .isInstanceOf(IllegalArgumentException.class);

        verify(categoryPort, never()).save(any());
    }

    @Test
    @DisplayName("deleteSystem은 대상이 시스템 카테고리면 softDeleteAll 호출")
    void deleteSystem_callsSoftDeleteAll() {
        when(categoryPort.findByIdOrThrow(categoryId)).thenReturn(systemCategory());

        categoryService.deleteSystem(adminId, categoryId);

        verify(categoryPort).softDeleteAll(java.util.Set.of(categoryId));
        verify(eventPublisher).publishEvent(new AdminActionPerformedEvent(adminId, AuditAction.FINANCE_SYSTEM_CATEGORY_DELETE, categoryId, null));
    }

    @Test
    @DisplayName("deleteSystem 대상이 그룹 카테고리면 IllegalArgumentException")
    void deleteSystem_targetIsGroupCategory_throws() {
        when(categoryPort.findByIdOrThrow(categoryId)).thenReturn(groupCategory(groupId));

        assertThatThrownBy(() -> categoryService.deleteSystem(adminId, categoryId))
                .isInstanceOf(IllegalArgumentException.class);

        verify(categoryPort, never()).softDeleteAll(any());
    }

    // 삭제된 카테고리는 findActiveByIdOrThrow가 못 찾아야 함 — findByIdOrThrow(삭제 카테고리도 조회됨)를
    // 쓰면 save() merge 시 deletedAt이 조용히 풀려 되살아난다(코드리뷰에서 발견, 2026-08-19).
    @Test
    @DisplayName("update는 삭제된 카테고리를 되살리지 못하고 404로 거부됨")
    void update_deletedCategory_throwsNotFound() {
        when(categoryPort.findActiveByIdOrThrow(categoryId))
                .thenThrow(new java.util.NoSuchElementException("카테고리를 찾을 수 없습니다: " + categoryId));

        assertThatThrownBy(() -> categoryService.update(categoryId, userId,
                new FinanceCategoryCommand(null, FinanceCategory.Type.INCOME, "변경명", 20)))
                .isInstanceOf(java.util.NoSuchElementException.class);
        verify(categoryPort, never()).save(any());
    }

    @Test
    @DisplayName("updateSystem은 삭제된 시스템 카테고리를 되살리지 못하고 404로 거부됨")
    void updateSystem_deletedCategory_throwsNotFound() {
        when(categoryPort.findActiveByIdOrThrow(categoryId))
                .thenThrow(new java.util.NoSuchElementException("카테고리를 찾을 수 없습니다: " + categoryId));

        assertThatThrownBy(() -> categoryService.updateSystem(adminId, categoryId,
                new FinanceCategoryCommand(null, FinanceCategory.Type.INCOME, "변경명", 20)))
                .isInstanceOf(java.util.NoSuchElementException.class);
        verify(categoryPort, never()).save(any());
    }

    // ── shareToGroup ────────────────────────────────────────────────────────

    @Test
    @DisplayName("shareToGroup은 본인 소유 개인 카테고리를 현재 그룹으로 cascade 전환")
    void shareToGroup_ownedPersonalCategory_cascadesToChildren() {
        when(categoryPort.findActiveByIdOrThrow(categoryId)).thenReturn(personalCategory());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        FinanceCategory child = child(categoryId, userId, null, "내하위");
        FinanceCategory grandchild = child(child.id(), userId, null, "손자");
        FinanceCategory foreign = child(categoryId, UUID.randomUUID(), null, "남의하위");
        FinanceCategory underForeign = child(foreign.id(), userId, null, "남의하위아래");
        when(categoryPort.findActiveDescendants(categoryId)).thenReturn(List.of(child, grandchild, foreign, underForeign));

        FinanceCategory result = categoryService.shareToGroup(categoryId, userId);

        FinanceCategory moved = personalCategory().withGroupId(groupId);
        assertThat(result).isEqualTo(moved);
        // 다른 장부 하위와 그 아래로는 내려가지 않는다
        verify(categoryPort).moveToLedger(moved, java.util.Set.of(categoryId, child.id(), grandchild.id()));
        verify(categoryPort, never()).save(any());
    }

    @Test
    @DisplayName("shareToGroup은 시스템 카테고리면 그룹 조회 없이 SecurityException")
    void shareToGroup_systemCategory_throwsSecurityException_beforeGroupLookup() {
        when(categoryPort.findActiveByIdOrThrow(categoryId)).thenReturn(systemCategory());

        assertThatThrownBy(() -> categoryService.shareToGroup(categoryId, userId))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("시스템");

        verify(financeGroupPort, never()).findCurrentGroupId(any());
        verify(categoryPort, never()).moveToLedger(any(), any());
    }

    @Test
    @DisplayName("shareToGroup은 본인 소유가 아니면 SecurityException")
    void shareToGroup_notOwner_throwsSecurityException() {
        UUID otherOwnerId = UUID.randomUUID();
        FinanceCategory othersPersonal = new FinanceCategory(categoryId, null, null, otherOwnerId,
                FinanceCategory.Type.EXPENSE, "타인개인카테고리", 10, null);
        when(categoryPort.findActiveByIdOrThrow(categoryId)).thenReturn(othersPersonal);

        assertThatThrownBy(() -> categoryService.shareToGroup(categoryId, userId))
                .isInstanceOf(SecurityException.class);

        verify(categoryPort, never()).moveToLedger(any(), any());
    }

    // ── unshare ─────────────────────────────────────────────────────────────

    @Test
    @DisplayName("unshare는 그룹 공유 카테고리를 개인 소유로 cascade 되돌림")
    void unshare_groupSharedCategory_cascadesToChildren() {
        FinanceCategory shared = groupCategory(groupId);
        when(categoryPort.findActiveByIdOrThrow(categoryId)).thenReturn(shared);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        FinanceCategory child = child(categoryId, userId, groupId, "하위");
        when(categoryPort.findActiveDescendants(categoryId)).thenReturn(List.of(child));

        FinanceCategory result = categoryService.unshare(categoryId, userId);

        assertThat(result).isEqualTo(shared.withGroupId(null));
        verify(categoryPort).moveToLedger(shared.withGroupId(null), java.util.Set.of(categoryId, child.id()));
        verify(categoryPort, never()).save(any());
    }

    @Test
    @DisplayName("unshare는 시스템 카테고리면 그룹 조회 없이 SecurityException")
    void unshare_systemCategory_throwsSecurityException_beforeGroupLookup() {
        when(categoryPort.findActiveByIdOrThrow(categoryId)).thenReturn(systemCategory());

        assertThatThrownBy(() -> categoryService.unshare(categoryId, userId))
                .isInstanceOf(SecurityException.class)
                .hasMessageContaining("시스템");

        verify(financeGroupPort, never()).findCurrentGroupId(any());
        verify(categoryPort, never()).moveToLedger(any(), any());
    }

    @Test
    @DisplayName("unshare는 이미 개인 소유면 cascade 호출 없이 그대로 반환(멱등)")
    void unshare_alreadyPersonal_isIdempotent() {
        FinanceCategory personal = personalCategory();
        when(categoryPort.findActiveByIdOrThrow(categoryId)).thenReturn(personal);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));

        FinanceCategory result = categoryService.unshare(categoryId, userId);

        assertThat(result).isEqualTo(personal);
        verify(categoryPort, never()).moveToLedger(any(), any());
        verify(categoryPort, never()).findByIdOrThrow(any());
    }

    // ----- restore (삭제 실행 취소) -----

    @Test
    @DisplayName("restore는 접근 검사 후 restoreWithChildren 호출(루트 카테고리는 부모 확인 생략)")
    void restore_rootCategory_callsRestoreWithChildren() {
        FinanceCategory category = groupCategory(groupId);
        when(categoryPort.findByIdOrThrow(categoryId)).thenReturn(category);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));

        categoryService.restore(categoryId, userId);

        verify(categoryPort).restoreWithChildren(category);
        verify(categoryPort, never()).findActiveById(any());
    }

    @Test
    @DisplayName("restore는 부모가 활성이면 복구")
    void restore_activeParent_restores() {
        UUID parentId = UUID.randomUUID();
        FinanceCategory child = new FinanceCategory(categoryId, null, parentId, userId,
                FinanceCategory.Type.EXPENSE, "외식", 10, null);
        when(categoryPort.findByIdOrThrow(categoryId)).thenReturn(child);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        when(categoryPort.findActiveById(parentId)).thenReturn(Optional.of(personalCategory()));

        categoryService.restore(categoryId, userId);

        verify(categoryPort).restoreWithChildren(child);
    }

    @Test
    @DisplayName("restore는 시스템 카테고리면 SecurityException")
    void restore_systemCategory_throwsSecurityException() {
        when(categoryPort.findByIdOrThrow(categoryId)).thenReturn(systemCategory());

        assertThatThrownBy(() -> categoryService.restore(categoryId, userId))
                .isInstanceOf(SecurityException.class);
        verify(categoryPort, never()).restoreWithChildren(any());
    }

    @Test
    @DisplayName("restore는 부모가 비활성이면 RestoreBlockedException(409)")
    void restore_inactiveParent_throwsRestoreBlocked() {
        UUID parentId = UUID.randomUUID();
        FinanceCategory child = new FinanceCategory(categoryId, null, parentId, userId,
                FinanceCategory.Type.EXPENSE, "외식", 10, null);
        when(categoryPort.findByIdOrThrow(categoryId)).thenReturn(child);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        when(categoryPort.findActiveById(parentId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> categoryService.restore(categoryId, userId))
                .isInstanceOf(RestoreBlockedException.class);
        verify(categoryPort, never()).restoreWithChildren(any());
    }

    @Test
    @DisplayName("restore는 다른 사용자 개인 카테고리면 SecurityException")
    void restore_othersPersonal_throwsSecurityException() {
        FinanceCategory others = new FinanceCategory(categoryId, null, null, UUID.randomUUID(),
                FinanceCategory.Type.EXPENSE, "식비", 10, null);
        when(categoryPort.findByIdOrThrow(categoryId)).thenReturn(others);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> categoryService.restore(categoryId, userId))
                .isInstanceOf(SecurityException.class);
        verify(categoryPort, never()).restoreWithChildren(any());
    }

    @Test
    @DisplayName("restore는 내 그룹이 아닌 그룹 공유 카테고리면 SecurityException(그룹 공유 잠금)")
    void restore_otherGroupShared_throwsSecurityException() {
        when(categoryPort.findByIdOrThrow(categoryId)).thenReturn(new FinanceCategory(categoryId, UUID.randomUUID(), null,
                UUID.randomUUID(), FinanceCategory.Type.EXPENSE, "식비", 10, null));
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));

        assertThatThrownBy(() -> categoryService.restore(categoryId, userId))
                .isInstanceOf(SecurityException.class);
        verify(categoryPort, never()).restoreWithChildren(any());
    }

    @Test
    @DisplayName("restore는 없는 id면 NoSuchElementException")
    void restore_unknownId_throwsNoSuchElement() {
        when(categoryPort.findByIdOrThrow(categoryId)).thenThrow(new java.util.NoSuchElementException("없음"));

        assertThatThrownBy(() -> categoryService.restore(categoryId, userId))
                .isInstanceOf(java.util.NoSuchElementException.class);
        verify(categoryPort, never()).restoreWithChildren(any());
    }

    @Test
    @DisplayName("restore는 같은 그룹 공유 기록의 입력자가 탈퇴했으면 RestoreBlockedException(409), restore 미호출")
    void restore_leftMemberShared_throwsRestoreBlocked() {
        UUID leaver = UUID.randomUUID();
        when(categoryPort.findByIdOrThrow(categoryId)).thenReturn(new FinanceCategory(categoryId, groupId, null, leaver,
                FinanceCategory.Type.EXPENSE, "식비", 10, null));
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(financeMemberPort.exists(leaver)).thenReturn(false);

        assertThatThrownBy(() -> categoryService.restore(categoryId, userId))
                .isInstanceOf(RestoreBlockedException.class);
        verify(categoryPort, never()).restoreWithChildren(any());
    }

    // ----- 하위 트리는 부모와 같은 장부, 연쇄 변경은 같은 장부 하위만 -----

    private FinanceCategory child(UUID parentId, UUID ownerUserId, UUID ownerGroupId, String name) {
        return new FinanceCategory(UUID.randomUUID(), ownerGroupId, parentId, ownerUserId, FinanceCategory.Type.EXPENSE, name, 10, null);
    }

    @Test
    @DisplayName("그룹 부모 아래에는 개인 하위를 만들지 못한다(400)")
    void create_personalChildUnderGroupParent_throws() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        FinanceCategory groupParent = groupCategory(groupId);
        when(categoryPort.findActiveByIdOrThrow(groupParent.id())).thenReturn(groupParent);

        assertThatThrownBy(() -> categoryService.create(userId, false,
                new FinanceCategoryCommand(groupParent.id(), FinanceCategory.Type.EXPENSE, "개인하위", 10)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("그 그룹 공유 카테고리만");
        verify(categoryPort, never()).save(any());
    }

    @Test
    @DisplayName("시스템 부모 아래에는 개인·그룹 하위 모두 만든다")
    void create_underSystemParent_personalAndGroupAllowed() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        FinanceCategory systemParent = new FinanceCategory(UUID.randomUUID(), null, null, null, FinanceCategory.Type.EXPENSE, "생활비", 1, null);
        when(categoryPort.findActiveByIdOrThrow(systemParent.id())).thenReturn(systemParent);
        when(categoryPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThat(categoryService.create(userId, false, new FinanceCategoryCommand(systemParent.id(), FinanceCategory.Type.EXPENSE, "a", 1)).groupId()).isNull();
        assertThat(categoryService.create(userId, true, new FinanceCategoryCommand(systemParent.id(), FinanceCategory.Type.EXPENSE, "b", 1)).groupId()).isEqualTo(groupId);
    }

    @Test
    @DisplayName("삭제: 다른 장부 하위가 섞여 있으면 409이고 아무것도 지우지 않는다")
    void delete_foreignDescendant_conflict() {
        FinanceCategory parent = groupCategory(groupId);
        when(categoryPort.findByIdOrThrow(categoryId)).thenReturn(parent);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        UUID other = UUID.randomUUID();
        when(categoryPort.findActiveDescendants(categoryId)).thenReturn(List.of(
                child(categoryId, other, groupId, "그룹하위"), child(categoryId, other, null, "B커피")));

        assertThatThrownBy(() -> categoryService.delete(categoryId, userId))
                .isInstanceOf(FinanceCategory.SubtreeConflictException.class)
                .hasMessageContaining("B커피")
                .hasMessageNotContaining("그룹하위"); // 같은 그룹 하위는 누가 만들었든 함께 지운다
        verify(categoryPort, never()).softDeleteAll(any());
    }

    @Test
    @DisplayName("공유 해제: 다른 사람이 만든 그룹 하위가 있으면 409")
    void unshare_otherMembersDescendant_conflict() {
        FinanceCategory shared = groupCategory(groupId);
        when(categoryPort.findActiveByIdOrThrow(categoryId)).thenReturn(shared);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(categoryPort.findActiveDescendants(categoryId)).thenReturn(List.of(child(categoryId, UUID.randomUUID(), groupId, "외식")));

        assertThatThrownBy(() -> categoryService.unshare(categoryId, userId))
                .isInstanceOf(FinanceCategory.SubtreeConflictException.class)
                .hasMessageContaining("외식");
        verify(categoryPort, never()).moveToLedger(any(), any());
    }

    @Test
    @DisplayName("공유 전환: 그룹에 같은 부모·같은 이름이 있으면 겹친 이름을 담아 409, 옮길 범위는 같은 장부 하위만")
    void shareToGroup_nameConflict_throwsDuplicateName() {
        FinanceCategory personal = personalCategory();
        when(categoryPort.findActiveByIdOrThrow(categoryId)).thenReturn(personal);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        FinanceCategory mine = child(categoryId, userId, null, "내하위");
        FinanceCategory foreign = child(categoryId, UUID.randomUUID(), null, "남의하위");
        when(categoryPort.findActiveDescendants(categoryId)).thenReturn(List.of(mine, foreign));
        when(categoryPort.findNameConflicts(java.util.Set.of(categoryId, mine.id()), groupId)).thenReturn(List.of("개인카테고리", "내하위"));

        assertThatThrownBy(() -> categoryService.shareToGroup(categoryId, userId))
                .isInstanceOf(FinanceCategory.DuplicateNameException.class)
                .hasMessage("이미 같은 이름의 카테고리가 있습니다: 개인카테고리, 내하위");
        verify(categoryPort, never()).moveToLedger(any(), any());
    }

    @Test
    @DisplayName("관리자 시스템 카테고리 삭제: 사용자 하위가 달려 있으면 409")
    void deleteSystem_userDescendant_conflict() {
        when(categoryPort.findByIdOrThrow(categoryId)).thenReturn(systemCategory());
        when(categoryPort.findActiveDescendants(categoryId)).thenReturn(List.of(
                new FinanceCategory(UUID.randomUUID(), null, categoryId, null, FinanceCategory.Type.INCOME, "시스템하위", 1, null),
                child(categoryId, userId, null, "내부업")));

        assertThatThrownBy(() -> categoryService.deleteSystem(adminId, categoryId))
                .isInstanceOf(FinanceCategory.SubtreeConflictException.class)
                .hasMessageContaining("내부업")
                .hasMessageNotContaining("시스템하위");
        verify(categoryPort, never()).softDeleteAll(any());
    }

    @Test
    @DisplayName("복구: 삭제 뒤 부모가 공유 전환돼 장부가 다르면 RestoreBlockedException(409)")
    void restore_parentLedgerChanged_throws() {
        UUID parentId = UUID.randomUUID();
        FinanceCategory deletedChild = child(parentId, userId, null, "외식");
        when(categoryPort.findByIdOrThrow(deletedChild.id())).thenReturn(deletedChild);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(categoryPort.findActiveById(parentId)).thenReturn(Optional.of(
                new FinanceCategory(parentId, groupId, null, userId, FinanceCategory.Type.EXPENSE, "식비", 1, null)));

        assertThatThrownBy(() -> categoryService.restore(deletedChild.id(), userId))
                .isInstanceOf(RestoreBlockedException.class)
                .hasMessageContaining("공유 상태");
        verify(categoryPort, never()).restoreWithChildren(any());
    }
}
