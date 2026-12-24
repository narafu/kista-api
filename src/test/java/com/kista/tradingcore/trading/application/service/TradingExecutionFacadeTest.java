package com.kista.tradingcore.trading.application.service;

import static com.kista.shared.support.FixedClockTestConfig.FIXED;
import com.kista.tradingcore.trading.domain.model.CancelResult;
import com.kista.tradingcore.trading.domain.model.NextOrdersPreview;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.shared.kernel.StrategyTicker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// placeOpen/executeBatchNow/reportClose가 올바른
// TradingService 메서드에 위임되는지 검증 — 매핑이 뒤바뀌면 실매매 사고로 이어짐
@ExtendWith(MockitoExtension.class)
@DisplayName("TradingExecutionFacade 단위 테스트")
class TradingExecutionFacadeTest {

    @Mock
    private TradingService tradingService;
    @Mock
    private OrderCancelService orderCancelService;
    @Mock
    private TradingPreviewService tradingPreviewService;
    @Mock
    private PreOpenShortageWarningService preOpenShortageWarningService;

    private TradingExecutionFacade facade;

    @BeforeEach
    void setUp() {
        facade = new TradingExecutionFacade(tradingService, orderCancelService, tradingPreviewService, preOpenShortageWarningService);
    }

    @Test
    @DisplayName("placeOpen은 거래일과 함께 tradingService.placeOpen에 위임한다")
    void placeOpen_delegatesWithTradeDate() throws InterruptedException {
        List<BatchContext> contexts = List.of();
        LocalDate tradeDate = LocalDate.now(FIXED);

        facade.placeOpen(contexts, tradeDate);

        verify(tradingService).placeOpen(contexts, tradeDate);
        verify(tradingService, never()).placeClose(any(), any());
    }

    @Test
    @DisplayName("executeBatchNow는 tradingService.placeClose에 거래일과 함께 위임한다")
    void executeBatchNow_delegatesToPlaceClose() throws InterruptedException {
        List<BatchContext> contexts = List.of();
        LocalDate tradeDate = LocalDate.now(FIXED);

        facade.executeBatchNow(contexts, tradeDate);

        verify(tradingService).placeClose(contexts, tradeDate);
        verify(tradingService, never()).placeOpen(any(), any());
    }

    @Test
    @DisplayName("reportClose는 tradingService.reportClose에 위임하고 보류 종목을 그대로 돌려준다")
    void reportClose_delegatesAndReturnsDeferred() throws InterruptedException {
        List<BatchContext> contexts = List.of();
        LocalDate tradeDate = LocalDate.now(FIXED);
        Set<StrategyTicker> deferred = Set.of(StrategyTicker.TQQQ);
        when(tradingService.reportClose(contexts, tradeDate, true, false)).thenReturn(deferred);

        Set<StrategyTicker> result = facade.reportClose(contexts, tradeDate, true, false);

        assertThat(result).isSameAs(deferred);
    }

    @Test
    @DisplayName("cancelByCycle은 OrderCancelService.cancelByCycle에 위임한다")
    void cancelByCycle_delegates() {
        UUID strategyId = UUID.randomUUID();
        UUID requesterId = UUID.randomUUID();
        CancelResult cancelResult = new CancelResult(0, 0);
        when(orderCancelService.cancelByCycle(strategyId, requesterId)).thenReturn(cancelResult);

        CancelResult result = facade.cancelByCycle(strategyId, requesterId);

        assertThat(result).isSameAs(cancelResult);
        verify(orderCancelService).cancelByCycle(strategyId, requesterId);
    }

    @Test
    @DisplayName("cancelOrder는 OrderCancelService.cancelOrder에 위임한다")
    void cancelOrder_delegates() {
        UUID orderId = UUID.randomUUID();
        UUID requesterId = UUID.randomUUID();

        facade.cancelOrder(orderId, requesterId);

        verify(orderCancelService).cancelOrder(orderId, requesterId);
    }

    @Test
    @DisplayName("preview는 TradingPreviewService.preview에 위임한다")
    void preview_delegates() {
        UUID strategyId = UUID.randomUUID();
        UUID requesterId = UUID.randomUUID();
        NextOrdersPreview preview = new NextOrdersPreview(LocalDate.now(FIXED), null, List.of(), null, List.of(), BigDecimal.ZERO, null, 0, null, null, false);
        when(tradingPreviewService.preview(strategyId, requesterId)).thenReturn(preview);

        NextOrdersPreview result = facade.preview(strategyId, requesterId);

        assertThat(result).isSameAs(preview);
        verify(tradingPreviewService).preview(strategyId, requesterId);
    }

    @Test
    @DisplayName("previewBatch는 TradingPreviewService.previewBatch에 위임한다")
    void previewBatch_delegates() {
        UUID accountId = UUID.randomUUID();
        UUID requesterId = UUID.randomUUID();
        UUID strategyId = UUID.randomUUID();
        NextOrdersPreview preview = new NextOrdersPreview(LocalDate.now(FIXED), null, List.of(), null, List.of(), BigDecimal.ZERO, null, 0, null, null, false);
        Map<UUID, NextOrdersPreview> previews = Map.of(strategyId, preview);
        when(tradingPreviewService.previewBatch(accountId, requesterId)).thenReturn(previews);

        Map<UUID, NextOrdersPreview> result = facade.previewBatch(accountId, requesterId);

        assertThat(result).isSameAs(previews);
        verify(tradingPreviewService).previewBatch(accountId, requesterId);
    }

    @Test
    @DisplayName("warnPreOpenShortages는 개장 전 부족 경고 서비스에 거래일을 넘기고 주문 경로는 부르지 않는다")
    void warnPreOpenShortages_delegatesWithoutOrders() throws InterruptedException {
        LocalDate tradeDate = LocalDate.now(FIXED);
        when(preOpenShortageWarningService.warn(tradeDate)).thenReturn(2);

        assertThat(facade.warnPreOpenShortages(tradeDate)).isEqualTo(2);

        verify(preOpenShortageWarningService).warn(tradeDate);
        verify(tradingService, never()).placeOpen(any(), any());
        verify(tradingService, never()).placeClose(any(), any());
    }
}
