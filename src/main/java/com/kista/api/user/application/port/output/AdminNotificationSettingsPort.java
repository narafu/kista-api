package com.kista.api.user.application.port.output;

import com.kista.api.user.domain.model.AdminNotificationSettings;
import org.springframework.modulith.NamedInterface;

import java.util.List;
import java.util.UUID;

@NamedInterface("api") // notify가 관리자 알림을 받을 사람을 읽는다
public interface AdminNotificationSettingsPort {

    // 저장된 설정이 없으면 기본값
    AdminNotificationSettings findOrDefault(UUID userId);

    // 지금 관리자 알림 대상인 사람 전원(ADMIN·ACTIVE) — 저장된 설정이 없으면 기본값으로 채운다
    List<AdminNotificationSettings> findActiveAdmins();

    void save(AdminNotificationSettings settings);

    // 권한 해제·탈퇴 정리 — 행이 없으면 no-op
    void deleteByUserId(UUID userId);
}
