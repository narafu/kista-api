package com.kista.api.user.application.port.output;

import com.kista.api.user.domain.model.AdminNotificationSettings;
import org.springframework.modulith.NamedInterface;

import java.util.List;
import java.util.UUID;
import java.util.function.UnaryOperator;

@NamedInterface("api") // notify가 관리자 알림을 받을 사람을 읽는다
public interface AdminNotificationSettingsPort {

    // 저장된 설정이 없으면 기본값
    AdminNotificationSettings findOrDefault(UUID userId);

    // 지금 관리자 알림 대상인 사람 전원(ADMIN·ACTIVE, 약관 동의 전 seed 제외) — 저장된 설정이 없으면 기본값으로 채운다
    List<AdminNotificationSettings> findActiveAdmins();

    // 회원 행을 잠그고 저장된 값(없으면 기본값)에 change를 적용한다 — 동시 변경이 서로 덮어쓰지 않는다. 관리자가 아니면 IllegalStateException
    void update(UUID userId, UnaryOperator<AdminNotificationSettings> change);

    // 역할 변경(승격 포함)·탈퇴 정리 — 행이 없으면 no-op
    void deleteByUserId(UUID userId);
}
