package com.kista.api.notify.application.port.output;

import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.UUID;

public interface FcmDeviceTokenPort {
    void save(UUID userId, String token, String platform);
    void delete(UUID userId, String token);
    List<String> findTokensByUserId(UUID userId);
    void saveInstallation(UUID userId, String fid, String platform, @Nullable String replacedToken); // replacedToken: 같은 기기의 옛 토큰(함께 삭제)
    void deleteInstallation(UUID userId, String fid);
    List<String> findFidsByUserId(UUID userId);
    void deleteAllByUserId(UUID userId); // 탈퇴 cascade — 사용자 소유 토큰·FID 전체 삭제
}
