package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.shared.kernel.ApiKeyExpirySource;
import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.TradingReport;
import com.kista.shared.kernel.UserPushNotificationRequestedEvent;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import com.kista.tradingcore.account.application.event.ApiKeyExpiringEvent;
import com.kista.tradingcore.trading.application.event.DcaRoundSkippedEvent;
import com.kista.tradingcore.trading.application.event.PreOpenShortageWarningEvent;
import com.kista.shared.kernel.NotificationType;
import com.kista.shared.kernel.OrderDirection;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.stream.Collectors;

// Telegram은 직접 발송, FCM은 root에 인-프로세스 이벤트로 위임(fcm_device_tokens가 users FK라
// trading-core가 직접 조회할 수 없음). 문구는 TelegramHttpClient.html로 조립한다 —
// 계좌 별칭(사용자 입력)·사유 상세의 '<'·'&'를 이스케이프하지 않으면 텔레그램이 400으로 거절해 알림이 사라진다.
@Component
@RequiredArgsConstructor
class TradingUserNotificationAdapter {

    private final TelegramHttpClient telegramHttpClient;
    private final ApplicationEventPublisher eventPublisher; // FCM 발송을 root 리스너에 위임하는 인프로세스 이벤트 발행

    public void notifyTradingReport(TradingUserProfile profile, String accountNickname, TradingReport report) {
        String text = TelegramHttpClient.html("""
                <b>매매 결산[%s]</b> — %s\n\
                %s 매수: %s | 매도: %s""",
                report.date(), accountNickname, strategyName(report.ticker(), report.strategyType()),
                Currency.USD.display(report.totalBoughtUsd()), Currency.USD.display(report.totalSoldUsd()));
        notify(profile, NotificationType.TRADING_ALERT, "매매 결산", text);
    }

    // manualCorrection: 자동 시작 정책이어도 새 사이클을 열지 않고 전략이 정지돼 있어 재개 방법을 덧붙인다
    public void notifyCycleCompleted(TradingUserProfile profile, String accountNickname, StrategyType strategyType,
                                      StrategyTicker ticker, CycleRestartPolicy cycleRestart, boolean manualCorrection) {
        String text = TelegramHttpClient.html("""
                🔄 <b>사이클 종료</b> — %s\n\
                %s 사이클이 완료되었습니다.\n\
                다음 사이클 정책: %s%s""",
                accountNickname, strategyName(ticker, strategyType), cycleRestart.label(),
                manualCorrection ? "\n관리자 체결 보정으로 종료되어 새 사이클을 열지 않았고, 전략은 일시정지 상태입니다. 재개하면 새 사이클을 시작합니다(다음 사이클 투자금이 1주 가격보다 작으면 재개되지 않습니다)." : "");
        notify(profile, NotificationType.CYCLE_ALERT, "사이클 종료", text);
    }

    public void notifyNewCycleStarted(TradingUserProfile profile, String accountNickname, StrategyType strategyType,
                                       StrategyTicker ticker, BigDecimal initialDeposit) {
        String text = TelegramHttpClient.html("""
                🚀 <b>새 사이클 시작</b> — %s\n\
                %s 사이클이 시작되었습니다.\n\
                투자금: %s""",
                accountNickname, strategyName(ticker, strategyType), Currency.USD.display(initialDeposit));
        notify(profile, NotificationType.CYCLE_ALERT, "새 사이클 시작", text);
    }

    // 소액 시드로 새 사이클을 열 수 없어 전략이 자동 일시정지됨 — price는 시세를 못 받았으면 null
    public void notifyStrategyAutoPaused(TradingUserProfile profile, String accountNickname, StrategyType strategyType,
                                         StrategyTicker ticker, BigDecimal seed, @Nullable BigDecimal price, boolean raisableByReinvest) {
        String text = TelegramHttpClient.html("""
                ⏸️ <b>전략 자동 일시정지</b> — %s\n\
                %s 다음 사이클 투자금 %s가 %s보다 작아 새 사이클을 열지 않았습니다.\n\
                %s""",
                accountNickname, strategyName(ticker, strategyType), Currency.USD.display(seed),
                price == null ? "1주 가격" : "1주 가격 " + Currency.USD.display(price),
                raisableByReinvest ? "수익 재투자 비율을 충분히 올린 뒤 재개하면 새 사이클을 시작합니다."
                        : "재개해도 매수할 수 없으니 전략을 삭제하고 충분한 투자금으로 다시 등록해 주세요.");
        notify(profile, NotificationType.PROBLEM_ALERT, "전략 자동 일시정지", text);
    }

