package com.kista.api.user.application.service;

import com.kista.api.user.application.port.output.AdminNotificationSettingsPort;
import com.kista.api.user.application.port.output.PushDevicePort;
import com.kista.api.user.application.port.output.TelegramBotInfoPort;
import com.kista.api.user.domain.model.AdminNotificationSettings;
import com.kista.api.user.domain.model.User;
import com.kista.api.user.domain.model.UserRole;
import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.NotificationChannel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Set;
import java.util.UUID;

// 관리자 알림 설정 — 관리자가 자기 수단·봇·종류를 정한다. 개인 알림 설정(UserProfileService·UserSettingsService)과 따로 둔다
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class AdminNotificationSettingsService {

    private final AdminNotificationSettingsPort settingsPort;
    private final TelegramBotInfoPort telegramBotInfoPort; // 봇 토큰 검증 + username 취득
    private final PushDevicePort pushDevicePort; // 푸시 기기 등록 여부

    @Transactional(readOnly = true)
    public AdminNotificationSettings get(UUID adminId) {
        return settingsPort.findOrDefault(adminId);
    }

    // 관리자 알림을 실제로 받을 수 있는 활성 관리자가 한 명도 없는지
    @Transactional(readOnly = true)
    public boolean noReachableAdmin() {
        List<AdminNotificationSettings> admins = settingsPort.findActiveAdmins().stream().filter(s -> !s.isOff()).toList();
        if (admins.stream().anyMatch(s -> s.channel().includesTelegram() && s.hasTelegramBot())) return false;
        // 푸시를 골라도 등록된 기기가 없으면 받지 못한다
        Set<UUID> withDevice = pushDevicePort.findUserIdsWithDevice(admins.stream().map(AdminNotificationSettings::userId).toList());
        return admins.stream().noneMatch(s -> s.channel().includesFcm() && withDevice.contains(s.userId()));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED) // 텔레그램 봇 확인 HTTP 포함 — 저장은 포트가 짧은 트랜잭션으로 한다
    public void updateTelegram(UUID adminId, String botToken, String chatId) {
        // 검증에 실패하면 IllegalArgumentException — 기존 연결은 그대로 남는다
        String botUsername = telegramBotInfoPort.getUsername(botToken);
        settingsPort.update(adminId, s -> s.withTelegram(botToken, chatId, botUsername));
        log.info("[userId={}] 관리자 알림 텔레그램 연결: botUsername={}", adminId, botUsername);
    }

    public void removeTelegram(UUID adminId) {
        settingsPort.update(adminId, AdminNotificationSettings::withoutTelegram);
        log.info("[userId={}] 관리자 알림 텔레그램 해제", adminId);
    }

    public void updateChannel(UUID adminId, NotificationChannel channel) {
        settingsPort.update(adminId, s -> s.withChannel(channel));
        log.info("[userId={}] 관리자 알림 수단 변경: channel={}", adminId, channel);
    }

    public void updateType(UUID adminId, AdminNotificationType type, boolean enabled) {
        settingsPort.update(adminId, s -> s.withType(type, enabled));
        log.info("[userId={}] 관리자 알림 종류 변경: type={}, enabled={}", adminId, type, enabled);
    }

    // 이 회원의 기기를 푸시에 등록해 둬야 하는지 — 개인 알림과 관리자 알림이 기기 등록을 함께 쓴다
    @Transactional(readOnly = true)
    public boolean pushEnabled(User user) {
        return user.notificationChannel().includesFcm()
                || user.role() == UserRole.ADMIN && settingsPort.findOrDefault(user.id()).channel().includesFcm();
    }
}
