package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.tradingcore.support.TradingFixtures;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.DcaSkipReason;
import com.kista.shared.kernel.NotificationType;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.UserNotificationRequestedEvent;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.tradingcore.account.application.event.ApiKeyExpiringEvent;
import com.kista.tradingcore.trading.application.event.CycleCompletedEvent;
import com.kista.tradingcore.trading.application.event.CycleRotationFailedEvent;
import com.kista.tradingcore.trading.application.event.DcaRoundSkippedEvent;
import com.kista.tradingcore.trading.application.event.InsufficientBalanceEvent;
import com.kista.tradingcore.trading.application.event.MarketCloseEvent;
import com.kista.tradingcore.trading.application.event.MarketOpenEvent;
import com.kista.tradingcore.trading.application.event.NewCycleStartedEvent;
import com.kista.tradingcore.trading.application.event.PreOpenShortageWarningEvent;
import com.kista.tradingcore.trading.domain.model.OrderPreviewWarning;
import com.kista.tradingcore.trading.application.event.StrategyAutoPausedEvent;
import com.kista.tradingcore.trading.application.event.TradingProblemEvent;
import com.kista.tradingcore.trading.application.event.TradingReportReadyEvent;
import com.kista.tradingcore.trading.domain.model.TradingReport;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

// 특성화(characterization) 테스트 — 매매 이벤트마다 발송을 요청하는 유형·제목·본문을 고정한다.
// 문구가 어색해 보여도 여기서 고치지 않는다. 의도한 문구 변경일 때만 기대값이 바뀌어야 한다. 발송·수신 설정은 api.notify UserChannelNotifierTest가 본다.
class NotificationMessageSnapshotTest {

    static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final UUID ACCOUNT_ID = UUID.randomUUID();
    static final String NICK = "내 <계좌> & 1"; // HTML 이스케이프가 드러나는 닉네임

    final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    final TradingAlertNotifier alerts = new TradingAlertNotifier(publisher);
    final CycleLifecycleNotifier cycles = new CycleLifecycleNotifier(publisher);

    // 텔레그램 HTML 본문과 FCM 제목·평문 본문을 함께 단언한다
    private void assertSent(NotificationType type, String telegramHtml, String fcmTitle, String fcmBody) {
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(event.capture());
        assertThat(event.getValue()).isEqualTo(new UserNotificationRequestedEvent(USER_ID, type, fcmTitle, telegramHtml));
        assertThat(TelegramHttpClient.toPlainText(telegramHtml)).isEqualTo(fcmBody);
    }

    @Test
    @DisplayName("notifyTradingReport — 매매 결산")
    void notifyTradingReport() {
        new TradingReportNotifier(publisher, mock(RedisTradeEventPublisher.class), FixedClockTestConfig.FIXED).onTradingReportReady(new TradingReportReadyEvent(USER_ID, ACCOUNT_ID, UUID.randomUUID(), NICK, new TradingReport(LocalDate.of(2026, 11, 14),
                StrategyType.INFINITE, StrategyTicker.SOXL, new BigDecimal("1234.5"), new BigDecimal("0.1234")), List.of()));
        assertSent(NotificationType.TRADING_ALERT, """
                <b>매매 결산[2026-11-14]</b> — 내 &lt;계좌&gt; &amp; 1
                SOXL 무한매수법 매수: $1,234.50 | 매도: $0.12""", "매매 결산", """
                매매 결산[2026-11-14] — 내 <계좌> & 1
                SOXL 무한매수법 매수: $1,234.50 | 매도: $0.12""");
    }

    @Test
    @DisplayName("notifyCycleCompleted — 사이클 종료 (CycleCompletedEvent)")
    void notifyCycleCompleted() {
        cycles.onCycleCompleted(new CycleCompletedEvent(USER_ID, ACCOUNT_ID, NICK, StrategyType.VR, StrategyTicker.TQQQ, TradingFixtures.REINVEST_NONE, false));
        assertSent(NotificationType.CYCLE_ALERT, """
                🔄 <b>사이클 종료</b> — 내 &lt;계좌&gt; &amp; 1
                TQQQ 밸류리밸런싱 사이클이 완료되었습니다.
                다음 사이클 정책: 재투자 0%""", "사이클 종료", """
                🔄 사이클 종료 — 내 <계좌> & 1
                TQQQ 밸류리밸런싱 사이클이 완료되었습니다.
                다음 사이클 정책: 재투자 0%""");
    }

