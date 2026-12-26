package com.kista.tradingcore.trading.adapter.out.notify;

import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.AdminNotificationRequestedEvent;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.NotificationType;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.UserNotificationRequestedEvent;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.tradingcore.trading.application.event.CycleCompletedEvent;
import com.kista.tradingcore.trading.application.event.CycleRotationFailedEvent;
import com.kista.tradingcore.trading.application.event.DcaRoundSkippedEvent;
import com.kista.tradingcore.trading.application.event.InsufficientBalanceEvent;
import com.kista.tradingcore.trading.application.event.MarketCloseEvent;
import com.kista.tradingcore.trading.application.event.MarketHolidayEvent;
import com.kista.tradingcore.trading.application.event.MarketOpenEvent;
import com.kista.tradingcore.trading.application.event.NewCycleStartedEvent;
import com.kista.tradingcore.trading.application.event.OrderCancelFailedEvent;
import com.kista.tradingcore.trading.application.event.PreOpenShortageWarningEvent;
import com.kista.tradingcore.trading.application.event.SeedShortageEvent;
import com.kista.tradingcore.trading.application.event.StrategyAutoPausedEvent;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.application.event.TradingProblemEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.UUID;
import java.util.stream.Collectors;

// trading이 발행하는 관리자/사용자 알림 이벤트 14종을 받아 문구를 정하고 발송을 요청한다(발송·수신 설정·채널은 api.notify).
// trading의 발행 지점은 대부분 트랜잭션 밖이다 — phase=AFTER_COMMIT을 단독으로 쓰면 활성 트랜잭션이 없을 때 이벤트가 그냥 버려지므로 phase 미지정 + fallbackExecution=true로 트랜잭션이
// 있으면 커밋 후, 없으면 즉시 동기 실행되게 한다.
// 문구는 TelegramHttpClient.html로 조립한다 — 계좌 별칭(사용자 입력)·사유 상세의 '<'·'&'를 이스케이프하지 않으면 텔레그램이 400으로 거절해 알림이 사라진다.
@Component
@RequiredArgsConstructor
class TradingAlertNotifier {

    private final ApplicationEventPublisher eventPublisher; // 발송 요청(api.notify가 받는다)

    // ── 관리자 ──

