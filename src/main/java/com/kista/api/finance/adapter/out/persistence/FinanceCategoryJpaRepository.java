package com.kista.api.finance.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface FinanceCategoryJpaRepository extends JpaRepository<FinanceCategoryEntity, UUID> {

    // §4.2 (A) — 폼 선택지용, 활성 행만. type은 null이면 무시.
    // 3-way 매칭: 시스템 전역(user_id IS NULL AND group_id IS NULL) ∪ 내 개인(user_id = :userId AND group_id IS NULL)
    // ∪ 내 그룹(group_id = :currentGroupId). "(group_id IS NULL OR group_id = :groupId)" 형태는 새 모델에서
    // 전 사용자의 개인 카테고리(group_id NULL)를 전원에게 노출시키는 데이터 유출 버그라 반드시 이 3-way로 유지한다.
    // type은 nullable 파라미터라 네이티브 쿼리(package-info) — enum 바인딩 모호성을 피하려 String으로 받아 FinanceCategoryStore가 type.name()을 넘긴다.
    @Query(nativeQuery = true, value = "SELECT * FROM finance.finance_categories WHERE deleted_at IS NULL AND (" +
            "(user_id IS NULL AND group_id IS NULL) " +
            "OR (user_id = :userId AND group_id IS NULL) " +
            "OR (group_id = :currentGroupId)" +
            ") AND (CAST(:type AS varchar) IS NULL OR type = :type)")
    List<FinanceCategoryEntity> findSelectable(@Param("userId") UUID userId, @Param("currentGroupId") UUID currentGroupId, @Param("type") String type);

    // 쓰기 경로(update/updateSystem) 전용 — 삭제된 카테고리는 제외해 save() merge로 조용히 되살아나는 것을 막는다
    Optional<FinanceCategoryEntity> findByIdAndDeletedAtIsNull(UUID id);

    // 활성 하위 세대 전체(대상 제외) — 장부와 무관하게 활성 행을 따라 내려간다. 서비스가 섞임 판정·옮길 범위 계산에 쓴다
    @Query(nativeQuery = true, value = "WITH RECURSIVE descendants AS (" +
            "SELECT c.* FROM finance.finance_categories c WHERE c.parent_id = :id AND c.deleted_at IS NULL " +
            "UNION ALL " +
            "SELECT c.* FROM finance.finance_categories c INNER JOIN descendants d ON c.parent_id = d.id WHERE c.deleted_at IS NULL" +
            ") SELECT * FROM descendants")
    List<FinanceCategoryEntity> findActiveDescendants(@Param("id") UUID id);

    // 자신과 하위 세대 id — 삭제된 행도 따라 내려간다(지운 카테고리의 기록도 상위 필터에 들게)
    @Query(nativeQuery = true, value = "WITH RECURSIVE subtree AS (" +
            "SELECT id FROM finance.finance_categories WHERE id = :id " +
            "UNION ALL " +
            "SELECT c.id FROM finance.finance_categories c INNER JOIN subtree s ON c.parent_id = s.id" +
            ") SELECT id FROM subtree")
    List<UUID> findSubtreeIds(@Param("id") UUID id);

    // 옮길 행(ids)이 대상 장부에서 같은 부모·같은 이름의 활성 행과 겹치는 이름들 — 유니크 인덱스
    // uq_finance_categories_group_parent_name·..._personal_parent_name과 같은 키. groupId NULL이면 각 행 입력자의 개인 장부
    @Query(nativeQuery = true, value = "SELECT DISTINCT m.name FROM finance.finance_categories m " +
            "JOIN finance.finance_categories x ON x.name = m.name " +
            "AND COALESCE(x.parent_id, '00000000-0000-0000-0000-000000000000'::uuid) = COALESCE(m.parent_id, '00000000-0000-0000-0000-000000000000'::uuid) " +
            "AND x.deleted_at IS NULL AND x.id NOT IN (:ids) " +
            "AND ((CAST(:groupId AS uuid) IS NULL AND x.group_id IS NULL AND x.user_id = m.user_id) OR x.group_id = CAST(:groupId AS uuid)) " +
            "WHERE m.id IN (:ids) ORDER BY m.name")
    List<String> findNameConflicts(@Param("ids") Collection<UUID> ids, @Param("groupId") UUID groupId);

    // 소프트 삭제 — 이미 삭제된 행은 시각을 덮어쓰지 않는다(복구가 "같은 시각에 함께 지운 행"만 되살리는 기준)
    @Modifying
    @Query("UPDATE FinanceCategoryEntity c SET c.deletedAt = :now WHERE c.id IN :ids AND c.deletedAt IS NULL")
    void softDeleteAll(@Param("ids") Collection<UUID> ids, @Param("now") Instant now);

    // 삭제 실행 취소 — 같은 장부 하위 중 대상과 같은 시각에 삭제된 행만 되살린다(그 전에 따로 지운 하위는 그대로).
    // 대상이 활성이면 deleted_at = NULL 비교가 거짓이라 아무 행도 바뀌지 않는다(멱등)
    @Modifying
    @Query(nativeQuery = true, value = "WITH RECURSIVE r AS (SELECT id, user_id, group_id, deleted_at FROM finance.finance_categories WHERE id = :id), " +
            "descendants AS (" +
            "SELECT id FROM r " +
            "UNION ALL " +
            "SELECT c.id FROM finance.finance_categories c INNER JOIN descendants d ON c.parent_id = d.id CROSS JOIN r " +
            "WHERE c.deleted_at = r.deleted_at AND c.group_id IS NOT DISTINCT FROM r.group_id AND (r.group_id IS NOT NULL OR c.user_id IS NOT DISTINCT FROM r.user_id)" +
            ") UPDATE finance.finance_categories SET deleted_at = NULL WHERE id IN (SELECT id FROM descendants) " +
            "AND deleted_at = (SELECT deleted_at FROM r)")
    void restoreWithChildren(@Param("id") UUID id);

    // 회원 탈퇴 시 그 사람이 만든 카테고리 — 개인·그룹 소유 모두(시스템은 userId NULL이라 자동 제외).
    // 남은 그룹원에게 넘길 그룹 소유분은 서비스가 먼저 reassignGroupOwned로 옮긴다
    @Modifying
    @Query("UPDATE FinanceCategoryEntity c SET c.deletedAt = :now WHERE c.userId = :userId AND c.deletedAt IS NULL")
    void softDeleteByUserId(@Param("userId") UUID userId, @Param("now") Instant now);

    // 회원 탈퇴 시 그 사람이 만든 그룹 소유 카테고리(삭제된 행 포함)를 넘겨받을 사람 앞으로 바꾼다
    @Modifying
    @Query("UPDATE FinanceCategoryEntity e SET e.userId = :toUserId WHERE e.groupId = :groupId AND e.userId = :fromUserId")
    void reassignGroupOwned(@Param("groupId") UUID groupId, @Param("fromUserId") UUID fromUserId, @Param("toUserId") UUID toUserId);

    // 그룹 공유 전환(groupId 있음)·해제(null)
    @Modifying
    @Query("UPDATE FinanceCategoryEntity c SET c.groupId = :groupId WHERE c.id IN :ids")
    void moveToLedger(@Param("ids") Collection<UUID> ids, @Param("groupId") UUID groupId);

    // 아무도 참조하지 않는 탈퇴 사용자의 소프트 삭제 카테고리만 하드 삭제한다 — 하위가 먼저 지워져야 상위가 대상이 되므로 0이 될 때까지 부른다
    @Modifying
    @Query(nativeQuery = true, value = """
            DELETE FROM finance.finance_categories c WHERE c.user_id = :userId AND c.deleted_at IS NOT NULL
              AND NOT EXISTS (SELECT 1 FROM finance.finance_categories child WHERE child.parent_id = c.id)
              AND NOT EXISTS (SELECT 1 FROM finance.finance_transactions t WHERE t.category_id = c.id)
              AND NOT EXISTS (SELECT 1 FROM finance.finance_asset_snapshots s WHERE s.category_id = c.id)
              AND NOT EXISTS (SELECT 1 FROM finance.finance_budgets b WHERE b.category_id = c.id)
            """)
    int purgeUnreferencedByUserId(@Param("userId") UUID userId);

    @Query(nativeQuery = true, value = "SELECT count(*) FROM finance.finance_categories WHERE user_id = :userId AND deleted_at IS NOT NULL")
    int countDeletedByUserId(@Param("userId") UUID userId);
}
