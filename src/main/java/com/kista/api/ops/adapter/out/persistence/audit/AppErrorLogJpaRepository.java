package com.kista.api.ops.adapter.out.persistence.audit;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

interface AppErrorLogJpaRepository extends JpaRepository<AppErrorLogEntity, UUID> {

    // 보존 기한이 지난 행을 limit건까지 지우고 error_type별 건수를 돌려준다 — 지울 행이 없으면 빈 목록
    @Query(nativeQuery = true, value = """
            WITH deleted AS (
                DELETE FROM public.app_error_logs WHERE id IN (
                    SELECT id FROM public.app_error_logs
                    WHERE resolved_at < :resolvedBefore OR created_at < :createdBefore
                    LIMIT :limit)
                RETURNING error_type)
            SELECT error_type AS errorType, count(*) AS count FROM deleted GROUP BY error_type
            """)
    List<DeletedCount> deleteExpired(@Param("resolvedBefore") Instant resolvedBefore,
            @Param("createdBefore") Instant createdBefore, @Param("limit") int limit);

    interface DeletedCount {
        String getErrorType();
        long getCount();
    }
}