    @TransactionalEventListener(fallbackExecution = true)
    public void onTradingError(TradingErrorEvent event) {
        eventPublisher.publishEvent(AdminNotificationRequestedEvent.error(event.message()));
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onSeedShortage(SeedShortageEvent e) {
        eventPublisher.publishEvent(AdminNotificationRequestedEvent.info(AdminNotificationType.ERROR, TelegramHttpClient.html(
                "투자금 부족: [%s] %s 다음 사이클 투자금 %s — %s", e.accountNickname(), e.ticker().name(), Currency.USD.display(e.seed()),
                e.started() ? "최소 금액보다 적어 축소된 배수로 사이클을 시작했습니다." : "1주도 살 수 없어 새 사이클을 열지 않고 전략을 일시정지했습니다.")));
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onMarketHoliday(MarketHolidayEvent event) {
        eventPublisher.publishEvent(AdminNotificationRequestedEvent.info(AdminNotificationType.SYSTEM, "오늘은 휴장일입니다. 매매를 건너뜁니다."));
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onOrderCancelFailed(OrderCancelFailedEvent event) {
        eventPublisher.publishEvent(AdminNotificationRequestedEvent.error(
                "주문 취소 실패 " + event.failedCount() + "건 — strategyId=" + event.strategyId() + ": " + event.summary()));
    }

    // ── 사용자 ──

    // 단계 실패·주문 건너뜀·사이클 전환 보류 — 제목과 본문은 발행처가 정한다
    @TransactionalEventListener(fallbackExecution = true)
    public void onTradingProblem(TradingProblemEvent event) {
        notifyUser(event.userId(), NotificationType.PROBLEM_ALERT, event.title(),
                TelegramHttpClient.html("⚠️ <b>%s</b>\n%s", event.title(), event.message()));
    }

    // failedCount>0: 증권사 잔고·수량 부족 거절 건수(direction 방향), 0: 전략 원장 상한 거절(BUY)
    @TransactionalEventListener(fallbackExecution = true)
    public void onInsufficientBalance(InsufficientBalanceEvent e) {
        String strategy = strategyName(e.ticker(), e.strategyType());
        String partial = e.partiallyPlaced() ? " (일부 접수)" : "";
        // SELL 거절은 판매 가능 수량 부족 — 예수금이 아니라 보유 수량 확인을 안내한다
        if (e.failedCount() > 0 && e.direction() == OrderDirection.SELL) {
            notifyUser(e.userId(), NotificationType.PROBLEM_ALERT, "보유 수량 부족", TelegramHttpClient.html(
                    "⚠️ <b>증권사 판매 가능 수량 부족</b> — %s %s 매도 %d건 실패%s. 보유 수량 확인 바랍니다.",
                    e.accountNickname(), strategy, e.failedCount(), partial));
            return;
        }
        // 증권사 거절(failedCount>0)과 전략 원장 상한 거절(0)은 원인·조치가 달라 문구를 나눈다
        String text = e.failedCount() > 0
                ? TelegramHttpClient.html("⚠️ <b>증권사 주문 가능 금액 부족</b> — %s %s 매수 %d건 실패%s. 예수금 확인 바랍니다.",
                        e.accountNickname(), strategy, e.failedCount(), partial)
                : TelegramHttpClient.html("⚠️ <b>전략 매수 가능 금액 부족</b> — %s %s 오늘 매수 주문을 내지 않았습니다.", e.accountNickname(), strategy);
        notifyUser(e.userId(), NotificationType.PROBLEM_ALERT, "예수금 부족", text);
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onMarketOpen(MarketOpenEvent event) {
        notifyUser(event.userId(), NotificationType.MARKET_ALERT, "장 개시", "🟢 미국 장이 열렸습니다.");
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onMarketClose(MarketCloseEvent event) {
        notifyUser(event.userId(), NotificationType.MARKET_ALERT, "장 마감", "🔴 미국 장이 마감되었습니다.");
    }

    // 사이클 종료 — 발행처는 둘이고 한 종료 흐름에서 함께 발행되지 않는다: 배치(CycleRotationService.rotate(), 트랜잭션 밖)와 관리자 수동 체결 보정(ManualTradeCorrectionService, 커밋 뒤 실행)
    @TransactionalEventListener(fallbackExecution = true)
    public void onCycleCompleted(CycleCompletedEvent event) {
        // 수동 보정은 자동 시작 정책이어도 새 사이클을 열지 않고 전략이 정지돼 있어 재개 방법을 덧붙인다
        String text = TelegramHttpClient.html("""
                🔄 <b>사이클 종료</b> — %s\n\
                %s 사이클이 완료되었습니다.\n\
                다음 사이클 정책: %s%s""",
                event.accountNickname(), strategyName(event.ticker(), event.strategyType()), event.cycleRestart().label(),
                event.manualCorrection() ? "\n관리자 체결 보정으로 종료되어 새 사이클을 열지 않았고, 전략은 일시정지 상태입니다. 재개하면 새 사이클을 시작합니다(다음 사이클 투자금이 1주 가격보다 작으면 재개되지 않습니다)." : "");
        notifyUser(event.userId(), NotificationType.CYCLE_ALERT, "사이클 종료", text);
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onNewCycleStarted(NewCycleStartedEvent event) {
        String text = TelegramHttpClient.html("""
                🚀 <b>새 사이클 시작</b> — %s\n\
                %s 사이클이 시작되었습니다.\n\
                투자금: %s""",
                event.accountNickname(), strategyName(event.ticker(), event.strategyType()), Currency.USD.display(event.initialDeposit()));
        notifyUser(event.userId(), NotificationType.CYCLE_ALERT, "새 사이클 시작", text);
    }

    // DCA 회차 미주문
    @TransactionalEventListener(fallbackExecution = true)
    public void onDcaRoundSkipped(DcaRoundSkippedEvent e) {
        String direction = e.direction() == null ? "" : e.direction().getLabel() + " ";
        String rule = e.ruleNumber() == null ? "" : " 규칙 " + e.ruleNumber();
        notifyUser(e.userId(), NotificationType.CYCLE_ALERT, "DCA 미주문", TelegramHttpClient.html("""
                ⏭️ <b>DCA 미주문</b> — %s\n\
                %s %sDCA%s (%s)\n\
                사유: %s%s""",
                e.accountNickname(), e.ticker().name(), direction, rule, e.tradeDate(), e.reason().getLabel(),
                e.detail() == null ? "" : " — " + e.detail()));
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onPreOpenShortageWarning(PreOpenShortageWarningEvent e) {
        // 줄마다 대상(계좌 단위면 "계좌", 전략이면 "종목 전략")과 미리보기 경고 문장 — 배치 부족 알림(onInsufficientBalance)과 같은 표기
        String lines = e.lines().stream()
                .map(line -> "• %s: %s".formatted(
                        line.accountWide() ? "계좌" : strategyName(line.ticker(), line.strategyType()), line.detail()))
                .collect(Collectors.joining("\n"));
        notifyUser(e.userId(), NotificationType.PROBLEM_ALERT, "개장 전 부족 경고", TelegramHttpClient.html("""
                ⚠️ <b>개장 전 부족 경고</b> — %s\n\
                오늘 밤 개장 배치(거래일 %s) 주문을 미리 계산해 보니 부족합니다.\n\
                %s\n\
                개장 전에 예수금·보유 수량 확인 바랍니다.""",
                e.accountNickname(), e.tradeDate(), lines));
    }

    // 소액 시드로 새 사이클을 열 수 없어 전략이 자동 일시정지됨 — price는 시세를 못 받았으면 null
    @TransactionalEventListener(fallbackExecution = true)
    public void onStrategyAutoPaused(StrategyAutoPausedEvent e) {
        notifyUser(e.userId(), NotificationType.PROBLEM_ALERT, "전략 자동 일시정지", TelegramHttpClient.html("""
                ⏸️ <b>전략 자동 일시정지</b> — %s\n\
                %s 다음 사이클 투자금 %s가 %s보다 작아 새 사이클을 열지 않았습니다.\n\
                %s""",
                e.accountNickname(), strategyName(e.ticker(), e.strategyType()), Currency.USD.display(e.seed()),
                e.price() == null ? "1주 가격" : "1주 가격 " + Currency.USD.display(e.price()),
                e.raisableByReinvest() ? "수익 재투자 비율을 충분히 올린 뒤 재개하면 새 사이클을 시작합니다."
                        : "재개해도 매수할 수 없으니 전략을 삭제하고 충분한 투자금으로 다시 등록해 주세요."));
    }

    // 사이클 종료 뒤 다음 사이클을 여는 중 오류가 나 전략이 자동 일시정지됨 — 재개가 새 사이클 시작을 다시 시도한다
    @TransactionalEventListener(fallbackExecution = true)
    public void onCycleRotationFailed(CycleRotationFailedEvent e) {
        notifyUser(e.userId(), NotificationType.PROBLEM_ALERT, "전략 자동 일시정지", TelegramHttpClient.html("""
                ⏸️ <b>전략 자동 일시정지</b> — %s\n\
                %s 사이클은 정상 종료됐지만 다음 사이클을 여는 중 오류가 나 전략을 일시정지했습니다.\n\
                재개하면 새 사이클 시작을 다시 시도합니다(다음 사이클 투자금이 1주 가격보다 작으면 재개되지 않습니다).""",
                e.accountNickname(), strategyName(e.ticker(), e.strategyType())));
    }

    // 화면과 같은 표기 — "종목 전략 라벨". 같은 패키지의 다른 알림 리스너도 쓴다
    static String strategyName(StrategyTicker ticker, StrategyType type) {
        return ticker.name() + " " + type.getDescription();
    }

    private void notifyUser(UUID userId, NotificationType type, String title, String html) {
        eventPublisher.publishEvent(new UserNotificationRequestedEvent(userId, type, title, html));
    }
}