    @Test
    @DisplayName("notifyCycleCompleted — 관리자 수동 체결 보정으로 종료, 자동 시작이 켜져 있어도 정지 안내")
    void notifyCycleCompleted_manualCorrection() {
        cycles.onCycleCompleted(new CycleCompletedEvent(USER_ID, ACCOUNT_ID, NICK, StrategyType.INFINITE, StrategyTicker.SOXL, TradingFixtures.REINVEST_NONE, true));
        assertSent(NotificationType.CYCLE_ALERT, """
                🔄 <b>사이클 종료</b> — 내 &lt;계좌&gt; &amp; 1
                SOXL 무한매수법 사이클이 완료되었습니다.
                다음 사이클 정책: 재투자 0%
                관리자 체결 보정으로 종료되어 새 사이클을 열지 않았고, 전략은 일시정지 상태입니다. 재개하면 새 사이클을 시작합니다(다음 사이클 투자금이 1주 가격보다 작으면 재개되지 않습니다).""", "사이클 종료", """
                🔄 사이클 종료 — 내 <계좌> & 1
                SOXL 무한매수법 사이클이 완료되었습니다.
                다음 사이클 정책: 재투자 0%
                관리자 체결 보정으로 종료되어 새 사이클을 열지 않았고, 전략은 일시정지 상태입니다. 재개하면 새 사이클을 시작합니다(다음 사이클 투자금이 1주 가격보다 작으면 재개되지 않습니다).""");
    }

    @Test
    @DisplayName("notifyNewCycleStarted — 새 사이클 시작 (NewCycleStartedEvent)")
    void notifyNewCycleStarted() {
        cycles.onNewCycleStarted(new NewCycleStartedEvent(USER_ID, ACCOUNT_ID, NICK, StrategyType.INFINITE, StrategyTicker.SOXL, new BigDecimal("1234.5")));
        assertSent(NotificationType.CYCLE_ALERT, """
                🚀 <b>새 사이클 시작</b> — 내 &lt;계좌&gt; &amp; 1
                SOXL 무한매수법 사이클이 시작되었습니다.
                투자금: $1,234.50""", "새 사이클 시작", """
                🚀 새 사이클 시작 — 내 <계좌> & 1
                SOXL 무한매수법 사이클이 시작되었습니다.
                투자금: $1,234.50""");
    }

    @Test
    @DisplayName("notifyStrategyAutoPaused — 소액 시드 자동 일시정지 (StrategyAutoPausedEvent)")
    void notifyStrategyAutoPaused() {
        alerts.onStrategyAutoPaused(new StrategyAutoPausedEvent(USER_ID, ACCOUNT_ID, NICK, StrategyType.INFINITE, StrategyTicker.SOXL,
                new BigDecimal("12.5"), new BigDecimal("30.126"), false));
        assertSent(NotificationType.PROBLEM_ALERT, """
                ⏸️ <b>전략 자동 일시정지</b> — 내 &lt;계좌&gt; &amp; 1
                SOXL 무한매수법 다음 사이클 투자금 $12.50가 1주 가격 $30.13보다 작아 새 사이클을 열지 않았습니다.
                재개해도 매수할 수 없으니 전략을 삭제하고 충분한 투자금으로 다시 등록해 주세요.""", "전략 자동 일시정지", """
                ⏸️ 전략 자동 일시정지 — 내 <계좌> & 1
                SOXL 무한매수법 다음 사이클 투자금 $12.50가 1주 가격 $30.13보다 작아 새 사이클을 열지 않았습니다.
                재개해도 매수할 수 없으니 전략을 삭제하고 충분한 투자금으로 다시 등록해 주세요.""");
    }

