package com.kista.api.user.application.service;

import com.kista.shared.kernel.NotificationType;
import com.kista.api.user.domain.model.UserSettings;
import com.kista.api.user.application.port.output.UserSettingsPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserSettingsServiceTest {

    @Mock UserSettingsPort userSettingsPort;
    @InjectMocks UserSettingsService service;

    private final UUID USER_ID = UUID.randomUUID();

    @Test
    void getByUserId_returns_defaults_when_no_record() {
        when(userSettingsPort.findOrDefault(USER_ID)).thenReturn(UserSettings.defaultFor(USER_ID));
        UserSettings result = service.getByUserId(USER_ID);
        assertThat(result.isNotificationEnabled(NotificationType.TRADING_ALERT)).isTrue();
    }

    @Test
    void getByUserId_returns_stored_settings() {
        UserSettings stored = new UserSettings(USER_ID, Map.of(NotificationType.TRADING_ALERT, false),
                UserSettings.DEFAULT_STRATEGY_SUGGESTIONS);
        when(userSettingsPort.findOrDefault(USER_ID)).thenReturn(stored);
        assertThat(service.getByUserId(USER_ID)).isSameAs(stored);
    }

    @Test
    void updateNotificationPref_saves_updated_pref() {
        UserSettings existing = new UserSettings(USER_ID, Map.of(), UserSettings.DEFAULT_STRATEGY_SUGGESTIONS);
        when(userSettingsPort.findOrDefault(USER_ID)).thenReturn(existing);

        service.updateNotificationPref(USER_ID, NotificationType.TRADING_ALERT, false);

        verify(userSettingsPort).save(argThat(s ->
                !s.isNotificationEnabled(NotificationType.TRADING_ALERT)));
    }

    @Test
    void updateStrategySuggestions_saves_updated_list() {
        UserSettings existing = new UserSettings(USER_ID, Map.of(), UserSettings.DEFAULT_STRATEGY_SUGGESTIONS);
        when(userSettingsPort.findOrDefault(USER_ID)).thenReturn(existing);

        service.updateStrategySuggestions(USER_ID, List.of("커스텀전략"));

        verify(userSettingsPort).save(argThat(s -> s.strategySuggestions().equals(List.of("커스텀전략"))));
    }
}
