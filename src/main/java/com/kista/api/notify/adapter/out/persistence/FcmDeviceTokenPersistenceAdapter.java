package com.kista.api.notify.adapter.out.persistence;

import com.kista.api.notify.application.port.output.FcmDeviceTokenPort;
import com.kista.shared.platform.persistence.UuidV7;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class FcmDeviceTokenPersistenceAdapter implements FcmDeviceTokenPort {

    private final FcmInstallationJpaRepository installationRepository; // FID 등록

    @Override
    @Transactional
    public void deleteAllByUserId(UUID userId) {
        installationRepository.deleteAllByUserId(userId);
    }

    @Override
    @Transactional
    public void saveInstallation(UUID userId, String fid, String platform) {
        installationRepository.upsert(UuidV7.next(), userId, fid, normalizePlatform(platform));
    }

    @Override
    // REQUIRES_NEW — 가입 승인·거절 알림(AFTER_COMMIT 리스너) 발송 중 무효 FID를 지우므로 커밋된 트랜잭션에 합류하면 삭제가 유실된다
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void deleteInstallation(UUID userId, String fid) {
        installationRepository.deleteByUserIdAndFid(userId, fid);
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> findFidsByUserId(UUID userId) {
        return installationRepository.findFidsByUserId(userId);
    }

    private static String normalizePlatform(String platform) {
        String normalized = platform == null ? "" : platform.strip().toUpperCase();
        if (!List.of("WEB", "ANDROID", "IOS").contains(normalized)) {
            throw new IllegalArgumentException("알 수 없는 FCM 플랫폼: " + platform + ". 허용값: WEB, ANDROID, IOS");
        }
        return normalized;
    }
}
