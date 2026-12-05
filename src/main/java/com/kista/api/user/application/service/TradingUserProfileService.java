package com.kista.api.user.application.service;

import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.user.application.port.output.UserSettingsPort;
import com.kista.api.user.domain.model.User;
import com.kista.api.user.domain.model.UserSettings;
import com.kista.api.user.domain.model.UserStatus;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

// trading-core가 정의한 TradingUserProfilePort의 root 구현(포트 역전) — 복제본 없이 User·UserSettings 원본에서 바로 프로필을 조립한다.
// 소프트 삭제된 사용자는 UserPort가 돌려주지 않으므로 Optional.empty/누락으로 나간다.
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
class TradingUserProfileService implements TradingUserProfilePort {

    private final UserPort userPort;
    private final UserSettingsPort userSettingsPort;

    @Override
    public Optional<TradingUserProfile> findByUserId(UUID userId) {
        return userPort.findById(userId).map(user -> toProfile(user, userSettingsPort.findOrDefault(userId)));
    }

    @Override
    public Map<UUID, TradingUserProfile> findAllByUserIds(List<UUID> userIds) {
        // 활성 사용자가 소수라 사용자별 조회(N+1)를 허용하고, 설정만 일괄 조회한다
        Map<UUID, UserSettings> settings = userSettingsPort.findOrDefaultByUserIds(userIds);
        return userIds.stream().distinct()
                .map(userPort::findById).flatMap(Optional::stream)
                .collect(Collectors.toMap(User::id, user -> toProfile(user, settings.get(user.id()))));
    }

    @Override
    public List<TradingUserProfile> findAllActive() {
        List<User> users = userPort.findAllByStatus(UserStatus.ACTIVE);
        Map<UUID, UserSettings> settings = userSettingsPort.findOrDefaultByUserIds(users.stream().map(User::id).toList());
        return users.stream().map(user -> toProfile(user, settings.get(user.id()))).toList();
    }

    @Override
    public List<UUID> findActiveUserIds() {
        return userPort.findIdsByStatus(UserStatus.ACTIVE);
    }

    private TradingUserProfile toProfile(User user, UserSettings settings) {
        return new TradingUserProfile(user.id(), settings.notificationPrefs(),
                user.telegramBotToken(), user.telegramChatId(), user.notificationChannel());
    }
}