    @Test
    @DisplayName("notifyStrategyAutoPaused — 재투자 비율 때문에 부족하면 삭제 대신 비율 올리기를 안내한다")
    void notifyStrategyAutoPaused_raisableByReinvest() {
        alerts.onStrategyAutoPaused(new StrategyAutoPausedEvent(USER_ID, ACCOUNT_ID, NICK, StrategyType.INFINITE, StrategyTicker.SOXL,
                new BigDecimal("1000"), new BigDecimal("1100"), true));
        assertSent(NotificationType.PROBLEM_ALERT, """
                ⏸️ <b>전략 자동 일시정지</b> — 내 &lt;계좌&gt; &amp; 1
                SOXL 무한매수법 다음 사이클 투자금 $1,000.00가 1주 가격 $1,100.00보다 작아 새 사이클을 열지 않았습니다.
                수익 재투자 비율을 충분히 올린 뒤 재개하면 새 사이클을 시작합니다.""", "전략 자동 일시정지", """
                ⏸️ 전략 자동 일시정지 — 내 <계좌> & 1
                SOXL 무한매수법 다음 사이클 투자금 $1,000.00가 1주 가격 $1,100.00보다 작아 새 사이클을 열지 않았습니다.
                수익 재투자 비율을 충분히 올린 뒤 재개하면 새 사이클을 시작합니다.""");
    }

    @Test
    @DisplayName("notifyCycleRotationFailed — 사이클 전환 오류 자동 일시정지 (CycleRotationFailedEvent)")
    void notifyCycleRotationFailed() {
        alerts.onCycleRotationFailed(new CycleRotationFailedEvent(USER_ID, ACCOUNT_ID, NICK, StrategyType.INFINITE, StrategyTicker.SOXL));
        // 다른 알림처럼 줄마다 나눠 이어 둘째·셋째 줄 앞에 공백이 없다
        assertSent(NotificationType.PROBLEM_ALERT, "⏸️ <b>전략 자동 일시정지</b> — 내 &lt;계좌&gt; &amp; 1\n"
                + "SOXL 무한매수법 사이클은 정상 종료됐지만 다음 사이클을 여는 중 오류가 나 전략을 일시정지했습니다.\n"
                + "재개하면 새 사이클 시작을 다시 시도합니다(다음 사이클 투자금이 1주 가격보다 작으면 재개되지 않습니다).",
                "전략 자동 일시정지",
                "⏸️ 전략 자동 일시정지 — 내 <계좌> & 1\n"
                + "SOXL 무한매수법 사이클은 정상 종료됐지만 다음 사이클을 여는 중 오류가 나 전략을 일시정지했습니다.\n"
                + "재개하면 새 사이클 시작을 다시 시도합니다(다음 사이클 투자금이 1주 가격보다 작으면 재개되지 않습니다).");
    }

    @Test
    @DisplayName("notifyInsufficientBalance — SELL 거절(판매 가능 수량 부족), 일부 접수")
    void notifyInsufficientBalanceSell() {
        alerts.onInsufficientBalance(new InsufficientBalanceEvent(USER_ID, ACCOUNT_ID, NICK, StrategyTicker.SOXL, StrategyType.INFINITE, 2, true, OrderDirection.SELL));
        assertSent(NotificationType.PROBLEM_ALERT, "⚠️ <b>증권사 판매 가능 수량 부족</b> — 내 &lt;계좌&gt; &amp; 1 SOXL 무한매수법 매도 2건 실패 (일부 접수). 보유 수량 확인 바랍니다.",
                "보유 수량 부족",
                "⚠️ 증권사 판매 가능 수량 부족 — 내 <계좌> & 1 SOXL 무한매수법 매도 2건 실패 (일부 접수). 보유 수량 확인 바랍니다.");
    }

