package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.domain.model.CancelResult;
import com.kista.tradingcore.trading.domain.model.NextOrdersPreview;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.calendar.domain.model.DstInfo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

// 매매 관련 서비스 4개를 TradingExecutionFacade 단일 진입점으로 위임하는 Facade
// 트랜잭션 경계는 각 서비스(TradingService/OrderCancelService/TradingPreviewService/PreOpenShortageWarningService)에 있으므로 이 클래스에 @Transactional 금지
@Service
@RequiredArgsConstructor
public class TradingExecutionFacade {

    private final TradingService tradingService;
    private final OrderCancelService orderCancelService;
    private final TradingPreviewService tradingPreviewService;
    private final PreOpenShortageWarningService preOpenShortageWarningService;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // 개장 스케쥴러 — 전략 order 생성 + INFINITE 지정가 매도 선접수 + 예수금 부족 시 사용자 알람
    public void placeOpenOrders(List<BatchContext> contexts) throws InterruptedException {
        tradingService.placeOpenOrders(contexts);
    }

    // 개장 스케쥴러 수동 트리거 — 개장 대기 없이 즉시 실행
    public void placeOpenOrdersNow(List<BatchContext> contexts) throws InterruptedException {
        tradingService.placeOpenOrders(contexts, DstInfo.immediateOpen(ZonedDateTime.now(clock)));
    }

    // 마감 스케쥴러(예약·수동·재개) — CLOSE_PLACE: 계획·접수까지 즉시 실행, 리포트는 reportClose가 따로 한다
    public void executeBatchNow(List<BatchContext> contexts, LocalDate tradeDate) throws InterruptedException {
        tradingService.placeClose(contexts, tradeDate);
    }

    // 마감 스케쥴러 — CLOSE_REPORT: 접수 주문을 DB에서 재조립해 체결 리포트, 반환은 확정 종가가 없어 보류한 종목
    public Set<StrategyTicker> reportClose(List<BatchContext> contexts, LocalDate tradeDate,
                                           boolean notifyClose, boolean alertDeferred) throws InterruptedException {
        return tradingService.reportClose(contexts, tradeDate, notifyClose, alertDeferred);
    }

    // 전략 주문 전체 취소 (오늘 PLANNED + PLACED, best-effort)
    public CancelResult cancelByCycle(UUID strategyId, UUID requesterId) {
        return orderCancelService.cancelByCycle(strategyId, requesterId);
    }

    // 특정 주문 1건 취소
    public void cancelOrder(UUID orderId, UUID requesterId) {
        orderCancelService.cancelOrder(orderId, requesterId);
    }

    // 다음 주문 미리보기 (DB 저장 없음) — strategyId 기준
    public NextOrdersPreview preview(UUID strategyId, UUID requesterId) {
        return tradingPreviewService.preview(strategyId, requesterId);
    }

    // 계좌 내 전략 전체 다음 주문 미리보기 일괄 조회 (DB 저장 없음) — strategyId → preview 맵, 사이클 없는 전략은 생략
    public Map<UUID, NextOrdersPreview> previewBatch(UUID accountId, UUID requesterId) {
        return tradingPreviewService.previewBatch(accountId, requesterId);
    }

    // 개장 전 부족 경고 스케쥴러 — 미리보기와 같은 조회로 부족한 계좌에 알림만 보낸다(주문·원장 변경 없음). 반환은 경고 보낸 계좌 수
    public int warnPreOpenShortages(LocalDate tradeDate) {
        return preOpenShortageWarningService.warn(tradeDate);
    }
}
