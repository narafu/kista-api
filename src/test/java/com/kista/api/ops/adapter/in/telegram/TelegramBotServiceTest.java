package com.kista.api.ops.adapter.in.telegram;

import com.kista.shared.support.FixedClockTestConfig;
import com.kista.tradingcore.stats.application.service.PortfolioService;
import com.kista.tradingcore.stats.domain.model.PortfolioOrder;
import com.kista.tradingcore.stats.domain.model.PortfolioPosition;
import com.kista.tradingcore.trading.domain.model.CyclePositionHistoryEntry;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.shared.platform.telegram.TelegramProperties;
import com.kista.api.ops.application.service.AdminService;
import com.kista.api.user.application.service.UserService;
import com.kista.api.user.domain.model.User;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;

@ExtendWith(MockitoExtension.class)
class TelegramBotServiceTest {

    @Mock TelegramHttpClient telegramHttpClient;
    @Mock PortfolioService portfolioService;
    @Mock UserService userService;
    @Mock AdminService adminService;

    static final TelegramProperties PROPS = new TelegramProperties("admin-token", String.valueOf(12345L), "webhook-secret");

    TelegramBotService sut;
    static final long CHAT_ID = 12345L;
    static final UUID USER_ID = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        sut = new TelegramBotService(telegramHttpClient, PROPS, portfolioService, userService, adminService, FixedClockTestConfig.FIXED);
        // adminChatId로 userId 조회 — status/history 명령에서만 사용, 다른 테스트에서는 미호출
        lenient().when(userService.findUserIdByTelegramChatId(String.valueOf(CHAT_ID))).thenReturn(Optional.of(USER_ID));
    }

    // 포트폴리오 현황 입력 — 표시에 쓰는 필드(전략·종목·통화·보유·평단·예수금·종가)만 채운다
    private static PortfolioPosition position(StrategyType type, StrategyTicker ticker, Currency currency,
                                              BigDecimal holdings, BigDecimal avgPrice, BigDecimal deposit, BigDecimal closingPrice) {
        return new PortfolioPosition(new CyclePositionHistoryEntry(UUID.randomUUID(), UUID.randomUUID(), ticker, type,
                deposit, closingPrice, avgPrice, holdings, null), currency);
    }

    // 거래 내역 입력 — 표시에 쓰는 필드(거래일·종목·방향·유형·수량·가격·통화)만 채운다
    private static PortfolioOrder order(LocalDate tradeDate, StrategyTicker ticker, OrderDirection direction,
                                        OrderType orderType, BigDecimal quantity, BigDecimal price, Currency currency) {
        return new PortfolioOrder(anOrder()
                .id(null)
                .tradeDate(tradeDate)
                .ticker(ticker)
                .orderType(orderType)
                .direction(direction)
                .quantity(quantity)
                .price(price)
                .status(OrderStatus.FILLED)
                .build(), currency);
    }

    private TelegramUpdate update(String text) {
        return new TelegramUpdate(1L,
                new TelegramUpdate.Message(1L, new TelegramUpdate.Chat(CHAT_ID), text),
                null);
    }

    private TelegramUpdate callbackUpdate(String data) {
        return new TelegramUpdate(1L, null,
                new TelegramUpdate.CallbackQuery("cb-1", data,
                        new TelegramUpdate.Message(1L, new TelegramUpdate.Chat(CHAT_ID), null)));
    }

    @Test
    void help_command_returns_command_list() {
        sut.handle(update("/help"));
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        // 관리자 봇 토큰(PROPS.botToken())이 실제로 전달되는지까지 검증 — any()로만 받으면 토큰 누락/오전달을 못 잡는다
        verify(telegramHttpClient).sendMessage(eq(String.valueOf(CHAT_ID)), captor.capture(), eq("admin-token"));
        assertThat(captor.getValue()).contains("/status").contains("/history");
    }

    private String sentMessage() {
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(telegramHttpClient).sendMessage(any(), captor.capture(), any());
        return captor.getValue();
    }

    @Test
    void status는_전략별로_통화_표기해_출력한다() {
        when(portfolioService.getCurrent(any())).thenReturn(List.of(
                position(StrategyType.INFINITE, StrategyTicker.SOXL, Currency.USD,
                        BigDecimal.TEN, new BigDecimal("19.5000"), new BigDecimal("1000.00"), new BigDecimal("20.00")),
                position(StrategyType.DCA, StrategyTicker.BITO, Currency.KRW,
                        new BigDecimal("0.5"), new BigDecimal("2900.00"), BigDecimal.ZERO, new BigDecimal("3000.00"))));

        sut.handle(update("/status"));

        String msg = sentMessage();
        assertThat(msg).contains("<b>INFINITE SOXL</b>", "<b>DCA BITO</b>", "보유: 10", "보유: 0.5",
                "예수금: 1,000.00 USD", "평가액: 200.00 USD", "총자산: 1,200.00 USD",
                "평가액: 1,500원", "총자산: 1,500원")
                .doesNotContain("$")
                .contains("\n\n<b>DCA BITO</b>"); // 블록 사이 빈 줄
    }

    @Test
    void status는_종가가_없으면_평가액_0으로_출력한다() {
        when(portfolioService.getCurrent(any())).thenReturn(List.of(
                position(StrategyType.VR, StrategyTicker.TQQQ, Currency.USD,
                        BigDecimal.TEN, null, new BigDecimal("500.00"), null)));

        sut.handle(update("/status"));

        assertThat(sentMessage()).contains("평가액: 0.00 USD", "총자산: 500.00 USD");
    }

    @Test
    void status는_빈_목록이면_데이터_없음_문구를_출력한다() {
        when(portfolioService.getCurrent(any())).thenReturn(List.of());

        sut.handle(update("/status"));

        assertThat(sentMessage()).isEqualTo("포트폴리오 데이터가 없습니다.");
    }

    @Test
    void history_command_with_days_delegates_to_usecase() {
        when(portfolioService.getHistory(any(), any(), any())).thenReturn(List.of());

        sut.handle(update("/history 14"));

        verify(portfolioService).getHistory(
                eq(USER_ID), eq(LocalDate.now(FixedClockTestConfig.FIXED).minusDays(14)), eq(LocalDate.now(FixedClockTestConfig.FIXED)));
    }

    @Test
    void history는_전_종목을_통화_표기해_출력한다() {
        when(portfolioService.getHistory(any(), any(), any())).thenReturn(List.of(
                order(LocalDate.of(2026, 10, 16), StrategyTicker.TQQQ, OrderDirection.BUY,
                        OrderType.LOC, new BigDecimal("12"), new BigDecimal("22.5000"), Currency.USD),
                order(LocalDate.of(2026, 10, 16), StrategyTicker.BITO, OrderDirection.BUY,
                        OrderType.MOC, new BigDecimal("0.00500000"), new BigDecimal("3000.00"), Currency.KRW)));

        sut.handle(update("/history 14"));

        assertThat(sentMessage()).contains(
                "2026-10-16 TQQQ BUY LOC 12 @ 22.50 USD",
                "2026-10-16 BITO BUY MOC 0.005 @ 3,000원");
    }

    void run_command_returns_v2_info_immediately() {
        sut.handle(update("/run"));

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(telegramHttpClient).sendMessage(any(), captor.capture(), any());
        // V2에서는 확인 절차 없이 스케쥴러 안내 메시지 즉시 반환
        assertThat(captor.getValue()).contains("스케줄러");
    }

    @Test
    void unauthorized_chatId_is_ignored() {
        TelegramUpdate badUpdate = new TelegramUpdate(1L,
                new TelegramUpdate.Message(1L, new TelegramUpdate.Chat(99999L), "/help"),
                null);

        sut.handle(badUpdate);

        verifyNoInteractions(telegramHttpClient);
    }

    @Test
    void unknown_command_returns_help_hint() {
        sut.handle(update("/unknown"));

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(telegramHttpClient).sendMessage(any(), captor.capture(), any());
        assertThat(captor.getValue()).contains("/help");
    }

    @Test
    void approve_callback_delegates_to_telegram_approval_usecase() {
        sut.handle(callbackUpdate("approve:" + USER_ID));

        verify(adminService).approveUserByTelegram(String.valueOf(CHAT_ID), USER_ID);
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(telegramHttpClient).sendMessage(eq(String.valueOf(CHAT_ID)), captor.capture(), eq("admin-token"));
        assertThat(captor.getValue()).contains("승인 완료").contains(USER_ID.toString());
        verify(telegramHttpClient).answerCallbackQuery("cb-1", "admin-token");
    }

    @Test
    void reject_callback_delegates_to_telegram_approval_usecase() {
        sut.handle(callbackUpdate("reject:" + USER_ID));

        verify(adminService).rejectUserByTelegram(String.valueOf(CHAT_ID), USER_ID);
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(telegramHttpClient).sendMessage(eq(String.valueOf(CHAT_ID)), captor.capture(), eq("admin-token"));
        assertThat(captor.getValue()).contains("거절 완료").contains(USER_ID.toString());
        verify(telegramHttpClient).answerCallbackQuery("cb-1", "admin-token");
    }

    @Test
    void unknown_callback_action_is_ignored() {
        sut.handle(callbackUpdate("unknown:" + USER_ID));

        verifyNoInteractions(adminService);
        verify(telegramHttpClient, never()).sendMessage(any(), any(), any());
    }

    @Test
    void approve_callback_for_already_active_user_replies_without_throwing() {
        doThrow(new User.AlreadyActiveException())
                .when(adminService).approveUserByTelegram(String.valueOf(CHAT_ID), USER_ID);

        sut.handle(callbackUpdate("approve:" + USER_ID));

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(telegramHttpClient).sendMessage(eq(String.valueOf(CHAT_ID)), captor.capture(), eq("admin-token"));
        assertThat(captor.getValue()).contains("이미 승인된 사용자");
    }
}
