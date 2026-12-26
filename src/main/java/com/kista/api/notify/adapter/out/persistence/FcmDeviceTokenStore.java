package com.kista.api.notify.adapter.out.persistence;

import com.kista.shared.platform.persistence.UuidV7;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class FcmDeviceTokenStore {

    private final FcmDeviceTokenJpaRepository repository;
    private final FcmInstallationJpaRepository installationRepository; // FID 등록 — 토큰을 대체한다

    @Transactional
    public void save(UUID userId, String token, String platform) {
        repository.upsert(UuidV7.next(), userId, token, normalizePlatform(platform));
    }

    // REQUIRES_NEW — 가입 승인·거절 알림(AFTER_COMMIT 리스너) 발송 중 만료 토큰을 지우므로 커밋된 트랜잭션에 합류하면 삭제가 유실된다
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void delete(UUID userId, String token) {
        // 동일 무효 토큰을 여러 전략 리포트 스레드가 동시에 삭제 시도할 수 있음 — 이미 삭제됐으면 목적 달성으로 간주
        try {
            repository.deleteByUserIdAndToken(userId, token);
        } catch (ObjectOptimisticLockingFailureException _) {
        }
    }

    // 탈퇴 cascade — 사용자 소유 FCM 디바이스 토큰 전체 삭제
    @Transactional
    public void deleteAllByUserId(UUID userId) {
        repository.deleteAllByUserId(userId);
        installationRepository.deleteAllByUserId(userId);
    }

    @Transactional
    public void saveInstallation(UUID userId, String fid, String platform, @Nullable String replacedToken) {
        installationRepository.upsert(UuidV7.next(), userId, fid, normalizePlatform(platform));
        // 같은 기기에 토큰과 FID가 함께 남으면 알림이 두 번 간다
        if (replacedToken != null) {
            repository.deleteByToken(replacedToken);
        }
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW) // delete와 같은 이유 — AFTER_COMMIT 발송 중 삭제가 유실되지 않게
    public void deleteInstallation(UUID userId, String fid) {
        installationRepository.deleteByUserIdAndFid(userId, fid);
    }

    @Transactional(readOnly = true)
    public List<String> findFidsByUserId(UUID userId) {
        return installationRepository.findFidsByUserId(userId);
    }

    @Transactional(readOnly = true)
    public List<String> findTokensByUserId(UUID userId) {
        return repository.findAllByUserId(userId).stream()
                .map(FcmDeviceTokenEntity::getToken)
                .distinct()
                .toList();
    }

    // userIds 중 토큰이나 FID가 1개 이상인 회원
    @Transactional(readOnly = true)
    public Set<UUID> findUserIdsWithDevice(Collection<UUID> userIds) {
        Set<UUID> found = new HashSet<>(repository.findUserIdsIn(userIds));
        found.addAll(installationRepository.findUserIdsIn(userIds));
        return found;
    }

    private static String normalizePlatform(String platform) {
        String normalized = platform == null ? "" : platform.strip().toUpperCase();
        if (!List.of("WEB", "ANDROID", "IOS").contains(normalized)) {
            throw new IllegalArgumentException("알 수 없는 FCM 플랫폼: " + platform + ". 허용값: WEB, ANDROID, IOS");
        }
        return normalized;
    }
}
