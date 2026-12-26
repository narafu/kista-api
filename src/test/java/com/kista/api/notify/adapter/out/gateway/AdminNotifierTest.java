package com.kista.api.notify.adapter.out.gateway;

import com.kista.api.user.application.port.output.AdminNotificationSettingsPort;
import com.kista.api.user.domain.model.AdminNotificationSettings;
import com.kista.shared.kernel.AdminNotificationRequestedEvent;
import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.AppErrorRaisedEvent;
import com.kista.shared.kernel.NotificationChannel;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;
import java.util.UUID;

import static com.kista.shared.platform.telegram.TelegramHttpClient.Target.ADMIN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

// HTTP 전송 상세(URL·빈 토큰 가드·오류 삼킴)는 platform TelegramHttpClientTest가 검증 — 여기선 받는 사람·수단·본문만 본다
@ExtendWith(MockitoExtension.class)
class AdminNotifierTest {

    private static final String PUSH_TITLE = "KISTA 관리자 알림";

    @Mock AdminNotificationSettingsPort settingsPort;
    @Mock TelegramHttpClient telegramHttpClient;
    @Mock FcmAdapter fcmAdapter;
    @Mock ApplicationEventPublisher eventPublisher;

    private final AdminNotificationSettings telegramAdmin = admin("telegram", NotificationChannel.TELEGRAM);
    private final AdminNotificationSettings pushAdmin = admin("push", NotificationChannel.FCM);
    private final AdminNotificationSettings allAdmin = admin("all", NotificationChannel.ALL);
    private final AdminNotificationSettings offAdmin = admin("off", NotificationChannel.NONE);

    AdminNotifier notifier;

    @BeforeEach
    void setUp() {
        notifier = new AdminNotifier(settingsPort, telegramHttpClient, fcmAdapter, eventPublisher);
        lenient().when(settingsPort.findActiveAdmins()).thenReturn(List.of(telegramAdmin));
    }

    // 봇 토큰 "<name>-token", 채팅 ID "<name>-chat"
    private static AdminNotificationSettings admin(String name, NotificationChannel channel) {
        return AdminNotificationSettings.defaultFor(UUID.randomUUID())
                .withTelegram(name + "-token", name + "-chat", name + "_bot").withChannel(channel);
    }

    @Test
    void 관리자마다_자기_봇과_푸시로_보낸다() {
        when(settingsPort.findActiveAdmins()).thenReturn(List.of(allAdmin, telegramAdmin, pushAdmin, offAdmin));

        notifier.notifyInfo(AdminNotificationType.SYSTEM, "<b>수집</b> 완료 &lt;1건&gt;");

        verify(telegramHttpClient).sendMessage(ADMIN, "all-chat", "<b>수집</b> 완료 &lt;1건&gt;", "all-token");
        verify(telegramHttpClient).sendMessage(ADMIN, "telegram-chat", "<b>수집</b> 완료 &lt;1건&gt;", "telegram-token");
        verify(fcmAdapter).send(allAdmin.userId(), PUSH_TITLE, "수집 완료 <1건>");
        verify(fcmAdapter).send(pushAdmin.userId(), PUSH_TITLE, "수집 완료 <1건>");
        verifyNoMoreInteractions(telegramHttpClient, fcmAdapter);
    }

    @Test
    void 꺼_둔_종류는_보내지_않는다() {
        when(settingsPort.findActiveAdmins()).thenReturn(List.of(telegramAdmin.withType(AdminNotificationType.SYSTEM, false)));

        notifier.notifyInfo(AdminNotificationType.SYSTEM, "완료");
        verifyNoInteractions(telegramHttpClient);

        notifier.notifyError(new RuntimeException("오류"));
        verify(telegramHttpClient).sendMessage(eq(ADMIN), eq("telegram-chat"), contains("오류"), eq("telegram-token"));
    }

