package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.event.StrategyCapitalChangedEvent;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

// 무한매수 전량 인출로 끝난 사이클의 다음 사이클 — 인출 커밋 뒤에 마감 리포트 청산(CyclePositionPersistor)과 같은 재시작 정책으로 연다.
// 진행 중 전략은 CycleRotationService.openNext(자동 시작 꺼짐이면 PAUSED), 정지 전략은 종료만 남기고 재개 때 StrategyService.reopenCycleIfEnded가 연다.
// 끝난 사이클 행을 잠근 한 트랜잭션에서 상태를 다시 읽고 연다 — 재개가 먼저 열었으면 물러난다(겹쳐 열다 uq_strategy_cycle_open에 막혀 정상 전략을 정지하지 않게)
// 인출은 이미 커밋돼 있어 여기서 실패해도 인출 응답은 성공으로 두고 관리자에게 알린다
// 알림은 텔레그램 HTTP를 동기로 타므로 restart(계좌 락 안)는 이벤트를 모아 돌려주고, publish가 락 밖에서 보낸다
// package-private — application/service 패키지 전용
@Component
@RequiredArgsConstructor
@Slf4j
class FullWithdrawalCycleRestarter {

    private final StrategyStore strategyStore;                 // 잠금 뒤 전략 상태 재조회
    private final StrategyCycleStore strategyCycleStore;       // 끝난 사이클 잠금·최신 사이클 확인
    private final CyclePositionStore cyclePositionStore;       // 1주 가격 기준(최신 포지션 종가) — reopenCycleIfEnded와 같은 값
    private final CycleRotationService cycleRotationService;
    private final TransactionTemplate transactionTemplate;     // 잠금~새 사이클 생성 — 알림·실패 정지는 밖에서
    private final ApplicationEventPublisher eventPublisher;

    // 반환: 계좌 락을 푼 뒤 publish로 보낼 이벤트(순서대로)
    List<Object> restart(TradingAccount account, StrategyCycle endedCycle) {
        try {
            return transactionTemplate.execute(_ -> openNextIfStillEnded(account, endedCycle));
        } catch (RuntimeException e) {
            List<Object> events = new ArrayList<>();
            try {
                // 생성이 롤백된 뒤라 정지는 새 트랜잭션으로 남긴다
                events.addAll(transactionTemplate.execute(_ -> pauseIfStillEnded(account, endedCycle, e)));
            } catch (RuntimeException pauseFailure) {
                e.addSuppressed(pauseFailure); // 정지도 실패 — ACTIVE에 끝난 사이클은 BatchContextFactory가 보고한다
            }
            log.error("[strategyId={}] 무한매수 전량 인출 뒤 새 사이클을 열지 못했습니다", endedCycle.strategyId(), e);
            events.add(new TradingErrorEvent(
                    "[무한매수 전량 인출] 새 사이클 열기 실패 strategyId=" + endedCycle.strategyId() + ": " + e.getMessage()));
            return events;
        }
    }

    // 알림 발송 — 하나가 실패해도 나머지를 보낸다. 사이클 처리는 이미 끝나 있어 인출 응답을 바꾸지 않는다
    void publish(UUID strategyId, List<Object> events) {
        for (Object event : events) {
            try {
                eventPublisher.publishEvent(event);
            } catch (RuntimeException e) {
                log.error("[strategyId={}] 무한매수 전량 인출 알림 발송 실패(사이클 처리는 완료) — {}", strategyId, event, e);
            }
        }
    }

    private List<Object> openNextIfStillEnded(TradingAccount account, StrategyCycle endedCycle) {
        Strategy strategy = lockIfStillEnded(endedCycle).orElse(null);
        if (strategy == null) {
            log.info("[strategyId={}] 무한매수 전량 인출 — 정지·종료됐거나 재개가 이미 새 사이클을 열어 사이클 종료만 남긴다", endedCycle.strategyId());
            return List.of();
        }
        BigDecimal price = cyclePositionStore.findLatestOneByStrategyId(strategy.id())
                .map(CyclePosition::closingPrice)
                .orElse(null);
        log.info("[strategyId={}] 무한매수 전량 인출 — 재시작 정책 실행: {}", strategy.id(), strategy.cycleRestart().label());
        // 인출 커밋 때 비운 통계 캐시가 새 사이클이 열리기 전 값으로 다시 찼을 수 있다 — 이 트랜잭션 커밋 직후 한 번 더 비운다
        eventPublisher.publishEvent(new StrategyCapitalChangedEvent(account.userId()));
        List<Object> events = new ArrayList<>();
        events.add(cycleRotationService.completedEvent(account.userId(), strategy, account)); // 완료 알림은 새 사이클 알림보다 먼저
        events.addAll(cycleRotationService.openNext(account.userId(), strategy, endedCycle, account, price, null));
        return events;
    }

    // 새 사이클 실패 뒤 정지 — 그 사이 재개가 새 사이클을 열었거나 이미 멈춘 전략이면 건드리지 않는다
    private List<Object> pauseIfStillEnded(TradingAccount account, StrategyCycle endedCycle, RuntimeException cause) {
        Strategy strategy = lockIfStillEnded(endedCycle).orElse(null);
        if (strategy == null) return List.of();
        List<Object> events = new ArrayList<>();
        events.add(cycleRotationService.completedEvent(account.userId(), strategy, account));
        cycleRotationService.pauseAfterFailure(account.userId(), strategy, account, cause).ifPresent(events::add);
        return events;
    }

    // 끝난 사이클 행을 잠그고(재개 reopenCycleIfEnded와 직렬화) 다시 읽는다 — 진행 중 전략이고 그 사이클이 아직 최신일 때만 전략을 돌려준다
    private Optional<Strategy> lockIfStillEnded(StrategyCycle endedCycle) {
        strategyCycleStore.lockForUpdate(endedCycle.id());
        return strategyStore.findById(endedCycle.strategyId())
                .filter(Strategy::isActive)
                .filter(s -> strategyCycleStore.requireLatestByStrategyId(s.id()).id().equals(endedCycle.id()));
    }
}