    @Test
    @DisplayName("notifyInsufficientBalance — BUY 증권사 거절(주문 가능 금액 부족), 전부 실패")
    void notifyInsufficientBalanceBuyBroker() {
        alerts.onInsufficientBalance(new InsufficientBalanceEvent(USER_ID, ACCOUNT_ID, NICK, StrategyTicker.SOXL, StrategyType.INFINITE, 3, false, OrderDirection.BUY));
        assertSent(NotificationType.PROBLEM_ALERT, "⚠️ <b>증권사 주문 가능 금액 부족</b> — 내 &lt;계좌&gt; &amp; 1 SOXL 무한매수법 매수 3건 실패. 예수금 확인 바랍니다.",
                "예수금 부족",
                "⚠️ 증권사 주문 가능 금액 부족 — 내 <계좌> & 1 SOXL 무한매수법 매수 3건 실패. 예수금 확인 바랍니다.");
    }

    @Test
    @DisplayName("notifyInsufficientBalance — BUY 증권사 거절, 일부 접수")
    void notifyInsufficientBalanceBuyBrokerPartial() {
        alerts.onInsufficientBalance(new InsufficientBalanceEvent(USER_ID, ACCOUNT_ID, NICK, StrategyTicker.SOXL, StrategyType.INFINITE, 1, true, OrderDirection.BUY));
        assertSent(NotificationType.PROBLEM_ALERT, "⚠️ <b>증권사 주문 가능 금액 부족</b> — 내 &lt;계좌&gt; &amp; 1 SOXL 무한매수법 매수 1건 실패 (일부 접수). 예수금 확인 바랍니다.",
                "예수금 부족",
                "⚠️ 증권사 주문 가능 금액 부족 — 내 <계좌> & 1 SOXL 무한매수법 매수 1건 실패 (일부 접수). 예수금 확인 바랍니다.");
    }

    @Test
    @DisplayName("notifyInsufficientBalance — 전략 원장 상한 거절(failedCount=0)")
    void notifyInsufficientBalanceLedgerCap() {
        alerts.onInsufficientBalance(new InsufficientBalanceEvent(USER_ID, ACCOUNT_ID, NICK, StrategyTicker.SOXL, StrategyType.INFINITE, 0, false, OrderDirection.BUY));
        assertSent(NotificationType.PROBLEM_ALERT, "⚠️ <b>전략 원장 예수금 부족</b> — 내 &lt;계좌&gt; &amp; 1 SOXL 무한매수법 오늘 매수 주문을 내지 않았습니다.",
                "예수금 부족",
                "⚠️ 전략 원장 예수금 부족 — 내 <계좌> & 1 SOXL 무한매수법 오늘 매수 주문을 내지 않았습니다.");
    }

    @Test
    @DisplayName("TradingProblemEvent → TradingAlertNotifier → 매매 문제 사용자 템플릿")
    void tradingErrorEventToUserNotifyError() {
        alerts.onTradingProblem(new TradingProblemEvent(USER_ID, "매매 오류 발생", "주문 실패 <코드 & 1>"));

        assertSent(NotificationType.PROBLEM_ALERT, "⚠️ <b>매매 오류 발생</b>\n주문 실패 &lt;코드 &amp; 1&gt;", "매매 오류 발생",
                "⚠️ 매매 오류 발생\n주문 실패 <코드 & 1>");
    }

    @Test
    @DisplayName("notifyMarketOpen — 장 개시 (MarketOpenEvent)")
    void notifyMarketOpen() {
        alerts.onMarketOpen(new MarketOpenEvent(USER_ID));
        assertSent(NotificationType.MARKET_ALERT, "🟢 미국 장이 열렸습니다.", "장 개시", "🟢 미국 장이 열렸습니다.");
    }

    @Test
    @DisplayName("notifyMarketClose — 장 마감 (MarketCloseEvent)")
    void notifyMarketClose() {
        alerts.onMarketClose(new MarketCloseEvent(USER_ID));
        assertSent(NotificationType.MARKET_ALERT, "🔴 미국 장이 마감되었습니다.", "장 마감", "🔴 미국 장이 마감되었습니다.");
    }

