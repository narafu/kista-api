package com.kista.api.notify.adapter.out.gateway;

import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.shared.platform.telegram.TelegramProperties;
import com.kista.api.notify.application.port.output.NotifyPort;
import com.kista.shared.kernel.AppErrorRaisedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class TelegramAdapter implements NotifyPort {

    static final int MAX_ERROR_MESSAGE_LENGTH = 500; // 텔레그램 4,096자 한도 안에서 HTML 이스케이프로 늘어나도 넉넉한 길이

    private final TelegramHttpClient telegramHttpClient; // 공통 HTTP 전송 유틸
    private final TelegramProperties props;              // 관리자 봇 설정
    private final ApplicationEventPublisher eventPublisher; // 오류 보고 이벤트 발행 — ops 리스너가 app_error_logs에 저장

    @Override
    public void notifyError(Exception e) {
        // 발송 전에 오류 보고 이벤트를 먼저 발행 — 저장은 ops AppErrorRaisedListener가 담당
        // 리스너 예외가 관리자 텔레그램 발송을 막지 않도록 격리
        try {
            eventPublisher.publishEvent(AppErrorRaisedEvent.of(e, TelegramAdapter.class.getSimpleName()));
        } catch (Exception reportEx) {
            log.warn("오류 보고 이벤트 발행 실패: {}", reportEx.getMessage());
        }
        send("<b>⚠️ 관리자 알림</b>\n%s".formatted(TelegramHttpClient.escapeHtml(truncate(e.getMessage()))));
    }

    @Override
    public void notifyInfo(String message) {
        send(message); // 일반 정보성 메시지 그대로 전송
    }

    // 외부 API 오류는 응답 본문 전체가 예외 메시지에 들어와 수천~만 자가 된다(Spring 7은 본문을 자르지 않는다).
    // 텔레그램 한도(4,096자, 이스케이프 뒤)를 넘으면 발송 자체가 실패해 알림이 사라지므로 앞부분만 보낸다 —
    // 전체 메시지는 AppErrorRaisedEvent로 오류 로그에 남는다
    static @Nullable String truncate(@Nullable String message) {
        if (message == null || message.length() <= MAX_ERROR_MESSAGE_LENGTH) return message;
        return message.substring(0, MAX_ERROR_MESSAGE_LENGTH)
                + "…(" + (message.length() - MAX_ERROR_MESSAGE_LENGTH) + "자 생략, 전체는 오류 로그)";
    }

    // 관리자 봇 채팅방으로 단순 메시지 전송
    private void send(String text) {
        telegramHttpClient.sendMessage(props.chatId(), text, props.botToken());
    }
}
