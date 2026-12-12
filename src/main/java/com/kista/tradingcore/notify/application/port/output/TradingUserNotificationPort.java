package com.kista.tradingcore.notify.application.port.output;

import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.StrategyCycleSeedType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.TradingReport;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;

import com.kista.tradingcore.account.application.event.ApiKeyExpiringEvent;
import com.kista.tradingcore.trading.application.event.DcaRoundSkippedEvent;
import com.kista.tradingcore.trading.application.event.PreOpenShortageWarningEvent;

import java.math.BigDecimal;

// root UserNotificationPort의 매매 관련 12개 메서드를 trading-core 소유로 재정의 — User 도메인 객체
// 대신 trading-core가 실제로 가진 TradingUserProfile을 받는다(실측: User는 root 전용, trading-core는
// 소유하지 않음). 구현체는 TradingUserNotificationAdapter.
public interface TradingUserNotificationPort {
    void notifyTradingReport(TradingUserProfile profile, String accountNickname, TradingReport report);
    void notifyCycleCompleted(TradingUserProfile profile, String accountNickname, StrategyType strategyType,
                               StrategyTicker ticker, StrategyCycleSeedType cycleSeedType);
    void notifyNewCycleStarted(TradingUserProfile profile, String accountNickname, StrategyType strategyType,
                               StrategyTicker ticker, BigDecimal initialDeposit);
    // 소액 시드로 새 사이클을 열 수 없어 전략이 자동 일시정지됨
    void notifyStrategyAutoPaused(TradingUserProfile profile, String accountNickname, StrategyType strategyType,
                                  StrategyTicker ticker, BigDecimal seed, BigDecimal price);
    // 사이클 종료 뒤 다음 사이클을 여는 중 오류가 나 전략이 자동 일시정지됨 — 재개가 새 사이클 시작을 다시 시도한다
    void notifyCycleRotationFailed(TradingUserProfile profile, String accountNickname, StrategyType strategyType,
                                   StrategyTicker ticker);
    // failedCount>0: 증권사 잔고·수량 부족 거절 건수(direction 방향), 0: 전략 원장 상한 거절(BUY)
    void notifyInsufficientBalance(TradingUserProfile profile, String accountNickname, StrategyType strategyType, StrategyTicker ticker,
                                   int failedCount, boolean partiallyPlaced, OrderDirection direction);
    void notifyError(TradingUserProfile profile, Exception e);
    void notifyBatchInterrupted(TradingUserProfile profile, String accountNickname);
    void notifyMarketOpen(TradingUserProfile profile);
    void notifyMarketClose(TradingUserProfile profile);
    // DCA 회차 미주문 사용자 알림
    void notifyDcaRoundSkipped(TradingUserProfile profile, DcaRoundSkippedEvent event);
    // API 키 만료 임박·당일 알림
    void notifyApiKeyExpiring(TradingUserProfile profile, ApiKeyExpiringEvent event);
    // 개장 배치 전 미리보기 판정으로 찾은 원장·계좌 예수금·보유 수량 부족 (계좌별 1건)
    void notifyPreOpenShortage(TradingUserProfile profile, PreOpenShortageWarningEvent event);
}
