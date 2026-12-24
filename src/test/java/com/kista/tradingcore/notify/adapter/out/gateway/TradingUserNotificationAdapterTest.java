package com.kista.tradingcore.notify.adapter.out.gateway;

import org.springframework.context.ApplicationEventPublisher;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.DcaSkipReason;
import com.kista.shared.kernel.NotificationType;
import com.kista.shared.kernel.NotificationChannel;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.shared.platform.telegram.TelegramProperties;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.UserPushNotificationRequestedEvent;
import com.kista.tradingcore.account.application.event.ApiKeyExpiringEvent;
import com.kista.tradingcore.trading.application.event.DcaRoundSkippedEvent;
import com.kista.tradingcore.trading.application.event.PreOpenShortageWarningEvent;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.tradingcore.trading.domain.model.TradingReport;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.Answers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class TradingUserNotificationAdapterTest {

    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    RestClient restClient;
    @Mock
    ApplicationEventPublisher pushNotificationPublisher;

    TradingUserNotificationAdapter adapter;

    static final UUID USER_ID = UUID.randomUUID();
    static final TradingUserProfile LINKED_PROFILE =
            new TradingUserProfile(USER_ID, Map.of(), "bot-token", "chat-123");
    static final TradingUserProfile UNLINKED_PROFILE =
            new TradingUserProfile(USER_ID, Map.of(), null, null);

    @BeforeEach
    void setUp() {
        TelegramHttpClient httpClient = new TelegramHttpClient(restClient, "",
                new TelegramProperties("admin-token", "admin-chat"), new SimpleMeterRegistry());
        adapter = new TradingUserNotificationAdapter(httpClient, pushNotificationPublisher);
    }

    @Test
    void notifyMarketOpen_linkedProfile_sendsTelegramAndPublishesEvent() {
        adapter.notifyMarketOpen(LINKED_PROFILE);

        verify(restClient.post()).uri(contains("/bot" + "bot-token" + "/sendMessage"));
        verify(pushNotificationPublisher).publishEvent(new UserPushNotificationRequestedEvent(USER_ID, "장 개시", "🟢 미국 장이 열렸습니다."));
    }

    @Test
    void notifyMarketOpen_channelWithoutTelegram_skipsTelegramButStillPublishesEvent() {
        // 봇이 연결돼 있어도 알림 채널이 FCM이면 텔레그램은 보내지 않는다
        adapter.notifyMarketOpen(new TradingUserProfile(USER_ID, Map.of(), "bot-token", "chat-123", NotificationChannel.FCM));

        verifyNoInteractions(restClient);
        verify(pushNotificationPublisher).publishEvent(new UserPushNotificationRequestedEvent(USER_ID, "장 개시", "🟢 미국 장이 열렸습니다."));
    }

    @Test
    void notifyMarketClose_unlinkedProfile_skipsTelegramButStillPublishesEvent() {
        adapter.notifyMarketClose(UNLINKED_PROFILE);

        verifyNoInteractions(restClient);
        verify(pushNotificationPublisher).publishEvent(new UserPushNotificationRequestedEvent(USER_ID, "장 마감", "🔴 미국 장이 마감되었습니다."));
    }

    @Test
    @SuppressWarnings("unchecked")
    void notifyStrategyAutoPaused_sends_reason_and_action() {
        adapter.notifyStrategyAutoPaused(LINKED_PROFILE, "메인", StrategyType.INFINITE, StrategyTicker.SOXL,
                new java.math.BigDecimal("12.34"), new java.math.BigDecimal("60.00"), false);

        var captor = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(restClient.post().uri(anyString())).body(captor.capture());
        String text = ((Map<String, String>) captor.getValue()).get("text");
        assertThat(text).contains("전략 자동 일시정지").contains("메인").contains("SOXL")
                .contains("$12.34").contains("$60.00").contains("삭제");
    }

    @Test
    @SuppressWarnings("unchecked")
    void notifyCycleRotationFailed_sends_pause_and_resume_guide() {
        adapter.notifyCycleRotationFailed(LINKED_PROFILE, "메인", StrategyType.INFINITE, StrategyTicker.SOXL);

        var captor = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(restClient.post().uri(anyString())).body(captor.capture());
        String text = ((Map<String, String>) captor.getValue()).get("text");
        assertThat(text).contains("전략 자동 일시정지").contains("메인").contains("SOXL")
                .contains("오류").contains("재개하면 새 사이클 시작을 다시 시도");
    }

    @Test
    @SuppressWarnings("unchecked")
    void notifyInsufficientBalance_brokerRejection_bodyContainsFailedCountAndPartialNote() {
        adapter.notifyInsufficientBalance(LINKED_PROFILE, "내계좌", StrategyType.INFINITE, StrategyTicker.SOXL, 2, true, OrderDirection.BUY);

        var captor = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(restClient.post().uri(anyString())).body(captor.capture());
        String text = ((Map<String, String>) captor.getValue()).get("text");
        assertThat(text).contains("증권사 주문 가능 금액 부족").contains("내계좌").contains("무한매수법").contains("SOXL")
                .contains("매수 2건 실패 (일부 접수)").contains("예수금 확인 바랍니다.");
    }

    @Test
    @SuppressWarnings("unchecked")
    void notifyInsufficientBalance_sellRejection_bodyAsksToCheckHoldings() {
        adapter.notifyInsufficientBalance(LINKED_PROFILE, "내계좌", StrategyType.INFINITE, StrategyTicker.SOXL, 1, false, OrderDirection.SELL);

        var captor = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(restClient.post().uri(anyString())).body(captor.capture());
        String text = ((Map<String, String>) captor.getValue()).get("text");
        assertThat(text).contains("증권사 판매 가능 수량 부족").contains("내계좌").contains("SOXL")
                .contains("매도 1건 실패").contains("보유 수량 확인 바랍니다.");
    }

    @Test
    @SuppressWarnings("unchecked")
    void notifyInsufficientBalance_ledgerCap_bodyExplainsNoOrderToday() {
        adapter.notifyInsufficientBalance(LINKED_PROFILE, "내계좌", StrategyType.INFINITE, StrategyTicker.SOXL, 0, false, OrderDirection.BUY);

        var captor = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(restClient.post().uri(anyString())).body(captor.capture());
        String text = ((Map<String, String>) captor.getValue()).get("text");
        assertThat(text).contains("전략 원장 예수금 부족").contains("내계좌").contains("오늘 매수 주문을 내지 않았습니다.");
    }

    @Test
    @SuppressWarnings("unchecked")
    void notifyDcaRoundSkipped_bodyContainsReasonDirectionAndDetail() {
        var event = new com.kista.tradingcore.trading.application.event.DcaRoundSkippedEvent(
                UUID.randomUUID(), "내계좌", StrategyTicker.UPRO,
                2, com.kista.shared.kernel.OrderDirection.SELL, java.time.LocalDate.of(2026, 10, 14),
                com.kista.shared.kernel.DcaSkipReason.NO_HOLDINGS, "판매가능수량 0주");

        adapter.notifyDcaRoundSkipped(LINKED_PROFILE, event);

        var captor = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(restClient.post().uri(anyString())).body(captor.capture());
        String text = ((Map<String, String>) captor.getValue()).get("text");
        assertThat(text).contains("DCA 미주문").contains("내계좌").contains("UPRO")
                .contains("2026-10-14").contains("보유 수량 없음").contains("판매가능수량 0주")
                .contains("매도 DCA 규칙 2"); // 방향·규칙 순번
    }

    @Test
    @SuppressWarnings("unchecked")
    void notifyDcaRoundSkipped_nicknameAndDetailWithHtmlChars_areEscaped() {
        // parse_mode=HTML — 미이스케이프 '<'·'&'는 텔레그램 400으로 알림 유실, 닉네임은 마크업 주입 경로
        var event = new com.kista.tradingcore.trading.application.event.DcaRoundSkippedEvent(
                UUID.randomUUID(), "<b>A&B</b>", StrategyTicker.UPRO,
                2, com.kista.shared.kernel.OrderDirection.BUY, java.time.LocalDate.of(2026, 10, 14),
                com.kista.shared.kernel.DcaSkipReason.INSUFFICIENT_BALANCE, "예수금 부족(주문가능금액 < 1주 캡가)");

        adapter.notifyDcaRoundSkipped(LINKED_PROFILE, event);

        var captor = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(restClient.post().uri(anyString())).body(captor.capture());
        String text = ((Map<String, String>) captor.getValue()).get("text");
        assertThat(text).contains("&lt;b&gt;A&amp;B&lt;/b&gt;").contains("주문가능금액 &lt; 1주 캡가")
                .doesNotContain("<b>A&B");
    }

    @Test
    @SuppressWarnings("unchecked")
    void notifyTradingReport_nicknameWithHtmlChars_isEscaped() {
        var report = new com.kista.tradingcore.trading.domain.model.TradingReport(java.time.LocalDate.of(2026, 10, 14),
                StrategyType.INFINITE, StrategyTicker.SOXL, java.math.BigDecimal.ONE, java.math.BigDecimal.ZERO);

        adapter.notifyTradingReport(LINKED_PROFILE, "<i>내계좌</i>", report);

        var captor = org.mockito.ArgumentCaptor.forClass(Object.class);
        verify(restClient.post().uri(anyString())).body(captor.capture());
        String text = ((Map<String, String>) captor.getValue()).get("text");
        assertThat(text).contains("&lt;i&gt;내계좌&lt;/i&gt;").doesNotContain("<i>");
        // FCM은 HTML을 렌더링하지 않아 태그를 지우고 엔티티를 되돌린 평문으로 위임한다
        verify(pushNotificationPublisher).publishEvent(new UserPushNotificationRequestedEvent(USER_ID, "매매 결산",
                "매매 결산[2026-10-14] — <i>내계좌</i>\nSOXL 무한매수법 매수: $1.00 | 매도: $0.00"));
    }

    @Test
    void notifyStrategyAutoPaused_시세를_못_받았으면_가격_없이_안내한다() {
        adapter.notifyStrategyAutoPaused(UNLINKED_PROFILE, "메인", StrategyType.INFINITE, StrategyTicker.SOXL, BigDecimal.ZERO, null, false);

        verify(pushNotificationPublisher).publishEvent(new UserPushNotificationRequestedEvent(USER_ID, "전략 자동 일시정지", """
                ⏸️ 전략 자동 일시정지 — 메인
                SOXL 무한매수법 다음 사이클 투자금 $0.00가 1주 가격보다 작아 새 사이클을 열지 않았습니다.
                재개해도 매수할 수 없으니 전략을 삭제하고 충분한 투자금으로 다시 등록해 주세요."""));
    }

    // 알림마다 속한 유형 — 새 알림을 어댑터에 추가하면 여기에도 한 줄 추가한다
    static Stream<Arguments> alerts() {
        var report = new TradingReport(LocalDate.of(2026, 10, 14), StrategyType.INFINITE, StrategyTicker.SOXL, BigDecimal.ONE, BigDecimal.ZERO);
        var skipped = new DcaRoundSkippedEvent(UUID.randomUUID(), "계좌", StrategyTicker.UPRO, 2, OrderDirection.BUY,
                LocalDate.of(2026, 10, 14), DcaSkipReason.NO_HOLDINGS, null);
        var expiring = new ApiKeyExpiringEvent(USER_ID, UUID.randomUUID(), "계좌", Broker.TOSS, LocalDate.of(2026, 10, 14), 7);
        var shortage = new PreOpenShortageWarningEvent(USER_ID, "계좌", LocalDate.of(2026, 10, 14), List.of());
        return Stream.of(
                alert("매매 결산", NotificationType.TRADING_ALERT, (a, p) -> a.notifyTradingReport(p, "계좌", report)),
                alert("사이클 종료", NotificationType.CYCLE_ALERT, (a, p) -> a.notifyCycleCompleted(p, "계좌", StrategyType.INFINITE, StrategyTicker.SOXL, CycleRestartPolicy.STOP, false)),
                alert("새 사이클 시작", NotificationType.CYCLE_ALERT, (a, p) -> a.notifyNewCycleStarted(p, "계좌", StrategyType.INFINITE, StrategyTicker.SOXL, BigDecimal.TEN)),
                alert("DCA 미주문", NotificationType.CYCLE_ALERT, (a, p) -> a.notifyDcaRoundSkipped(p, skipped)),
                alert("시드 부족 자동 일시정지", NotificationType.PROBLEM_ALERT, (a, p) -> a.notifyStrategyAutoPaused(p, "계좌", StrategyType.INFINITE, StrategyTicker.SOXL, BigDecimal.ONE, BigDecimal.TEN, false)),
                alert("사이클 전환 실패", NotificationType.PROBLEM_ALERT, (a, p) -> a.notifyCycleRotationFailed(p, "계좌", StrategyType.INFINITE, StrategyTicker.SOXL)),
                alert("예수금 부족", NotificationType.PROBLEM_ALERT, (a, p) -> a.notifyInsufficientBalance(p, "계좌", StrategyType.INFINITE, StrategyTicker.SOXL, 1, false, OrderDirection.BUY)),
                alert("보유 수량 부족", NotificationType.PROBLEM_ALERT, (a, p) -> a.notifyInsufficientBalance(p, "계좌", StrategyType.INFINITE, StrategyTicker.SOXL, 1, false, OrderDirection.SELL)),
                alert("매매 오류", NotificationType.PROBLEM_ALERT, (a, p) -> a.notifyProblem(p, "매매 오류 발생", "오류")),
                alert("개장 전 부족 경고", NotificationType.PROBLEM_ALERT, (a, p) -> a.notifyPreOpenShortage(p, shortage)),
                alert("API 키 만료", NotificationType.API_KEY_ALERT, (a, p) -> a.notifyApiKeyExpiring(p, expiring)),
                alert("장 개시", NotificationType.MARKET_ALERT, TradingUserNotificationAdapter::notifyMarketOpen),
                alert("장 마감", NotificationType.MARKET_ALERT, TradingUserNotificationAdapter::notifyMarketClose));
    }

    private static Arguments alert(String name, NotificationType type, BiConsumer<TradingUserNotificationAdapter, TradingUserProfile> send) {
        return Arguments.of(name, type, send);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("alerts")
    void 자기_유형을_껐을_때만_텔레그램과_푸시가_함께_멈춘다(String name, NotificationType own,
                                             BiConsumer<TradingUserNotificationAdapter, TradingUserProfile> send) {
        for (NotificationType off : NotificationType.values()) {
            TelegramHttpClient telegram = mock(TelegramHttpClient.class);
            ApplicationEventPublisher push = mock(ApplicationEventPublisher.class);

            send.accept(new TradingUserNotificationAdapter(telegram, push),
                    new TradingUserProfile(USER_ID, Map.of(off, false), "bot-token", "chat-123"));

            int expected = off == own ? 0 : 1;
            verify(telegram, times(expected)).sendMessage(any(), any(), any());
            verify(push, times(expected)).publishEvent(any(UserPushNotificationRequestedEvent.class));
        }
    }
}
