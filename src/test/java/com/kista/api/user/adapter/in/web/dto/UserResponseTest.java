package com.kista.api.user.adapter.in.web.dto;

import java.time.Instant;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.api.user.domain.model.User;
import com.kista.api.user.domain.model.UserSettings;
import com.kista.api.support.DomainFixtures;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import com.kista.api.user.domain.model.UserStatus;

class UserResponseTest {

    @Test
    void from_rejectedUser_exposesRejectReason() {
        UUID userId = UUID.randomUUID();
        User user = DomainFixtures.userWithStatus(userId, UserStatus.REJECTED)
                .withRejection("허위 정보 기재", Instant.now(FixedClockTestConfig.FIXED));
        UserSettings settings = UserSettings.defaultFor(userId);

        UserResponse response = UserResponse.from(user, settings, null);

        assertThat(response.rejectReason()).isEqualTo("허위 정보 기재");
    }

    @Test
    void from_activeUserWithLingeringReason_masksRejectReasonAsNull() {
        // 과거 REJECTED -> 재신청 승인으로 ACTIVE 전환된 사용자 — reject_reason 컬럼에 값이 남아있어도 노출 금지
        UUID userId = UUID.randomUUID();
        User rejectedThenApproved = DomainFixtures.userWithStatus(userId, UserStatus.REJECTED)
                .withRejection("잔존 사유", Instant.now(FixedClockTestConfig.FIXED))
                .withStatus(UserStatus.ACTIVE);
        UserSettings settings = UserSettings.defaultFor(userId);

        UserResponse response = UserResponse.from(rejectedThenApproved, settings, null);

        assertThat(response.rejectReason()).isNull();
    }

    @Test
    void from_pendingUser_rejectReasonIsNull() {
        UUID userId = UUID.randomUUID();
        User user = DomainFixtures.userWithStatus(userId, UserStatus.PENDING);
        UserSettings settings = UserSettings.defaultFor(userId);

        UserResponse response = UserResponse.from(user, settings, null);

        assertThat(response.rejectReason()).isNull();
    }
}
