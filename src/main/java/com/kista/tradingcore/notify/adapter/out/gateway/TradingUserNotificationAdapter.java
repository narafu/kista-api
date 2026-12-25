package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.shared.kernel.ApiKeyExpirySource;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.TradingReport;
import com.kista.shared.kernel.UserPushNotificationRequestedEvent;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import com.kista.tradingcore.account.application.event.ApiKeyExpiringEvent;
import com.kista.tradingcore.trading.application.event.DcaRoundSkippedEvent;
import com.kista.tradingcore.trading.application.event.PreOpenShortageWarningEvent;
import com.kista.shared.kernel.OrderDirection;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.stream.Collectors;

// Telegram은 직접 발송, FCM은 root에 인-프로세스 이벤트로 위임(fcm_device_tokens가 users FK라
// trading-core가 직접 조회할 수 없음). 메시지 문구는 root의 구 TelegramUserNotificationAdapter(삭제 전
// 커밋 26a1afa1) 원문을 byte-identical하게 유지 — User→TradingUserProfile 타입/접근자만 치환했다.
@Component
@RequiredArgsConstructor
class TradingUserNotificationAdapter {

    private final TelegramHttpClient telegramHttpClient;
    private final ApplicationEventPublisher eventPublisher; // FCM 발송을 root 리스너에 위임하는 인프로세스 이벤트 발행

    public void notifyTradingReport(TradingUserProfile profile, String accountNickname, TradingReport report) {
        String text = """
                <b>매매 결산[%s]</b> — %s\n\
                [%s] %s 매수: $%.2f | 매도: $%.2f""".formatted(
                report.date(), TelegramHttpClient.escapeHtml(accountNickname),
                report.strategyType().name(), report.ticker().name(),
                report.totalBoughtUsd(), report.totalSoldUsd());
        notify(profile, "매매 결산", text);
    }

    public void notifyCycleCompleted(TradingUserProfile profile, String accountNickname, StrategyType strategyType,
                                      StrategyTicker ticker, CycleRestartPolicy cycleRestart) {
        String text = """
                🔄 <b>사이클 종료</b> — %s\n\
                [%s] %s 사이클이 완료되었습니다.\n\
                다음 사이클 정책: %s""".formatted(
                TelegramHttpClient.escapeHtml(accountNickname), strategyType.name(), ticker.name(), cycleRestart.label());
        notify(profile, "사이클 종료", text);
    }

    public void notifyNewCycleStarted(TradingUserProfile profile, String accountNickname, StrategyType strategyType,
                                       StrategyTicker ticker, BigDecimal initialDeposit) {
        String text = """
                🚀 <b>새 사이클 시작</b> — %s\n\
                [%s] %s 사이클이 시작되었습니다.\n\
                투자금: $%.2f""".formatted(
                TelegramHttpClient.escapeHtml(accountNickname), strategyType.name(), ticker.name(), initialDeposit);
        notify(profile, "새 사이클 시작", text);
    }

    // 소액 시드로 새 사이클을 열 수 없어 전략이 자동 일시정지됨
    public void notifyStrategyAutoPaused(TradingUserProfile profile, String accountNickname, StrategyType strategyType,
                                         StrategyTicker ticker, BigDecimal seed, BigDecimal price) {
        String text = """
                ⏸️ <b>전략 자동 일시정지</b> — %s\n\
                [%s] %s 다음 사이클 투자금 $%.2f가 1주 가격 $%.2f보다 작아 새 사이클을 열지 않았습니다.\n\
                재개해도 매수할 수 없으니 전략을 삭제하고 충분한 투자금으로 다시 등록해 주세요.""".formatted(
                TelegramHttpClient.escapeHtml(accountNickname), strategyType.name(), ticker.name(), seed, price);
        notify(profile, "전략 자동 일시정지", text);
    }