    @Test
    void 한_관리자나_한_수단이_실패해도_나머지는_보낸다() {
        when(settingsPort.findActiveAdmins()).thenReturn(List.of(allAdmin, pushAdmin, telegramAdmin));
        doThrow(new RuntimeException("봇 차단")).when(telegramHttpClient).sendMessage(any(), eq("all-chat"), any(), any());
        doThrow(new RuntimeException("푸시 장애")).when(fcmAdapter).send(eq(pushAdmin.userId()), any(), any());

        assertThatCode(() -> notifier.notifyInfo(AdminNotificationType.SYSTEM, "완료")).doesNotThrowAnyException();

        verify(fcmAdapter).send(allAdmin.userId(), PUSH_TITLE, "완료");
        verify(telegramHttpClient).sendMessage(ADMIN, "telegram-chat", "완료", "telegram-token");
    }

    // DB가 멈췄을 때야말로 오류 알림이 필요하다
    @Test
    void 받는_사람_조회가_실패하면_마지막_목록으로_보낸다() {
        when(settingsPort.findActiveAdmins()).thenReturn(List.of(telegramAdmin)).thenThrow(new RuntimeException("DB down"));

        notifier.notifyInfo(AdminNotificationType.SYSTEM, "첫 알림");
        notifier.notifyInfo(AdminNotificationType.ERROR, "DB 장애");

        verify(telegramHttpClient).sendMessage(ADMIN, "telegram-chat", "DB 장애", "telegram-token");
    }

    // 푸시 기기도 DB에 있다 — 조회하면 커넥션 대기(20초)만큼 다음 관리자의 텔레그램과 발행한 매매 스레드가 멈춘다
    @Test
    void 받는_사람_조회가_실패하면_푸시는_시도하지_않는다() {
        when(settingsPort.findActiveAdmins()).thenReturn(List.of(allAdmin, pushAdmin, telegramAdmin));
        notifier.onReady();
        doThrow(new RuntimeException("DB down")).when(settingsPort).findActiveAdmins();

        notifier.notifyInfo(AdminNotificationType.ERROR, "DB 장애");

        verify(telegramHttpClient).sendMessage(ADMIN, "all-chat", "DB 장애", "all-token");
        verify(telegramHttpClient).sendMessage(ADMIN, "telegram-chat", "DB 장애", "telegram-token");
        verifyNoInteractions(fcmAdapter);
    }

    // 관리자 알림이 며칠씩 없는 프로세스(kista-web)도 첫 알림 전에 DB가 멈추면 보낼 곳을 알아야 한다
    @Test
    void 기동_때_읽어_둔_목록으로_첫_알림부터_보낸다() {
        notifier.onReady();
        doThrow(new RuntimeException("DB down")).when(settingsPort).findActiveAdmins();

        notifier.notifyInfo(AdminNotificationType.ERROR, "DB 장애");

        verify(telegramHttpClient).sendMessage(ADMIN, "telegram-chat", "DB 장애", "telegram-token");
    }

    @Test
    void 기동_때_조회가_실패해도_예외를_내지_않는다() {
        when(settingsPort.findActiveAdmins()).thenThrow(new RuntimeException("DB down"));

        assertThatCode(notifier::onReady).doesNotThrowAnyException();
    }

    @Test
    void 한_번도_조회하지_못했으면_보내지_않고_예외도_내지_않는다() {
        when(settingsPort.findActiveAdmins()).thenThrow(new RuntimeException("DB down"));

        assertThatCode(() -> notifier.notifyInfo(AdminNotificationType.ERROR, "DB 장애")).doesNotThrowAnyException();

        verifyNoInteractions(telegramHttpClient, fcmAdapter);
    }

    @Test
    void 모두_꺼도_오류_로그_이벤트는_발행한다() {
        when(settingsPort.findActiveAdmins()).thenReturn(List.of(offAdmin));

        notifier.notifyError(new RuntimeException("Toss API 호출 실패"));

        AppErrorRaisedEvent raised = raisedError();
        assertThat(raised.errorType()).isEqualTo("RuntimeException");
        assertThat(raised.message()).isEqualTo("Toss API 호출 실패");
        assertThat(raised.context()).containsEntry("caller", "AdminNotifier");
        verifyNoInteractions(telegramHttpClient, fcmAdapter);
    }

