package com.kista.api.notify.adapter.out.gateway;

import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.shared.platform.telegram.TelegramProperties;
import com.kista.shared.kernel.AdminNotificationRequestedEvent;
import com.kista.shared.kernel.AppErrorRaisedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

// HTTP 전송 상세(URL·빈 토큰 가드·오류 삼킴)는 platform TelegramHttpClientTest가 검증 — 여기선 어댑터의 위임 인자만 확인한다
@ExtendWith(MockitoExtension.class)
class TelegramAdapterTest {

    @Mock TelegramHttpClient telegramHttpClient;
    @Mock ApplicationEventPublisher eventPublisher;

    TelegramAdapter adapter;

    static final TelegramProperties PROPS =
            new TelegramProperties("test-token", "chat-123");

    @BeforeEach
    void setUp() {
        adapter = new TelegramAdapter(telegramHttpClient, PROPS, eventPublisher);
    }

    @Test
    void notifyInfo_관리자_채팅방과_봇_토큰으로_메시지를_그대로_전송한다() {
        adapter.notifyInfo("스케쥴러 시작");

        verify(telegramHttpClient).sendMessage("chat-123", "스케쥴러 시작", "test-token");
    }

    @Test
    void notifyError_예외_메시지를_관리자_알림_문구로_감싸_전송한다() {
        ArgumentCaptor<String> textCaptor = ArgumentCaptor.forClass(String.class);

        adapter.notifyError(new RuntimeException("Toss API 호출 실패"));

        verify(telegramHttpClient).sendMessage(org.mockito.ArgumentMatchers.eq("chat-123"), textCaptor.capture(),
                org.mockito.ArgumentMatchers.eq("test-token"));
        assertThat(textCaptor.getValue())
                .contains("⚠️ 관리자 알림")
                .contains("Toss API 호출 실패");
    }

    @Test
    void notifyError_긴_오류_본문은_앞부분만_보내_텔레그램_한도를_넘지_않는다() {
        ArgumentCaptor<String> textCaptor = ArgumentCaptor.forClass(String.class);
        String body = "<html>" + "x".repeat(10_000) + "</html>";

        adapter.notifyError(new RuntimeException("502 Bad Gateway: \"" + body + "\""));

        verify(telegramHttpClient).sendMessage(org.mockito.ArgumentMatchers.eq("chat-123"), textCaptor.capture(),
                org.mockito.ArgumentMatchers.eq("test-token"));
        assertThat(textCaptor.getValue())
                .startsWith("<b>⚠️ 관리자 알림</b>\n502 Bad Gateway")
                .contains("자 생략, 전체는 오류 로그)")
                .hasSizeLessThan(4_096);
    }

    @Test
    void notifyError_긴_메시지도_오류_로그에는_전체가_남는다() {
        String longMessage = "y".repeat(10_000);

        adapter.notifyError(new RuntimeException(longMessage));

        ArgumentCaptor<AppErrorRaisedEvent> captor = ArgumentCaptor.forClass(AppErrorRaisedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().message()).isEqualTo(longMessage);
    }

    @Test
    void notifyError_AppErrorRaisedEvent를_발행해_오류_로그_저장을_위임한다() {
        adapter.notifyError(new RuntimeException("Toss API 호출 실패"));

        ArgumentCaptor<AppErrorRaisedEvent> captor = ArgumentCaptor.forClass(AppErrorRaisedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().errorType()).isEqualTo("RuntimeException");
        assertThat(captor.getValue().message()).isEqualTo("Toss API 호출 실패");
        assertThat(captor.getValue().context()).containsEntry("caller", "TelegramAdapter");
    }

    @Test
    void 업무_모듈의_정보_요청은_본문을_그대로_보내고_오류로_남기지_않는다() {
        adapter.onAdminNotificationRequested(AdminNotificationRequestedEvent.info("투자금 부족: [내 &lt;계좌&gt;]"));

        verify(telegramHttpClient).sendMessage("chat-123", "투자금 부족: [내 &lt;계좌&gt;]", "test-token");
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void 업무_모듈의_오류_요청은_이스케이프해_보내고_오류_로그에_원문을_남긴다() {
        adapter.onAdminNotificationRequested(AdminNotificationRequestedEvent.error("배치 <오류>"));

        verify(telegramHttpClient).sendMessage("chat-123", "<b>⚠️ 관리자 알림</b>\n배치 &lt;오류&gt;", "test-token");
        ArgumentCaptor<AppErrorRaisedEvent> captor = ArgumentCaptor.forClass(AppErrorRaisedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().message()).isEqualTo("배치 <오류>");
        // 스택은 우리 코드 프레임만 — 저장 측 30줄 한도에서 알린 위치가 잘리지 않는다
        assertThat(captor.getValue().stackTrace().lines().skip(1)).isNotEmpty().allMatch(line -> line.startsWith("\tat com.kista."));
    }

    @Test
    void notifyError_리스너_예외에도_관리자_알림은_발송된다() {
        doThrow(new IllegalStateException("리스너 실패")).when(eventPublisher).publishEvent(any(AppErrorRaisedEvent.class));

        adapter.notifyError(new RuntimeException("Toss API 호출 실패"));

        verify(telegramHttpClient).sendMessage(eq("chat-123"), contains("Toss API 호출 실패"), eq("test-token"));
    }
}
