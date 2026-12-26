package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

// 무한매수 전량 인출로 끝난 사이클의 다음 사이클 — 인출 커밋 뒤에 마감 리포트 청산(CyclePositionPersistor)과 같은 규칙으로 연다.
// 진행 중 전략은 CycleRotationService.rotate(완료·새 사이클 알림, 자동 시작 꺼짐이면 PAUSED, 실패면 PAUSED와 사용자 알림),
// 정지 전략은 종료만 남기고 재개 때 StrategyService.reopenCycleIfEnded가 연다.
// 인출은 이미 커밋돼 있어 여기서 실패해도 인출 응답은 성공으로 두고 관리자에게 알린다 — 실패가 인출을 되돌리지 않게 인출 트랜잭션 밖에서 부른다
// package-private — application/service 패키지 전용
@Component
@RequiredArgsConstructor
@Slf4j
class FullWithdrawalCycleRestarter {

    private final StrategyStore strategyStore;                 // 커밋 뒤 전략 상태 재조회, 사용자 정보가 없을 때 PAUSED
    private final CyclePositionStore cyclePositionStore;       // 1주 가격 기준(최신 포지션 종가) — reopenCycleIfEnded와 같은 값
    private final TradingUserProfilePort tradingUserProfilePort; // rotate 알림 수신 설정
    private final CycleRotationService cycleRotationService;
    private final ApplicationEventPublisher eventPublisher;    // 새 사이클을 못 열었을 때 관리자 알림(TradingErrorEvent)

    void restart(TradingAccount account, StrategyCycle endedCycle) {
        // 인출 트랜잭션 밖에서 다시 읽는다 — 인출 중 정지·보관됐으면 그 상태를 따른다
        Strategy strategy = strategyStore.findByIdOrThrow(endedCycle.strategyId());
        if (!strategy.isActive()) {
            log.info("[strategyId={}] 무한매수 전량 인출 — 정지 전략이라 사이클 종료만 남긴다(재개 때 새 사이클)", strategy.id());
            return;
        }
        try {
            TradingUserProfile userProfile = tradingUserProfilePort.findByUserId(account.userId()).orElse(null);
            if (userProfile == null) {
                // 알림 대상이 없어 rotate를 부를 수 없다 — ACTIVE에 끝난 사이클만 남기지 않도록(좀비) 정지한다. 재개가 새 사이클을 연다
                strategyStore.updateStatusUnlessArchived(strategy.id(), StrategyStatus.PAUSED);
                log.error("[strategyId={}] 무한매수 전량 인출 — 사용자 정보가 없어 새 사이클 없이 정지", strategy.id());
                eventPublisher.publishEvent(new TradingErrorEvent(
                        "[무한매수 전량 인출] 사용자 정보가 없어 새 사이클 없이 정지 strategyId=" + strategy.id()));
                return;
            }
            BigDecimal price = cyclePositionStore.findLatestOneByStrategyId(strategy.id())
                    .map(CyclePosition::closingPrice)
                    .orElse(null);
            log.info("[strategyId={}] 무한매수 전량 인출 — 재시작 정책 실행: {}", strategy.id(), strategy.cycleRestart().label());
            cycleRotationService.rotate(strategy, endedCycle, account, userProfile, price, null);
        } catch (RuntimeException e) {
            // rotate 안의 실패는 rotate가 PAUSED·사용자 알림까지 마쳤다. 인출은 이미 반영됐으므로 응답은 성공으로 두고 관리자에게만 알린다
            log.error("[strategyId={}] 무한매수 전량 인출 뒤 새 사이클을 열지 못했습니다", strategy.id(), e);
            eventPublisher.publishEvent(new TradingErrorEvent(
                    "[무한매수 전량 인출] 새 사이클 열기 실패 strategyId=" + strategy.id() + ": " + e.getMessage()));
        }
    }
}
