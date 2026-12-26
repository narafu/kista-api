package com.kista.api.user.adapter.out.persistence.settings;

import com.kista.api.user.application.port.output.AdminNotificationSettingsPort;
import com.kista.api.user.domain.model.AdminNotificationSettings;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
class AdminNotificationSettingsPersistenceAdapter implements AdminNotificationSettingsPort {

    private final AdminNotificationSettingsJpaRepository repository;

    @Override
    public AdminNotificationSettings findOrDefault(UUID userId) {
        return repository.findById(userId).map(AdminNotificationSettingsEntity::toModel)
                .orElseGet(() -> AdminNotificationSettings.defaultFor(userId));
    }

    @Override
    public List<AdminNotificationSettings> findActiveAdmins() {
        List<UUID> adminIds = repository.findActiveAdminIds();
        Map<UUID, AdminNotificationSettings> saved = repository.findAllById(adminIds).stream()
                .collect(Collectors.toMap(AdminNotificationSettingsEntity::getUserId, AdminNotificationSettingsEntity::toModel));
        return adminIds.stream().map(id -> saved.getOrDefault(id, AdminNotificationSettings.defaultFor(id))).toList();
    }

    @Override
    @Transactional
    public void update(UUID userId, UnaryOperator<AdminNotificationSettings> change) {
        // 강등·탈퇴와 겹치면 그쪽이 끝난 뒤의 역할로 판정한다 — 지운 행을 되살리지 않는다
        repository.lockAdminById(userId)
                .orElseThrow(() -> new IllegalStateException("관리자만 관리자 알림을 설정할 수 있습니다."));
        repository.save(AdminNotificationSettingsEntity.fromModel(change.apply(findOrDefault(userId))));
    }

    @Override
    public void deleteByUserId(UUID userId) {
        repository.deleteByUserId(userId); // 행이 없으면 no-op
    }
}
