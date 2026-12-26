package com.kista.api.notify.adapter.out.gateway;

import com.kista.shared.kernel.AdminNotificationType;
import com.kista.api.support.DomainFixtures;
import com.kista.api.user.application.event.NewUserRegisteredEvent;
import com.kista.api.user.application.event.UserApprovedEvent;
import com.kista.api.user.application.event.UserReappliedEvent;
import com.kista.api.user.application.event.UserRejectedEvent;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.user.domain.model.User;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;
import com.kista.shared.kernel.UserNotificationRequestedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class UserStatusNotifierTest {

    @Mock UserPort userPort;
    @Mock AdminNotifier adminNotifier;
    @Mock UserChannelNotifier userChannelNotifier;
    @InjectMocks UserStatusNotifier notifier;

    private User stub(UserStatus status, UserRole role) {
        User user = DomainFixtures.userWithStatus(UUID.randomUUID(), status, role).withNickname("<b>닉&네임</b>");
        when(userPort.findByIdOrThrow(user.id())).thenReturn(user);
        return user;
    }

    private void assertAdminNotified(String title, User user) {
        verify(adminNotifier).notifyInfo(AdminNotificationType.SIGNUP,
                "🆕 <b>%s</b>\nUID: %s".formatted(title, user.id()));
        verifyNoInteractions(userChannelNotifier);
    }

    @Test
    void 승인_대기_가입은_관리자에게_가입_신청을_알린다() {
        User user = stub(UserStatus.PENDING, UserRole.USER);
        notifier.onNewUserRegistered(new NewUserRegisteredEvent(user.id()));
        assertAdminNotified("신규 가입 신청", user);
    }

    @Test
    void 자동_승인된_가입은_관리자에게_정보로_알린다() {
        User user = stub(UserStatus.ACTIVE, UserRole.USER);
        notifier.onNewUserRegistered(new NewUserRegisteredEvent(user.id()));
        assertAdminNotified("신규 가입 (자동 승인)", user);
    }

    @Test
    void 관리자_seed_가입은_알리지_않는다() {
        User user = stub(UserStatus.ACTIVE, UserRole.ADMIN);
        notifier.onNewUserRegistered(new NewUserRegisteredEvent(user.id()));
        verifyNoInteractions(adminNotifier, userChannelNotifier);
    }

    @Test
    void 재신청은_관리자에게_가입_신청을_알린다() {
        User user = stub(UserStatus.PENDING, UserRole.USER);
        notifier.onUserReapplied(new UserReappliedEvent(user.id()));
        assertAdminNotified("신규 가입 신청", user);
    }

    // 유형이 null이면 유형별 설정 없이 알림 채널만 따른다
    @Test
    void 승인은_본인에게_알린다() {
        UUID userId = UUID.randomUUID();
        notifier.onUserApproved(new UserApprovedEvent(userId));
        verify(userChannelNotifier).notify(new UserNotificationRequestedEvent(userId, null, "KISTA 알림", "✅ 가입이 승인되었습니다."));
        verifyNoInteractions(adminNotifier);
    }

    @Test
    void 거절은_본인에게_알린다() {
        UUID userId = UUID.randomUUID();
        notifier.onUserRejected(new UserRejectedEvent(userId));
        verify(userChannelNotifier).notify(new UserNotificationRequestedEvent(userId, null, "KISTA 알림", "❌ 가입 신청이 거절되었습니다."));
        verifyNoInteractions(adminNotifier);
    }
}
