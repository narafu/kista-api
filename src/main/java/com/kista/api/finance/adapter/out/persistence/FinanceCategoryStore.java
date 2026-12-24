package com.kista.api.finance.adapter.out.persistence;

import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.GroupHandover;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class FinanceCategoryStore {

    private final FinanceCategoryJpaRepository jpaRepository;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // 폼 선택지용 — 활성 행만(시스템 전역 ∪ 내 개인 ∪ 내 그룹), type 지정 시 필터링. §4.2의 (A) 읽기 모드.
    public List<FinanceCategory> findSelectable(FinanceScope scope, FinanceCategory.Type type) {
        return jpaRepository.findSelectable(scope.userId(), scope.groupId(), type == null ? null : type.name()).stream()
                .map(FinanceCategoryEntity::toDomain)
                .toList();
    }

    // 시스템 카테고리만(활성) — 관리자 관리용
    public List<FinanceCategory> findSystem(FinanceCategory.Type type) {
        // 사용자·그룹이 없으면 3-way 조건 중 시스템 전역(user_id·group_id 둘 다 NULL)만 남는다
        return jpaRepository.findSelectable(null, null, type == null ? null : type.name()).stream()
                .map(FinanceCategoryEntity::toDomain)
                .toList();
    }

    // 삭제 여부 무관 조회 — 과거 거래·자산 기록의 카테고리 이름 렌더링 전용. 수정 같은 쓰기 경로에서
    // 쓰면 안 됨(FinanceCategory에 deletedAt 필드가 없어 save()가 merge 시 삭제 상태를 조용히
    // 되살릴 수 있다) — 그런 경로는 findActiveByIdOrThrow를 쓴다. §4.2의 (B) 읽기 모드.
    public Optional<FinanceCategory> findById(UUID id) {
        // §4.2 (B) — 필터 없음, 소프트 삭제된 카테고리도 과거 거래 렌더링용으로 조회돼야 한다
        return jpaRepository.findById(id).map(FinanceCategoryEntity::toDomain);
    }

    public FinanceCategory findByIdOrThrow(UUID id) {
        return findById(id).orElseThrow(
                () -> new NoSuchElementException("카테고리를 찾을 수 없습니다: " + id));
    }

    public Optional<FinanceCategory> findActiveById(UUID id) {
        return jpaRepository.findByIdAndDeletedAtIsNull(id).map(FinanceCategoryEntity::toDomain);
    }

    public FinanceCategory findActiveByIdOrThrow(UUID id) {
        return findActiveById(id).orElseThrow(
                () -> new NoSuchElementException("카테고리를 찾을 수 없습니다: " + id));
    }

    public FinanceCategory save(FinanceCategory category) {
        FinanceCategoryEntity entity = FinanceCategoryEntity.fromModel(category);
        try {
            // saveAndFlush로 uq_finance_categories_group_parent_name 위반을 이 클래스 안에서 즉시 터뜨린다
            return FinanceCategoryEntity.toDomain(jpaRepository.saveAndFlush(entity));
        } catch (DataIntegrityViolationException _) {
            throw new FinanceCategory.DuplicateNameException(category.name());
        }
    }

    // 활성 하위 세대 전체(대상 자신 제외, 임의 depth) — 활성 행을 따라 내려간다. 장부가 다른 하위도 담아
    // 서비스가 연쇄 변경 전에 섞임을 판정하고 옮길 범위를 정한다
    public List<FinanceCategory> findActiveDescendants(UUID id) {
        return jpaRepository.findActiveDescendants(id).stream().map(FinanceCategoryEntity::toDomain).toList();
    }

    // 자신과 하위 세대 전체의 id — 삭제된 행도 담는다(목록의 카테고리 필터용). 없는 id면 빈 집합
    public Set<UUID> findSubtreeIds(UUID id) {
        return Set.copyOf(jpaRepository.findSubtreeIds(id));
    }

    // 옮길 카테고리(ids)를 targetGroupId 장부로(null이면 각자 입력자 개인 장부로) 옮겼을 때 같은 부모·같은 이름이
    // 이미 있는 이름들 — 공유 전환·해제 전 충돌 검사. 옮길 행끼리는 원래 장부에서 이미 유일하다
    public List<String> findNameConflicts(Collection<UUID> ids, UUID targetGroupId) {
        return ids.isEmpty() ? List.of() : jpaRepository.findNameConflicts(ids, targetGroupId);
    }

    // 소프트 삭제 — 이미 삭제된 행은 그대로 둔다(복구가 "같은 시각에 함께 지운 행"을 삭제 시각으로 가린다)
    public void softDeleteAll(Collection<UUID> ids) {
        jpaRepository.softDeleteAll(ids, Instant.now(clock));
    }

    // 삭제 실행 취소 — 같은 시각에 함께 삭제된 같은 장부 하위 세대도 복구. 이름 충돌은 DuplicateNameException
    public void restoreWithChildren(FinanceCategory category) {
        try {
            jpaRepository.restoreWithChildren(category.id());
        } catch (DataIntegrityViolationException _) {
            // 삭제 뒤 같은 부모·같은 이름 카테고리가 새로 생긴 경우(uq_finance_categories_*_parent_name)
            throw new FinanceCategory.DuplicateNameException(category.name());
        }
    }

    // 회원 탈퇴 시 그 사람이 만든 그룹 소유 카테고리(삭제된 행 포함)의 입력자를 그룹의 현재 OWNER로 넘긴다
    public void reassignGroupOwned(GroupHandover handover) {
        jpaRepository.reassignGroupOwned(handover.groupId(), handover.fromUserId(), handover.toUserId());
    }

    // 회원 탈퇴 시 그 사람이 만든 카테고리 소프트 삭제 — 개인·그룹 소유 모두(시스템은 userId null이라 제외).
    // 남은 그룹원에게 넘길 그룹 소유분은 먼저 reassignGroupOwned로 옮긴 뒤 부른다
    public void softDeleteByUserId(UUID userId) {
        jpaRepository.softDeleteByUserId(userId, Instant.now(clock));
    }

    // 그룹 공유 전환/해제 — ids를 moved의 장부(groupId, 해제면 null)로 한 번에 옮긴다. moved는 옮긴 뒤 모습의 대상 카테고리.
    // 서비스가 이름 충돌·섞임을 미리 막고, 경쟁으로 남은 유니크 위반은 DuplicateNameException(409)
    public void moveToLedger(FinanceCategory moved, Collection<UUID> ids) {
        try {
            jpaRepository.moveToLedger(ids, moved.groupId());
        } catch (DataIntegrityViolationException _) {
            // 서비스의 사전 검사(findNameConflicts) 뒤 경쟁으로 대상 장부에 같은 이름이 생긴 경우(uq_finance_categories_*_parent_name)
            throw new FinanceCategory.DuplicateNameException(moved.name());
        }
    }

    // 탈퇴 30일 뒤 — 그 사람이 만들었고 이미 소프트 삭제된 카테고리를 하위부터 하드 삭제한다.
    // 다른 사람의 기록·예산·하위 카테고리가 참조하면 남긴다. 반환: 남긴 카테고리 수
    public int purgeByUserId(UUID userId) {
        while (jpaRepository.purgeUnreferencedByUserId(userId) > 0) {
            // 한 번에 가장 아래 단계만 지워진다
        }
        return jpaRepository.countDeletedByUserId(userId);
    }
}