    // 사이클 종료 뒤 다음 사이클을 여는 중 오류가 나 전략이 자동 일시정지됨 — 재개가 새 사이클 시작을 다시 시도한다
    public void notifyCycleRotationFailed(TradingUserProfile profile, String accountNickname, StrategyType strategyType,
                                          StrategyTicker ticker) {
        String text = TelegramHttpClient.html("""
                ⏸️ <b>전략 자동 일시정지</b> — %s\n\
                %s 사이클은 정상 종료됐지만 다음 사이클을 여는 중 오류가 나 전략을 일시정지했습니다.\n\
                재개하면 새 사이클 시작을 다시 시도합니다(다음 사이클 투자금이 1주 가격보다 작으면 재개되지 않습니다).""",
                accountNickname, strategyName(ticker, strategyType));
        notify(profile, NotificationType.PROBLEM_ALERT, "전략 자동 일시정지", text);
    }

    // failedCount>0: 증권사 잔고·수량 부족 거절 건수(direction 방향), 0: 전략 원장 상한 거절(BUY)
    public void notifyInsufficientBalance(TradingUserProfile profile, String accountNickname, StrategyType strategyType, StrategyTicker ticker,
                                          int failedCount, boolean partiallyPlaced, OrderDirection direction) {
        String strategy = strategyName(ticker, strategyType);
        String partial = partiallyPlaced ? " (일부 접수)" : "";
        // SELL 거절은 판매 가능 수량 부족 — 예수금이 아니라 보유 수량 확인을 안내한다
        if (failedCount > 0 && direction == OrderDirection.SELL) {
            notify(profile, NotificationType.PROBLEM_ALERT, "보유 수량 부족", TelegramHttpClient.html(
                    "⚠️ <b>증권사 판매 가능 수량 부족</b> — %s %s 매도 %d건 실패%s. 보유 수량 확인 바랍니다.", accountNickname, strategy, failedCount, partial));
            return;
        }
        // 증권사 거절(failedCount>0)과 전략 원장 상한 거절(0)은 원인·조치가 달라 문구를 나눈다
        String text = failedCount > 0
                ? TelegramHttpClient.html("⚠️ <b>증권사 주문 가능 금액 부족</b> — %s %s 매수 %d건 실패%s. 예수금 확인 바랍니다.",
                        accountNickname, strategy, failedCount, partial)
                : TelegramHttpClient.html("⚠️ <b>전략 원장 예수금 부족</b> — %s %s 오늘 매수 주문을 내지 않았습니다.", accountNickname, strategy);
        notify(profile, NotificationType.PROBLEM_ALERT, "예수금 부족", text);
    }

    // 단계 실패·주문 건너뜀·사이클 전환 보류 — 제목과 본문은 발행처가 정한다
    public void notifyProblem(TradingUserProfile profile, String title, String message) {
        notify(profile, NotificationType.PROBLEM_ALERT, title, TelegramHttpClient.html("⚠️ <b>%s</b>\n%s", title, message));
    }

    public void notifyMarketOpen(TradingUserProfile profile) {
        notify(profile, NotificationType.MARKET_ALERT, "장 개시", "🟢 미국 장이 열렸습니다.");
    }

    public void notifyMarketClose(TradingUserProfile profile) {
        notify(profile, NotificationType.MARKET_ALERT, "장 마감", "🔴 미국 장이 마감되었습니다.");
    }

