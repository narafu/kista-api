package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.tradingcore.trading.application.event.SeedShortageEvent;
import com.kista.shared.kernel.AppErrorRaisedEvent;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.shared.platform.telegram.TelegramProperties;
import com.kista.shared.kernel.StrategyTicker;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.springframework.context.ApplicationEventPublisher;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@ExtendWith(MockitoExtension.class)
class TradingNotifyAdapterTest {

    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    RestClient restClient;

    TradingNotifyAdapter adapter;

    @Mock ApplicationEventPublisher eventPublisher; // AppErrorRaisedEvent 발행 대역

    static final TelegramProperties PROPS = new TelegramProperties("admin-token", "admin-chat");
    static final TelegramProperties EMPTY_PROPS = new TelegramProperties("", "admin-chat");

    @BeforeEach
    void setUp() {
        TelegramHttpClient httpClient = new TelegramHttpClient(restClient, "", PROPS, new SimpleMeterRegistry());
        adapter = new TradingNotifyAdapter(httpClient, PROPS, eventPublisher);
    }

    @Test
    void notifyMarketClosed_sendsCorrectUrl() {
        adapter.notifyMarketClosed();

        verify(restClient.post()).uri(contains("/botadmin-token/sendMessage"));
    }

    @Test
    void notifySeedShortage_사이클을_시작한_경우와_멈춘_경우를_구분한다() {
        TelegramHttpClient httpClient = mock(TelegramHttpClient.class);
        TradingNotifyAdapter seedAdapter = new TradingNotifyAdapter(httpClient, PROPS, eventPublisher);

        seedAdapter.notifySeedShortage(new SeedShortageEvent("내 <계좌>", StrategyTicker.SOXL, new BigDecimal("1234.5"), true));
        seedAdapter.notifySeedShortage(new SeedShortageEvent("내 <계좌>", StrategyTicker.SOXL, new BigDecimal("12.34"), false));

        verify(httpClient).sendMessage("admin-chat",
                "투자금 부족: [내 &lt;계좌&gt;] SOXL 다음 사이클 투자금 $1,234.50 — 최소 금액보다 적어 축소된 배수로 사이클을 시작했습니다.", "admin-token");
        verify(httpClient).sendMessage("admin-chat",
                "투자금 부족: [내 &lt;계좌&gt;] SOXL 다음 사이클 투자금 $12.34 — 1주도 살 수 없어 새 사이클을 열지 않고 전략을 일시정지했습니다.", "admin-token");
    }

    @Test
    @SuppressWarnings("unchecked")
    void notifyInfo_sendsRawMessage() {
        ArgumentCaptor<Object> bodyCaptor = ArgumentCaptor.forClass(Object.class);
        adapter.notifyInfo("경고 메시지");

        verify(restClient.post().uri(anyString())).body(bodyCaptor.capture());
        String text = ((Map<String, String>) bodyCaptor.getValue()).get("text");
        assertThat(text).isEqualTo("경고 메시지");
    }

    @Test
    void notifyError_withEmptyToken_skipsRestClientCall() {
        TelegramHttpClient httpClient = new TelegramHttpClient(restClient, "", PROPS, new SimpleMeterRegistry());
        TradingNotifyAdapter noTokenAdapter = new TradingNotifyAdapter(httpClient, EMPTY_PROPS, eventPublisher);

        noTokenAdapter.notifyError(new RuntimeException("실패"));

        verifyNoInteractions(restClient);
    }

    @Test
    void notifyError_긴_오류는_잘라_보내고_오류_로그에는_전체를_남긴다() {
        TelegramHttpClient httpClient = mock(TelegramHttpClient.class);
        String longMessage = "y".repeat(10_000);

        new TradingNotifyAdapter(httpClient, new TelegramProperties("tok", "chat"), eventPublisher)
                .notifyError(new RuntimeException(longMessage));

        verify(httpClient).sendMessage("chat", TelegramHttpClient.adminErrorText(longMessage), "tok");
        ArgumentCaptor<AppErrorRaisedEvent> captor = ArgumentCaptor.forClass(AppErrorRaisedEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().message()).isEqualTo(longMessage);
    }
}
