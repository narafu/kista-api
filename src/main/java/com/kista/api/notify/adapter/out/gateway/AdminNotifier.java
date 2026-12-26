package com.kista.api.notify.adapter.out.gateway;

import com.kista.api.user.application.port.output.AdminNotificationSettingsPort;
import com.kista.api.user.domain.model.AdminNotificationSettings;
import com.kista.shared.kernel.AdminNotificationRequestedEvent;
import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.AppErrorRaisedEvent;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

// 관리자 알림의 유일한 통로 — notify 안 리스너는 직접 부르고, 다른 모듈은 AdminNotificationRequestedEvent를 발행한다.
// 관리자마다 정한 종류와 수단으로 보내고, 어떤 실패도 호출자로 전파하지 않는다(매매 흐름이 알림 때문에 끊기지 않게)
@Slf4j
@Component
@RequiredArgsConstructor
public class AdminNotifier {

    private static final String PUSH_TITLE = "KISTA 관리자 알림"; // 푸시 제목 — 개인 알림과 구분
    // FCM 한도는 4KB(한글 1자 3바이트). 넘으면 INVALID_ARGUMENT로 거절돼 FcmAdapter가 멀쩡한 기기를 무효로 보고 지운다
    private static final int MAX_PUSH_BODY_LENGTH = 1_000;

    private final AdminNotificationSettingsPort settingsPort; // 받는 사람과 수단·종류
    private final TelegramHttpClient telegramHttpClient;      // 관리자별 봇으로 텔레그램 발송
    private final FcmAdapter fcmAdapter;                      // 푸시 발송
    private final ApplicationEventPublisher eventPublisher;   // 오류 보고 이벤트 발행 — ops 리스너가 app_error_logs에 저장

    private volatile List<AdminNotificationSettings> lastKnown = List.of(); // 마지막으로 읽은 받는 사람 — DB가 멈춰도 텔레그램은 보낸다

    // 첫 관리자 알림 전에 DB가 멈춰도 보낼 곳을 알게 목록을 미리 읽는다 — 조회 실패는 refreshRecipients()가 삼켜 기동을 막지 않는다
    @EventListener(ApplicationReadyEvent.class)
    void onReady() {
        refreshRecipients();
    }

    // 업무 모듈의 관리자 알림 요청 — 동기 @EventListener라 EPR 행을 남기지 않는다
    @EventListener
    public void onAdminNotificationRequested(AdminNotificationRequestedEvent event) {
        if (!event.error()) {
            notifyInfo(event.type(), event.message());
            return;
        }
        RuntimeException error = new RuntimeException(event.message());
        // app_error_logs는 스택 앞 30줄만 남긴다 — 이벤트를 거친 Spring 프레임이 그 자리를 채우지 않게 우리 코드만 남겨 알린 위치를 찾게 한다
        error.setStackTrace(Arrays.stream(error.getStackTrace())
                .filter(frame -> frame.getClassName().startsWith("com.kista.")).toArray(StackTraceElement[]::new));
        notifyError(error);
    }

    public void notifyError(Exception e) {
        // 발송 전에 오류 보고 이벤트를 먼저 발행 — 저장은 ops AppErrorRaisedListener가 담당. 모두 알림을 꺼도 오류 로그에는 남는다
        // 리스너 예외가 관리자 알림 발송을 막지 않도록 격리
        try {
            eventPublisher.publishEvent(AppErrorRaisedEvent.of(e, AdminNotifier.class.getSimpleName()));
        } catch (Exception reportEx) {
            log.warn("오류 보고 이벤트 발행 실패: {}", reportEx.getMessage());
        }
        send(AdminNotificationType.ERROR, TelegramHttpClient.adminErrorText(e.getMessage()));
    }

    // 오류 로그에 남기지 않는 알림 — html은 텔레그램 HTML
    public void notifyInfo(AdminNotificationType type, String html) {
        send(type, html);
    }

    private void send(AdminNotificationType type, String html) {
        boolean refreshed = refreshRecipients();
        for (AdminNotificationSettings admin : lastKnown) {
            if (admin.isEnabled(type)) sendTo(admin, type, html, refreshed);
        }
    }

    // 받는 사람을 다시 읽는다 — 실패하면 false, lastKnown은 마지막 목록 그대로
    private boolean refreshRecipients() {
        try {
            lastKnown = settingsPort.findActiveAdmins();
            return true;
        } catch (Exception e) {
            log.warn("관리자 알림 받는 사람 조회 실패 — 마지막 목록 {}명 사용(텔레그램만): {}", lastKnown.size(), e.getMessage());
            return false;
        }
    }

    // Telegram/FCM 순서 고정, 관리자별·수단별 실패는 서로 격리.
    // pushAvailable=false면 푸시를 건너뛴다 — 기기도 DB에 있어 조회가 커넥션 대기만큼 다음 관리자와 발행 스레드를 막는다
    private void sendTo(AdminNotificationSettings admin, AdminNotificationType type, String html, boolean pushAvailable) {
        if (admin.channel().includesTelegram() && admin.hasTelegramBot()) {
            try {
                telegramHttpClient.sendMessage(TelegramHttpClient.Target.ADMIN, admin.telegramChatId(), html, admin.telegramBotToken());
            } catch (Exception e) {
                log.warn("[userId={}] 관리자 알림({}) 텔레그램 발송 실패: {}", admin.userId(), type, e.getMessage());
            }
        }
        if (pushAvailable && admin.channel().includesFcm()) {
            try {
                fcmAdapter.send(admin.userId(), PUSH_TITLE, pushBody(html));
            } catch (Exception e) {
                log.warn("[userId={}] 관리자 알림({}) FCM 발송 실패: {}", admin.userId(), type, e.getMessage());
            }
        }
    }

    // FCM은 HTML을 렌더링하지 않는다 — 평문으로 바꾸고 한도에 맞게 앞부분만 보낸다
    private static String pushBody(String html) {
        String plain = TelegramHttpClient.toPlainText(html);
        if (plain.length() <= MAX_PUSH_BODY_LENGTH) return plain;
        int end = MAX_PUSH_BODY_LENGTH - 1; // "…" 자리
        if (Character.isHighSurrogate(plain.charAt(end - 1))) end--; // 이모지 한가운데(서로게이트 쌍)를 자르지 않는다
        return plain.substring(0, end) + "…";
    }
}