    // 사이클 종료 뒤 다음 사이클을 여는 중 오류가 나 전략이 자동 일시정지됨 — 재개가 새 사이클 시작을 다시 시도한다
    public void notifyCycleRotationFailed(TradingUserProfile profile, String accountNickname, StrategyType strategyType,
                                          StrategyTicker ticker) {
        String text = """
                ⏸️ <b>전략 자동 일시정지</b> — %s\n\
                [%s] %s 사이클은 정상 종료됐지만 다음 사이클을 여는 중 오류가 나 전략을 일시정지했습니다.\n\
                재개하면 새 사이클 시작을 다시 시도합니다(남은 원장이 1주 가격보다 작으면 재개되지 않습니다).""".formatted(
                TelegramHttpClient.escapeHtml(accountNickname), strategyType.name(), ticker.name());
        notify(profile, "전략 자동 일시정지", text);
    }

    // failedCount>0: 증권사 잔고·수량 부족 거절 건수(direction 방향), 0: 전략 원장 상한 거절(BUY)
    public void notifyInsufficientBalance(TradingUserProfile profile, String accountNickname, StrategyType strategyType, StrategyTicker ticker,
                                          int failedCount, boolean partiallyPlaced, OrderDirection direction) {
        String account = TelegramHttpClient.escapeHtml(accountNickname);
        // SELL 거절은 판매 가능 수량 부족 — 예수금이 아니라 보유 수량 확인을 안내한다
        if (failedCount > 0 && direction == OrderDirection.SELL) {
            notify(profile, "보유 수량 부족", "⚠️ <b>증권사 판매 가능 수량 부족</b> — %s %s %s 매도 %d건 실패%s. 보유 수량 확인 바랍니다.".formatted(
                    account, ticker.name(), strategyType.name(), failedCount, partiallyPlaced ? " (일부 접수)" : ""));
            return;
        }
        // 증권사 거절(failedCount>0)과 전략 원장 상한 거절(0)은 원인·조치가 달라 문구를 나눈다
        String text = failedCount > 0
                ? "⚠️ <b>증권사 주문 가능 금액 부족</b> — %s %s %s 매수 %d건 실패%s. 예수금 확인 바랍니다.".formatted(
                        account, ticker.name(), strategyType.name(), failedCount, partiallyPlaced ? " (일부 접수)" : "")
                : "⚠️ <b>전략 원장 예수금 부족</b> — %s %s %s 오늘 매수 주문을 내지 않았습니다.".formatted(
                        account, ticker.name(), strategyType.name());
        notify(profile, "예수금 부족", text);
    }

    public void notifyError(TradingUserProfile profile, Exception e) {
        notify(profile, "매매 오류 발생", "⚠️ <b>매매 오류 발생</b>\n%s".formatted(TelegramHttpClient.escapeHtml(e.getMessage())));
    }

    public void notifyBatchInterrupted(TradingUserProfile profile, String accountNickname) {
        String text = """
                ⏸️ <b>매매 일시 중단</b> — %s\n\
                시스템 재배포로 오늘 매매가 일시 중단됐습니다. 잠시 후 자동 재시도되거나, 필요 시 관리자에게 문의해주세요.""".formatted(
                TelegramHttpClient.escapeHtml(accountNickname));
        notify(profile, "매매 일시 중단", text);
    }

    public void notifyMarketOpen(TradingUserProfile profile) {
        notify(profile, "장 개시", "🟢 미국 장이 열렸습니다.");
    }

    public void notifyMarketClose(TradingUserProfile profile) {
        notify(profile, "장 마감", "🔴 미국 장이 마감되었습니다.");
    }

    // DCA 회차 미주문 사용자 알림
    public void notifyDcaRoundSkipped(TradingUserProfile profile, DcaRoundSkippedEvent e) {
        String direction = e.direction() == null ? "" : e.direction().getLabel() + " ";
        String rule = e.ruleNumber() == null ? "" : " 규칙 " + e.ruleNumber();
        String text = """
                ⏭️ <b>DCA 미주문</b> — %s\n\
                %s %sDCA%s (%s)\n\
                사유: %s%s""".formatted(
                TelegramHttpClient.escapeHtml(e.accountNickname()), e.ticker().name(), direction, rule, e.tradeDate(), e.reason().getLabel(),
                e.detail() == null ? "" : " — " + TelegramHttpClient.escapeHtml(e.detail()));
        notify(profile, "DCA 미주문", text);
    }

