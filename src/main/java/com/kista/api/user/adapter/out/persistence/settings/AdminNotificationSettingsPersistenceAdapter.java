package com.kista.api.user.adapter.out.persistence.settings;

import com.kista.api.user.application.port.output.AdminNotificationSettingsPort;
import com.kista.api.user.domain.model.AdminNotificationSettings;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.UUID;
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
    public void save(AdminNotificationSettings settings) {
        repository.save(AdminNotificationSettingsEntity.fromModel(settings));
    }

    @Override
    public void deleteByUserId(UUID userId) {
        repository.deleteById(userId); // 행이 없으면 no-op
    }
}
