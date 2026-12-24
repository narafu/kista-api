package com.kista.api.ops.adapter.out.persistence.audit;

import com.kista.api.ops.domain.model.AuditLog;
import com.kista.api.ops.domain.model.AuditAction;
import com.kista.shared.platform.page.InstantKeyset;
import com.kista.shared.platform.time.KstDateRange;
import jakarta.persistence.EntityManager;
import org.jspecify.annotations.Nullable;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE) // AuditLogJpaRepository가 package-private
public class AuditLogStore {

    private final AuditLogJpaRepository repo; // audit_logs 테이블 JPA 저장소
    private final EntityManager entityManager; // 기간·커서 조합 조회용

    // 감사 로그 기록 (adminId 기준, payload는 action 관련 메타데이터)
    public void log(@Nullable UUID adminId, AuditAction action, @Nullable UUID targetId, @Nullable Map<String, Object> payload) {
        // 엔티티 생성 후 저장 (id·createdAt은 DB 자동 부여, payload는 Hibernate가 jsonb로 직접 매핑)
        AuditLogEntity entity = new AuditLogEntity(null, adminId, action.name(), action.getTargetType(), targetId, payload);
        repo.save(entity);
    }

    // id로 단건 조회
    public AuditLog findById(UUID id) {
        return repo.findById(id).map(this::toDomain).orElseThrow(() -> new NoSuchElementException("감사 로그를 찾을 수 없습니다."));
    }

    // 기간 keyset 조회 (created_at DESC, id DESC) — limit은 hasMore 판정용 size+1
    public List<AuditLog> findPage(KstDateRange range, @Nullable InstantKeyset after, int limit) {
        // 기간·커서는 있는 것만 조건으로 붙인다(조건 문자열은 고정 리터럴, 값은 전부 바인딩)
        StringBuilder jpql = new StringBuilder("SELECT a FROM AuditLogEntity a WHERE 1 = 1");
        if (range.from() != null) jpql.append(" AND a.createdAt >= :from");
        if (range.toExclusive() != null) jpql.append(" AND a.createdAt < :toExclusive");
        if (after != null) jpql.append(" AND (a.createdAt < :afterAt OR (a.createdAt = :afterAt AND a.id < :afterId))");
        jpql.append(" ORDER BY a.createdAt DESC, a.id DESC");
        var query = entityManager.createQuery(jpql.toString(), AuditLogEntity.class).setMaxResults(limit);
        if (range.from() != null) query.setParameter("from", range.from());
        if (range.toExclusive() != null) query.setParameter("toExclusive", range.toExclusive());
        if (after != null) {
            query.setParameter("afterAt", after.createdAt());
            query.setParameter("afterId", after.id());
        }
        return query.getResultList().stream().map(this::toDomain).toList();
    }

    // 엔티티 → 도메인 record 변환 (payload는 Hibernate가 이미 Map으로 매핑)
    private AuditLog toDomain(AuditLogEntity entity) {
        return new AuditLog(entity.getId(), entity.getAdminId(), entity.getAction(), entity.getTargetType(), entity.getTargetId(), entity.getPayload(), entity.getCreatedAt());
    }
}