    @Test
    @DisplayName("notifyPreOpenShortage — 개장 전 부족 경고 (계좌 줄 + 전략 줄)")
    void notifyPreOpenShortage() {
        alerts.onPreOpenShortageWarning(new PreOpenShortageWarningEvent(USER_ID, NICK, LocalDate.of(2026, 12, 15), List.of(
                new PreOpenShortageWarningEvent.Line(null, null, OrderPreviewWarning.Code.ACCOUNT_CASH_SHORTFALL,
                        "계좌 예수금 $100.00로는 매수 $250.00를 다 접수할 수 없습니다."),
                new PreOpenShortageWarningEvent.Line(StrategyType.VR, StrategyTicker.TQQQ, OrderPreviewWarning.Code.HOLDINGS_SHORTFALL,
                        "판매 가능 수량 3주로는 매도 5주를 다 접수할 수 없습니다."))));
        assertSent(NotificationType.PROBLEM_ALERT, """
                ⚠️ <b>개장 전 부족 경고</b> — 내 &lt;계좌&gt; &amp; 1
                오늘 밤 개장 배치(거래일 2026-12-15) 주문을 미리 계산해 보니 부족합니다.
                • 계좌: 계좌 예수금 $100.00로는 매수 $250.00를 다 접수할 수 없습니다.
                • TQQQ 밸류리밸런싱: 판매 가능 수량 3주로는 매도 5주를 다 접수할 수 없습니다.
                개장 전에 예수금·보유 수량 확인 바랍니다.""", "개장 전 부족 경고", """
                ⚠️ 개장 전 부족 경고 — 내 <계좌> & 1
                오늘 밤 개장 배치(거래일 2026-12-15) 주문을 미리 계산해 보니 부족합니다.
                • 계좌: 계좌 예수금 $100.00로는 매수 $250.00를 다 접수할 수 없습니다.
                • TQQQ 밸류리밸런싱: 판매 가능 수량 3주로는 매도 5주를 다 접수할 수 없습니다.
                개장 전에 예수금·보유 수량 확인 바랍니다.""");
    }

    @Test
    @DisplayName("notifyDcaRoundSkipped — DCA 미주문, 방향·규칙·상세 모두 있음")
    void notifyDcaRoundSkippedFull() {
        alerts.onDcaRoundSkipped(new DcaRoundSkippedEvent(USER_ID, NICK, StrategyTicker.UPRO, 2,
                OrderDirection.BUY, LocalDate.of(2026, 11, 14), DcaSkipReason.INSUFFICIENT_BALANCE, "주문가능금액 < 1주 캡가 & 기타"));
        assertSent(NotificationType.CYCLE_ALERT, """
                ⏭️ <b>DCA 미주문</b> — 내 &lt;계좌&gt; &amp; 1
                UPRO 매수 DCA 규칙 2 (2026-11-14)
                사유: 예수금 부족 — 주문가능금액 &lt; 1주 캡가 &amp; 기타""", "DCA 미주문", """
                ⏭️ DCA 미주문 — 내 <계좌> & 1
                UPRO 매수 DCA 규칙 2 (2026-11-14)
                사유: 예수금 부족 — 주문가능금액 < 1주 캡가 & 기타""");
    }

    @Test
    @DisplayName("notifyDcaRoundSkipped — DCA 미주문, 방향·규칙·상세 없음(삭제된 규칙)")
    void notifyDcaRoundSkippedMinimal() {
        alerts.onDcaRoundSkipped(new DcaRoundSkippedEvent(USER_ID, "계좌", StrategyTicker.UPRO, null,
                null, LocalDate.of(2026, 11, 14), DcaSkipReason.NO_HOLDINGS, null));
        assertSent(NotificationType.CYCLE_ALERT, """
                ⏭️ <b>DCA 미주문</b> — 계좌
                UPRO DCA (2026-11-14)
                사유: 보유 수량 없음""", "DCA 미주문", """
                ⏭️ DCA 미주문 — 계좌
                UPRO DCA (2026-11-14)
                사유: 보유 수량 없음""");
    }

    @Test
    @DisplayName("notifyApiKeyExpiring — N일 후 만료, +1년 만료일 브로커(Toss)는 수정 안내 추가")
    void notifyApiKeyExpiringDaysLeftEstimated() {
        new ApiKeyExpiryNotifier(publisher).onApiKeyExpiring(expiring(Broker.TOSS, 7));
        assertSent(NotificationType.API_KEY_ALERT, "[내 &lt;계좌&gt; &amp; 1] 토스증권 API 키가 7일 후(2026-11-30) 만료됩니다. 실제 만료일과 다르면 계좌 설정에서 고칠 수 있습니다.",
                "API 키 만료",
                "[내 <계좌> & 1] 토스증권 API 키가 7일 후(2026-11-30) 만료됩니다. 실제 만료일과 다르면 계좌 설정에서 고칠 수 있습니다.");
    }

