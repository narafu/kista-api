package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.shared.platform.telegram.TelegramProperties;
import com.kista.shared.kernel.AppErrorRaisedEvent;
import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.trading.application.event.SeedShortageEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

// 관리자 텔레그램 알림 — root TelegramAdapter(admin bot)와 동일 문구를 재사용한다.
// TelegramProperties는 root와 같은 TELEGRAM_BOT_TOKEN/TELEGRAM_CHAT_ID 환경변수를 읽는다(의도된 공유).
@Slf4j
@Component
@RequiredArgsConstructor
class TradingNotifyAdapter {

    private final TelegramHttpClient telegramHttpClient;
    private final TelegramProperties props; // 관리자 봇 설정 — botToken()/chatId()
    private final ApplicationEventPublisher eventPublisher; // 오류 보고 이벤트 발행 — root app_error_logs 저장 경로

    // root TelegramAdapter.notifyError와 동일하게 AppErrorRaisedEvent를 발행 — 같은 애플리케이션의 ops AppErrorRaisedListener가 저장한다

    public void notifyError(Exception e) {
        // 보고 이벤트 발행 실패(리스너 예외 등)가 관리자 텔레그램 알림 자체를 막지 않도록 격리
        try {
            eventPublisher.publishEvent(AppErrorRaisedEvent.of(e, TradingNotifyAdapter.class.getSimpleName()));
        } catch (Exception publishEx) {
            log.warn("오류 보고 이벤트 발행 실패: {}", publishEx.getMessage());
        }
        send(TelegramHttpClient.adminErrorText(e.getMessage()));
    }

    public void notifyInfo(String message) {
        send(message);
    }

    public void notifySeedShortage(SeedShortageEvent e) {
        send(TelegramHttpClient.html("투자금 부족: [%s] %s 다음 사이클 투자금 %s — %s", e.accountNickname(), e.ticker().name(), Currency.USD.display(e.seed()),
                e.started() ? "최소 금액보다 적어 축소된 배수로 사이클을 시작했습니다." : "1주도 살 수 없어 새 사이클을 열지 않고 전략을 일시정지했습니다."));
    }

    public void notifyMarketClosed() {
        send("오늘은 휴장일입니다. 매매를 건너뜁니다.");
    }

    // 관리자 봇 채팅방으로 단순 메시지 전송
    private void send(String text) {
        telegramHttpClient.sendMessage(props.chatId(), text, props.botToken());
    }
}
