package com.kista.api.notify.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

interface FcmDeviceTokenJpaRepository extends JpaRepository<FcmDeviceTokenEntity, UUID> {
    @Query("SELECT DISTINCT d.userId FROM FcmDeviceTokenEntity d WHERE d.userId IN :userIds")
    List<UUID> findUserIdsIn(@Param("userIds") Collection<UUID> userIds);

    List<FcmDeviceTokenEntity> findAllByUserId(UUID userId);
    void deleteByUserIdAndToken(UUID userId, String token);
    // FID로 바뀐 기기의 옛 토큰 삭제 — 다른 사용자가 쓰던 기기일 수 있어 소유자를 보지 않는다(토큰 upsert가 소유자를 옮기는 것과 같다)
    @Modifying
    @Query("DELETE FROM FcmDeviceTokenEntity t WHERE t.token = :token")
    void deleteByToken(@Param("token") String token);

    // 탈퇴 cascade·전체 세션 폐기. 벌크 삭제 — 같은 행을 동시에 지워도 0건으로 끝난다
    @Modifying
    @Query("DELETE FROM FcmDeviceTokenEntity t WHERE t.userId = :userId")
    void deleteAllByUserId(@Param("userId") UUID userId);

    // token 유니크 제약 위 네이티브 upsert — 동시 요청 race를 애플리케이션 레벨 조회-후-저장 없이 원천 차단
    @Modifying
    @Query(value = """
            INSERT INTO public.fcm_device_tokens (id, user_id, token, platform)
            VALUES (:id, :userId, :token, :platform)
            ON CONFLICT (token)
            DO UPDATE SET user_id = excluded.user_id, platform = excluded.platform
            """, nativeQuery = true)
    void upsert(@Param("id") UUID id, @Param("userId") UUID userId, @Param("token") String token, @Param("platform") String platform);
}