    // FCM 한도(4KB)를 넘으면 INVALID_ARGUMENT로 거절되고, FcmAdapter가 그 기기를 무효로 보고 지운다
    @Test
    void 긴_본문은_푸시_한도에_맞게_자른다() {
        when(settingsPort.findActiveAdmins()).thenReturn(List.of(pushAdmin));

        notifier.notifyInfo(AdminNotificationType.ERROR, "가".repeat(3_000));
        notifier.notifyInfo(AdminNotificationType.ERROR, "a" + "😀".repeat(1_500));

        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(fcmAdapter, org.mockito.Mockito.times(2)).send(eq(pushAdmin.userId()), eq(PUSH_TITLE), body.capture());
        assertThat(body.getAllValues()).allMatch(b -> b.length() <= 1_000 && b.endsWith("…"));
        String emoji = body.getAllValues().get(1);
        assertThat(Character.isLowSurrogate(emoji.charAt(emoji.length() - 2))).isTrue(); // 이모지 한가운데를 자르지 않는다
    }

    @Test
    void notifyError_긴_오류_본문은_앞부분만_보내_텔레그램_한도를_넘지_않는다() {
        String body = "<html>" + "x".repeat(10_000) + "</html>";

        notifier.notifyError(new RuntimeException("502 Bad Gateway: \"" + body + "\""));

        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(telegramHttpClient).sendMessage(eq(ADMIN), eq("telegram-chat"), text.capture(), eq("telegram-token"));
        assertThat(text.getValue())
                .startsWith("<b>⚠️ 관리자 알림</b>\n502 Bad Gateway")
                .contains("자 생략, 전체는 오류 로그)")
                .hasSizeLessThan(4_096);
    }

    @Test
    void notifyError_긴_메시지도_오류_로그에는_전체가_남는다() {
        String longMessage = "y".repeat(10_000);

        notifier.notifyError(new RuntimeException(longMessage));

        assertThat(raisedError().message()).isEqualTo(longMessage);
    }

    @Test
    void 업무_모듈의_정보_요청은_본문을_그대로_보내고_오류로_남기지_않는다() {
        notifier.onAdminNotificationRequested(AdminNotificationRequestedEvent.info(AdminNotificationType.ERROR, "투자금 부족: [내 &lt;계좌&gt;]"));

        verify(telegramHttpClient).sendMessage(ADMIN, "telegram-chat", "투자금 부족: [내 &lt;계좌&gt;]", "telegram-token");
        verifyNoInteractions(eventPublisher);
    }

    @Test
    void 업무_모듈의_정보_요청도_종류를_가린다() {
        when(settingsPort.findActiveAdmins()).thenReturn(List.of(telegramAdmin.withType(AdminNotificationType.SYSTEM, false)));

        notifier.onAdminNotificationRequested(AdminNotificationRequestedEvent.info(AdminNotificationType.SYSTEM, "휴장"));

        verify(telegramHttpClient, never()).sendMessage(any(), any(), any(), any());
    }

    @Test
    void 업무_모듈의_오류_요청은_이스케이프해_보내고_오류_로그에_원문을_남긴다() {
        notifier.onAdminNotificationRequested(AdminNotificationRequestedEvent.error("배치 <오류>"));

        verify(telegramHttpClient).sendMessage(ADMIN, "telegram-chat", "<b>⚠️ 관리자 알림</b>\n배치 &lt;오류&gt;", "telegram-token");
        AppErrorRaisedEvent raised = raisedError();
        assertThat(raised.message()).isEqualTo("배치 <오류>");
        // 스택은 우리 코드 프레임만 — 저장 측 30줄 한도에서 알린 위치가 잘리지 않는다
        assertThat(raised.stackTrace().lines().skip(1)).isNotEmpty().allMatch(line -> line.startsWith("\tat com.kista."));
    }

    @Test
    void notifyError_리스너_예외에도_관리자_알림은_발송된다() {
        doThrow(new IllegalStateException("리스너 실패")).when(eventPublisher).publishEvent(any(AppErrorRaisedEvent.class));

        notifier.notifyError(new RuntimeException("Toss API 호출 실패"));

        verify(telegramHttpClient).sendMessage(eq(ADMIN), eq("telegram-chat"), contains("Toss API 호출 실패"), eq("telegram-token"));
    }

    private AppErrorRaisedEvent raisedError() {
        ArgumentCaptor<AppErrorRaisedEvent> captor = ArgumentCaptor.forClass(AppErrorRaisedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        return captor.getValue();
    }
}