    // API 키 만료 임박·당일 알림
    public void notifyApiKeyExpiring(TradingUserProfile profile, ApiKeyExpiringEvent e) {
        String nickname = TelegramHttpClient.escapeHtml(e.accountNickname());
        String label = e.broker().getLabel();
        String text;
        if (e.daysLeft() > 0) {
            text = "[%s] %s API 키가 %d일 후(%s) 만료됩니다.".formatted(nickname, label, e.daysLeft(), e.expiresOn());
        } else if (e.daysLeft() == 0) {
            text = "[%s] %s API 키가 오늘 만료됩니다. 키를 새로 발급해 교체해 주세요.".formatted(nickname, label);
        } else { // 만료 당일 점검을 걸러 뒤늦게 보내는 알림
            text = "[%s] %s API 키가 만료됐습니다(%s). 키를 새로 발급해 교체해 주세요.".formatted(nickname, label, e.expiresOn());
        }
        // 증권사가 만료일을 주지 않아 +1년으로 계산한 값이면 사용자가 고칠 수 있음을 안내
        if (e.broker().getApiKeyExpirySource() == ApiKeyExpirySource.ESTIMATED) {
            text += " 실제 만료일과 다르면 계좌 설정에서 고칠 수 있습니다.";
        }
        notify(profile, "API 키 만료", text);
    }

    public void notifyPreOpenShortage(TradingUserProfile profile, PreOpenShortageWarningEvent e) {
        // 줄마다 대상(계좌 단위면 "계좌", 전략이면 "종목 전략")과 미리보기 경고 문장 — 배치 부족 알림(notifyInsufficientBalance)과 같은 "종목 전략" 순서
        String lines = e.lines().stream()
                .map(line -> "• %s: %s".formatted(
                        line.accountWide() ? "계좌" : line.ticker().name() + " " + line.strategyType().name(),
                        TelegramHttpClient.escapeHtml(line.detail())))
                .collect(Collectors.joining("\n"));
        String text = """
                ⚠️ <b>개장 전 부족 경고</b> — %s\n\
                오늘 밤 개장 배치(거래일 %s) 주문을 미리 계산해 보니 부족합니다.\n\
                %s\n\
                개장 전에 예수금·보유 수량 확인 바랍니다.""".formatted(
                TelegramHttpClient.escapeHtml(e.accountNickname()), e.tradeDate(), lines);
        notify(profile, "개장 전 부족 경고", text);
    }

    // 계좌 닉네임(사용자 입력)·DCA 사유 상세("주문가능금액 < 1주 캡가" 등)는 parse_mode=HTML이라 이스케이프 — 미이스케이프 '<'·'&'는 텔레그램 400으로 알림 유실
    // 텔레그램 직접 발송 + FCM은 root PushNotificationRequestedListener(동기 이벤트)에 위임
    private void notify(TradingUserProfile profile, String title, String text) {
        sendIfLinked(profile, text);
        eventPublisher.publishEvent(new UserPushNotificationRequestedEvent(profile.userId(), title, toPlainText(text)));
    }

    // FCM은 HTML을 렌더링하지 않는다 — 텔레그램용 태그를 지우고 엔티티를 되돌린다(&amp;는 마지막에 — 이중 해제 방지)
    static String toPlainText(String html) {
        return html.replaceAll("<[^>]+>", "").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    private void sendIfLinked(TradingUserProfile profile, String text) {
        // 봇 연결 + 알림 채널에 텔레그램 포함일 때만 — 채널 NONE·FCM 사용자는 앱 푸시만 받는다
        if (!profile.telegramEnabled()) return;
        telegramHttpClient.sendMessage(profile.chatId(), text, profile.telegramBotToken());
    }
}
