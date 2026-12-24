package com.kista.api.notify.adapter.out.gateway;

import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.shared.platform.telegram.TelegramProperties;
import com.kista.shared.kernel.AdminNotificationRequestedEvent;
import com.kista.shared.kernel.AppErrorRaisedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.Arrays;

// 관리자 봇 발송의 유일한 통로 — notify 안 리스너는 직접 부르고, 다른 모듈은 AdminNotificationRequestedEvent를 발행한다
@Slf4j
@Component
@RequiredArgsConstructor
public class TelegramAdapter {

    private final TelegramHttpClient telegramHttpClient; // 공통 HTTP 전송 유틸
    private final TelegramProperties props;              // 관리자 봇 설정
    private final ApplicationEventPublisher eventPublisher; // 오류 보고 이벤트 발행 — ops 리스너가 app_error_logs에 저장

    // 업무 모듈의 관리자 알림 요청 — 동기 @EventListener라 EPR 행을 남기지 않는다
    @EventListener
    public void onAdminNotificationRequested(AdminNotificationRequestedEvent event) {
        if (!event.error()) {
            notifyInfo(event.message());
            return;
        }
        RuntimeException error = new RuntimeException(event.message());
        // app_error_logs는 스택 앞 30줄만 남긴다 — 이벤트를 거친 Spring 프레임이 그 자리를 채우지 않게 우리 코드만 남겨 알린 위치를 찾게 한다
        error.setStackTrace(Arrays.stream(error.getStackTrace())
                .filter(frame -> frame.getClassName().startsWith("com.kista.")).toArray(StackTraceElement[]::new));
        notifyError(error);
    }

    public void notifyError(Exception e) {
        // 발송 전에 오류 보고 이벤트를 먼저 발행 — 저장은 ops AppErrorRaisedListener가 담당
        // 리스너 예외가 관리자 텔레그램 발송을 막지 않도록 격리
        try {
            eventPublisher.publishEvent(AppErrorRaisedEvent.of(e, TelegramAdapter.class.getSimpleName()));
        } catch (Exception reportEx) {
            log.warn("오류 보고 이벤트 발행 실패: {}", reportEx.getMessage());
        }
        send(TelegramHttpClient.adminErrorText(e.getMessage()));
    }

    public void notifyInfo(String message) {
        send(message); // 일반 정보성 메시지 그대로 전송
    }

    // 관리자 봇 채팅방으로 단순 메시지 전송
    private void send(String text) {
        telegramHttpClient.sendMessage(props.chatId(), text, props.botToken());
    }
}
