package com.kista.api.notify.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

interface FcmInstallationJpaRepository extends JpaRepository<FcmInstallationEntity, UUID> {
    @Query("SELECT DISTINCT d.userId FROM FcmInstallationEntity d WHERE d.userId IN :userIds")
    List<UUID> findUserIdsIn(@Param("userIds") Collection<UUID> userIds);

    @Query("SELECT i.fid FROM FcmInstallationEntity i WHERE i.userId = :userId ORDER BY i.id")
    List<String> findFidsByUserId(@Param("userId") UUID userId);

    // 벌크 삭제 — 여러 발송 스레드가 같은 무효 FID를 동시에 지워도 0건으로 끝난다
    @Modifying
    @Query("DELETE FROM FcmInstallationEntity i WHERE i.userId = :userId AND i.fid = :fid")
    void deleteByUserIdAndFid(@Param("userId") UUID userId, @Param("fid") String fid);

    @Modifying
    @Query("DELETE FROM FcmInstallationEntity i WHERE i.userId = :userId")
    void deleteAllByUserId(@Param("userId") UUID userId); // 탈퇴 cascade

    // fid 유니크 제약 위 네이티브 upsert — 같은 기기에서 다른 사용자가 로그인하면 소유자가 바뀐다
    @Modifying
    @Query(value = """
            INSERT INTO public.fcm_installations (id, user_id, fid, platform)
            VALUES (:id, :userId, :fid, :platform)
            ON CONFLICT (fid)
            DO UPDATE SET user_id = excluded.user_id, platform = excluded.platform
            """, nativeQuery = true)
    void upsert(@Param("id") UUID id, @Param("userId") UUID userId, @Param("fid") String fid, @Param("platform") String platform);
}
