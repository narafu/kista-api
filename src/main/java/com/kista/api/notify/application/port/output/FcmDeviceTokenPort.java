package com.kista.api.notify.application.port.output;


import java.util.List;
import java.util.UUID;

public interface FcmDeviceTokenPort {
    void saveInstallation(UUID userId, String fid, String platform);
    void deleteInstallation(UUID userId, String fid);
    List<String> findFidsByUserId(UUID userId);
    void deleteAllByUserId(UUID userId); // 탈퇴 cascade — 사용자 소유 FID 전체 삭제
}
