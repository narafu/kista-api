package com.kista.api.finance.adapter.out.persistence;

import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.GroupHandover;
import com.kista.api.finance.application.port.output.FinanceCategoryPort;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class FinanceCategoryPersistenceAdapter implements FinanceCategoryPort {

    private final FinanceCategoryJpaRepository jpaRepository;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    @Override
    public List<FinanceCategory> findSelectable(FinanceScope scope, FinanceCategory.Type type) {
        return jpaRepository.findSelectable(scope.userId(), scope.groupId(), type == null ? null : type.name()).stream()
                .map(FinanceCategoryEntity::toDomain)
                .toList();
    }

    @Override
    public List<FinanceCategory> findSystem(FinanceCategory.Type type) {
        // 사용자·그룹이 없으면 3-way 조건 중 시스템 전역(user_id·group_id 둘 다 NULL)만 남는다
        return jpaRepository.findSelectable(null, null, type == null ? null : type.name()).stream()
                .map(FinanceCategoryEntity::toDomain)
                .toList();
    }

    @Override
    public Optional<FinanceCategory> findById(UUID id) {
        // §4.2 (B) — 필터 없음, 소프트 삭제된 카테고리도 과거 거래 렌더링용으로 조회돼야 한다
        return jpaRepository.findById(id).map(FinanceCategoryEntity::toDomain);
    }

    @Override
    public Optional<FinanceCategory> findActiveById(UUID id) {
        return jpaRepository.findByIdAndDeletedAtIsNull(id).map(FinanceCategoryEntity::toDomain);
    }

    @Override
    public FinanceCategory save(FinanceCategory category) {
        FinanceCategoryEntity entity = FinanceCategoryEntity.fromModel(category);
        try {
            // saveAndFlush로 uq_finance_categories_group_parent_name 위반을 이 어댑터 안에서 즉시 터뜨린다
            return FinanceCategoryEntity.toDomain(jpaRepository.saveAndFlush(entity));
        } catch (DataIntegrityViolationException _) {
            throw new FinanceCategory.DuplicateNameException(category.name());
        }
    }

    @Override
    public List<FinanceCategory> findActiveDescendants(UUID id) {
        return jpaRepository.findActiveDescendants(id).stream().map(FinanceCategoryEntity::toDomain).toList();
    }

    @Override
    public List<String> findNameConflicts(Collection<UUID> ids, UUID targetGroupId) {
        return ids.isEmpty() ? List.of() : jpaRepository.findNameConflicts(ids, targetGroupId);
    }

    @Override
    public void softDeleteAll(Collection<UUID> ids) {
        jpaRepository.softDeleteAll(ids, Instant.now(clock));
    }

    @Override
    public void restoreWithChildren(FinanceCategory category) {
        try {
            jpaRepository.restoreWithChildren(category.id());
        } catch (DataIntegrityViolationException _) {
            // 삭제 뒤 같은 부모·같은 이름 카테고리가 새로 생긴 경우(uq_finance_categories_*_parent_name)
            throw new FinanceCategory.DuplicateNameException(category.name());
        }
    }

    @Override
    public void reassignGroupOwned(GroupHandover handover) {
        jpaRepository.reassignGroupOwned(handover.groupId(), handover.fromUserId(), handover.toUserId());
    }

    @Override
    public void softDeleteByUserId(UUID userId) {
        jpaRepository.softDeleteByUserId(userId, Instant.now(clock));
    }

    @Override
    public void moveToLedger(FinanceCategory moved, Collection<UUID> ids) {
        try {
            jpaRepository.moveToLedger(ids, moved.groupId());
        } catch (DataIntegrityViolationException _) {
            // 서비스의 사전 검사(findNameConflicts) 뒤 경쟁으로 대상 장부에 같은 이름이 생긴 경우(uq_finance_categories_*_parent_name)
            throw new FinanceCategory.DuplicateNameException(moved.name());
        }
    }

    @Override
    public int purgeByUserId(UUID userId) {
        while (jpaRepository.purgeUnreferencedByUserId(userId) > 0) {
            // 한 번에 가장 아래 단계만 지워진다
        }
        return jpaRepository.countDeletedByUserId(userId);
    }
}
