package com.kista.api.notify.adapter.out.gateway;

import com.kista.shared.kernel.AdminNotificationType;
import com.kista.api.user.application.event.NewUserRegisteredEvent;
import com.kista.api.user.application.event.UserApprovedEvent;
import com.kista.api.user.application.event.UserReappliedEvent;
import com.kista.api.user.application.event.UserRejectedEvent;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.user.domain.model.User;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;
import com.kista.shared.kernel.UserNotificationRequestedEvent;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// 가입·승인·거절·재신청을 관리자와 본인(알림 채널 설정대로)에게 알린다. 승인·거절은 관리자 웹 화면에서만 한다.
// 발행자가 이벤트를 커밋한 뒤에만 실행한다 — 경합으로 롤백된 요청의 알림이 중복되지 않게
@Component
@RequiredArgsConstructor
class UserStatusNotifier {

    private static final String TITLE = "KISTA 알림"; // 푸시 제목

    private final UserPort userPort;                       // 이벤트 payload가 ID만 담아 실행 시점 재조회
    private final AdminNotifier adminNotifier;             // 관리자 알림
    private final UserChannelNotifier userChannelNotifier; // 본인 알림

    @TransactionalEventListener(fallbackExecution = true)
    public void onNewUserRegistered(NewUserRegisteredEvent event) {
        User user = userPort.findByIdOrThrow(event.userId());
        if (user.role() == UserRole.ADMIN) return; // 관리자 seed 부트스트랩은 알림 불필요
        // ACTIVE면 승인 불필요 설정이라 즉시 활성화된 가입 — 관리자가 할 일이 없는 정보성 알림
        notifyAdmin(user.status() == UserStatus.ACTIVE ? "신규 가입 (자동 승인)" : "신규 가입 신청", user);
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onUserReapplied(UserReappliedEvent event) {
        notifyAdmin("신규 가입 신청", userPort.findByIdOrThrow(event.userId()));
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onUserApproved(UserApprovedEvent event) {
        userChannelNotifier.notify(new UserNotificationRequestedEvent(event.userId(), null, TITLE, "✅ 가입이 승인되었습니다."));
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onUserRejected(UserRejectedEvent event) {
        userChannelNotifier.notify(new UserNotificationRequestedEvent(event.userId(), null, TITLE, "❌ 가입 신청이 거절되었습니다."));
    }

    // 닉네임은 넣지 않는다: 대화에 UID와 함께 남으면 탈퇴 뒤 비식별화한 기록을 다시 사람과 이을 수 있다
    private void notifyAdmin(String title, User user) {
        adminNotifier.notifyInfo(AdminNotificationType.SIGNUP, TelegramHttpClient.html("🆕 <b>%s</b>\nUID: %s", title, user.id()));
    }
}
