package com.kista.api.user.adapter.out.persistence.settings;

import com.kista.shared.kernel.NotificationType;
import com.kista.api.user.domain.model.UserSettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class UserSettingsPersistenceAdapterTest {

    @Mock UserSettingsJpaRepository settingsRepo;
    @Mock UserNotificationPrefJpaRepository prefRepo;
    UserSettingsPersistenceAdapter adapter;

    private final UUID USER_ID = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        adapter = new UserSettingsPersistenceAdapter(settingsRepo, prefRepo);
    }

    @Test
    void loadByUserId_returns_empty_when_no_settings_row() {
        when(settingsRepo.findById(USER_ID)).thenReturn(Optional.empty());
        assertThat(adapter.loadByUserId(USER_ID)).isEmpty();
    }

    @Test
    void loadByUserId_assembles_settings_with_prefs() {
        UserSettingsJpaEntity entity = new UserSettingsJpaEntity(USER_ID, List.of("VR"));
        UserNotificationPrefJpaEntity pref = new UserNotificationPrefJpaEntity(USER_ID, "TRADING_ALERT", false);
        when(settingsRepo.findById(USER_ID)).thenReturn(Optional.of(entity));
        when(prefRepo.findByUserId(USER_ID)).thenReturn(List.of(pref));

        Optional<UserSettings> result = adapter.loadByUserId(USER_ID);

        assertThat(result).isPresent();
        assertThat(result.get().isNotificationEnabled(NotificationType.TRADING_ALERT)).isFalse();
        assertThat(result.get().strategySuggestions()).containsExactly("VR");
    }

    // 새 이미지가 저장한 유형을 이전 이미지가 읽는 상황(순차 교체·롤백)
    @Test
    void 모르는_알림_유형은_건너뛰고_아는_유형은_유지한다() {
        UserSettingsJpaEntity entity = new UserSettingsJpaEntity(USER_ID, List.of("VR"));
        List<UserNotificationPrefJpaEntity> rows = List.of(
                new UserNotificationPrefJpaEntity(USER_ID, "FUTURE_ALERT", false),
                new UserNotificationPrefJpaEntity(USER_ID, "MARKET_ALERT", false));
        when(settingsRepo.findById(USER_ID)).thenReturn(Optional.of(entity));
        when(prefRepo.findByUserId(USER_ID)).thenReturn(rows);
        when(settingsRepo.findAllById(List.of(USER_ID))).thenReturn(List.of(entity));
        when(prefRepo.findByUserIdIn(List.of(USER_ID))).thenReturn(rows);

        assertThat(adapter.loadByUserId(USER_ID).orElseThrow().notificationPrefs())
                .containsExactly(Map.entry(NotificationType.MARKET_ALERT, false));
        assertThat(adapter.findOrDefaultByUserIds(List.of(USER_ID)).get(USER_ID).notificationPrefs())
                .containsExactly(Map.entry(NotificationType.MARKET_ALERT, false));
    }

    @Test
    void loadByUserId_defaultsStrategySuggestions_whenColumnNull() {
        UserSettingsJpaEntity entity = new UserSettingsJpaEntity(USER_ID, null);
        when(settingsRepo.findById(USER_ID)).thenReturn(Optional.of(entity));
        when(prefRepo.findByUserId(USER_ID)).thenReturn(List.of());

        Optional<UserSettings> result = adapter.loadByUserId(USER_ID);

        assertThat(result.get().strategySuggestions()).isEqualTo(UserSettings.DEFAULT_STRATEGY_SUGGESTIONS);
    }

    @Test
    void save_persists_settings_and_prefs() {
        UserSettings settings = new UserSettings(USER_ID,
                Map.of(NotificationType.TRADING_ALERT, false), List.of("VR"));

        adapter.save(settings);

        verify(settingsRepo).save(argThat(e -> e.getUserId().equals(USER_ID) 
                && e.getStrategySuggestions().equals(List.of("VR"))));
        verify(prefRepo).save(argThat(e -> e.getType().equals("TRADING_ALERT") && !e.isEnabled()));
    }
}