    // DCA 회차 미주문 사용자 알림
    public void notifyDcaRoundSkipped(TradingUserProfile profile, DcaRoundSkippedEvent e) {
        String direction = e.direction() == null ? "" : e.direction().getLabel() + " ";
        String rule = e.ruleNumber() == null ? "" : " 규칙 " + e.ruleNumber();
        String text = TelegramHttpClient.html("""
                ⏭️ <b>DCA 미주문</b> — %s\n\
                %s %sDCA%s (%s)\n\
                사유: %s%s""",
                e.accountNickname(), e.ticker().name(), direction, rule, e.tradeDate(), e.reason().getLabel(),
                e.detail() == null ? "" : " — " + e.detail());
        notify(profile, NotificationType.CYCLE_ALERT, "DCA 미주문", text);
    }

    // API 키 만료 임박·당일 알림
    public void notifyApiKeyExpiring(TradingUserProfile profile, ApiKeyExpiringEvent e) {
        String label = e.broker().getLabel();
        String text;
        if (e.daysLeft() > 0) {
            text = TelegramHttpClient.html("[%s] %s API 키가 %d일 후(%s) 만료됩니다.", e.accountNickname(), label, e.daysLeft(), e.expiresOn());
        } else if (e.daysLeft() == 0) {
            text = TelegramHttpClient.html("[%s] %s API 키가 오늘 만료됩니다. 키를 새로 발급해 교체해 주세요.", e.accountNickname(), label);
        } else { // 만료 당일 점검을 걸러 뒤늦게 보내는 알림
            text = TelegramHttpClient.html("[%s] %s API 키가 만료됐습니다(%s). 키를 새로 발급해 교체해 주세요.", e.accountNickname(), label, e.expiresOn());
        }
        // 증권사가 만료일을 주지 않아 +1년으로 계산한 값이면 사용자가 고칠 수 있음을 안내
        if (e.broker().getApiKeyExpirySource() == ApiKeyExpirySource.ESTIMATED) {
            text += " 실제 만료일과 다르면 계좌 설정에서 고칠 수 있습니다.";
        }
        notify(profile, NotificationType.API_KEY_ALERT, "API 키 만료", text);
    }

    public void notifyPreOpenShortage(TradingUserProfile profile, PreOpenShortageWarningEvent e) {
        // 줄마다 대상(계좌 단위면 "계좌", 전략이면 "종목 전략")과 미리보기 경고 문장 — 배치 부족 알림(notifyInsufficientBalance)과 같은 표기
        String lines = e.lines().stream()
                .map(line -> "• %s: %s".formatted(
                        line.accountWide() ? "계좌" : strategyName(line.ticker(), line.strategyType()), line.detail()))
                .collect(Collectors.joining("\n"));
        String text = TelegramHttpClient.html("""
                ⚠️ <b>개장 전 부족 경고</b> — %s\n\
                오늘 밤 개장 배치(거래일 %s) 주문을 미리 계산해 보니 부족합니다.\n\
                %s\n\
                개장 전에 예수금·보유 수량 확인 바랍니다.""",
                e.accountNickname(), e.tradeDate(), lines);
        notify(profile, NotificationType.PROBLEM_ALERT, "개장 전 부족 경고", text);
    }

    // 화면과 같은 표기 — "종목 전략 라벨"
    private static String strategyName(StrategyTicker ticker, StrategyType type) {
        return ticker.name() + " " + type.getDescription();
    }

    // 텔레그램 직접 발송 + FCM은 root PushNotificationRequestedListener(동기 이벤트)에 위임
    // 알림 유형 설정은 여기서만 확인한다 — 끄면 텔레그램·푸시가 함께 멈춘다
    private void notify(TradingUserProfile profile, NotificationType type, String title, String text) {
        if (!profile.isNotificationEnabled(type)) return;
        sendIfLinked(profile, text);
        eventPublisher.publishEvent(new UserPushNotificationRequestedEvent(profile.userId(), title, TelegramHttpClient.toPlainText(text)));
    }

    private void sendIfLinked(TradingUserProfile profile, String text) {
        // 봇 연결 + 알림 채널에 텔레그램 포함일 때만 — 채널 NONE·FCM 사용자는 앱 푸시만 받는다
        if (!profile.telegramEnabled()) return;
        telegramHttpClient.sendMessage(profile.chatId(), text, profile.telegramBotToken());
    }
}