    @Test
    @DisplayName("notifyApiKeyExpiring — 오늘 만료 + +1년 만료일 브로커(TOSS)")
    void notifyApiKeyExpiringTodayEstimated() {
        new ApiKeyExpiryNotifier(publisher).onApiKeyExpiring(expiring(Broker.TOSS, 0));
        assertSent(NotificationType.API_KEY_ALERT, "[내 &lt;계좌&gt; &amp; 1] 토스증권 API 키가 오늘 만료됩니다. 키를 새로 발급해 교체해 주세요. 실제 만료일과 다르면 계좌 설정에서 고칠 수 있습니다.",
                "API 키 만료",
                "[내 <계좌> & 1] 토스증권 API 키가 오늘 만료됩니다. 키를 새로 발급해 교체해 주세요. 실제 만료일과 다르면 계좌 설정에서 고칠 수 있습니다.");
    }

    @Test
    @DisplayName("StrategyAutoPausedEvent — 시세를 못 받았으면 가격 없이 안내한다")
    void strategyAutoPausedWithoutPrice() {
        alerts.onStrategyAutoPaused(new StrategyAutoPausedEvent(USER_ID, ACCOUNT_ID, "메인", StrategyType.INFINITE, StrategyTicker.SOXL, BigDecimal.ZERO, null, false));
        assertSent(NotificationType.PROBLEM_ALERT, """
                ⏸️ <b>전략 자동 일시정지</b> — 메인
                SOXL 무한매수법 다음 사이클 투자금 $0.00가 1주 가격보다 작아 새 사이클을 열지 않았습니다.
                재개해도 매수할 수 없으니 전략을 삭제하고 충분한 투자금으로 다시 등록해 주세요.""", "전략 자동 일시정지", """
                ⏸️ 전략 자동 일시정지 — 메인
                SOXL 무한매수법 다음 사이클 투자금 $0.00가 1주 가격보다 작아 새 사이클을 열지 않았습니다.
                재개해도 매수할 수 없으니 전략을 삭제하고 충분한 투자금으로 다시 등록해 주세요.""");
    }

    // 만료 당일 점검을 걸러 다음 날 보내는 알림
    @Test
    @DisplayName("ApiKeyExpiringEvent — 이미 만료됨")
    void apiKeyAlreadyExpired() {
        new ApiKeyExpiryNotifier(publisher).onApiKeyExpiring(expiring(Broker.MOCK, -1));
        org.mockito.ArgumentCaptor<Object> captor = org.mockito.ArgumentCaptor.forClass(Object.class);
        org.mockito.Mockito.verify(publisher).publishEvent(captor.capture());
        org.assertj.core.api.Assertions.assertThat(captor.getValue().toString()).contains("API 키가 만료됐습니다(");
    }

    @Test
    @DisplayName("ApiKeyExpiringEvent — 만료일을 추정하지 않는 브로커는 수정 안내가 없다")
    void apiKeyExpiringWithoutEditHint() {
        new ApiKeyExpiryNotifier(publisher).onApiKeyExpiring(expiring(Broker.MOCK, 7));
        assertSent(NotificationType.API_KEY_ALERT, "[내 &lt;계좌&gt; &amp; 1] 모의계좌 API 키가 7일 후(2026-11-30) 만료됩니다.",
                "API 키 만료", "[내 <계좌> & 1] 모의계좌 API 키가 7일 후(2026-11-30) 만료됩니다.");
    }

    private static ApiKeyExpiringEvent expiring(Broker broker, int daysLeft) {
        return new ApiKeyExpiringEvent(USER_ID, UUID.randomUUID(), NICK, broker, LocalDate.of(2026, 11, 30), daysLeft);
    }
}
