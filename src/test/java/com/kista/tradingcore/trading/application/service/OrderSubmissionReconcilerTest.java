package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.broker.application.port.output.BrokerOrderCorrectionPort;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.broker.domain.model.BrokerCredentialException;
import com.kista.tradingcore.broker.domain.model.BrokerRateLimitException;
import com.kista.tradingcore.broker.domain.model.OrderInstruction;
import com.kista.tradingcore.broker.domain.model.OrderResult;
import com.kista.tradingcore.support.StubBrokerApiException;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.SubmittingOrder;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;

// 잔류 SUBMITTING 대사 — Toss만 선점 후 2~9분 창에서 같은 멱등키로 재요청 (spec 2026-10-16 §3.5)
@ExtendWith(MockitoExtension.class)
@DisplayName("OrderSubmissionReconciler 단위 테스트")
class OrderSubmissionReconcilerTest {

    @Mock OrderStore orderStore;
    @Mock BrokerOrderCorrectionPort brokerPort;
    @Mock StrategyStore strategyStore;
    @Mock ApplicationEventPublisher eventPublisher;

    static final Instant NOW = Instant.parse("2026-10-16T19:30:00Z");
    static final LocalDate TRADE_DATE = LocalDate.of(2026, 10, 17);
    static final UUID CYCLE_ID = UUID.randomUUID();
    static final Strategy STRATEGY = aStrategy().build(); // ACTIVE
    static final TradingAccount TOSS = account(Broker.TOSS);
    static final TradingAccount MERITZ = account(Broker.MERITZ); // 멱등키 재요청 미지원 증권사

    private static TradingAccount account(Broker broker) {
        return new TradingAccount(UUID.randomUUID(), UUID.randomUUID(), "계좌",
                new BrokerAccountRef(UUID.randomUUID(), "key", "secret", "123", "seq", broker));
    }

    private OrderSubmissionReconciler reconciler() {
        lenient().when(strategyStore.findById(STRATEGY.id())).thenReturn(Optional.of(STRATEGY));
        return newReconciler();
    }

    private OrderSubmissionReconciler newReconciler() {
        return new OrderSubmissionReconciler(orderStore, brokerPort, strategyStore, eventPublisher, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private Order submitting(UUID id) {
        return anOrder()
                .id(id)
                .accountId(TOSS.id())
                .strategyCycleId(CYCLE_ID)
                .tradeDate(TRADE_DATE)
                .quantity(BigDecimal.valueOf(3))
                .price(new BigDecimal("20.00"))
                .status(OrderStatus.SUBMITTING)
                .build();
    }

    // 선점 후 age만큼 지난 잔류 주문 1건을 조회 결과로 stub
    private Order stubLeftover(Duration age) {
        Order order = submitting(UUID.randomUUID());
        when(orderStore.findSubmittingByCycleAndDate(CYCLE_ID, TRADE_DATE))
                .thenReturn(List.of(new SubmittingOrder(order, NOW.minus(age))));
        return order;
    }

    private void expectUnresolvedAlert(Order order) {
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent tee
                && tee.message().contains("[접수 결과 불명]") && tee.message().contains(order.id().toString())));
    }

    @Test
    @DisplayName("Toss 선점 3분 경과 — 같은 멱등키로 재요청해 원 주문번호로 PLACED 확정")
    void tossWithinWindow_resendsWithSameKey_andMarksPlaced() {
        Order order = stubLeftover(Duration.ofMinutes(3));
        when(orderStore.findById(order.id())).thenReturn(Optional.of(order));
        when(brokerPort.place(any(), eq(TOSS.brokerRef()))).thenReturn(new OrderResult("EXT"));

        reconciler().reconcile(CYCLE_ID, TRADE_DATE, TOSS, STRATEGY.id());

        ArgumentCaptor<OrderInstruction> captor = ArgumentCaptor.forClass(OrderInstruction.class);
        verify(brokerPort).place(captor.capture(), eq(TOSS.brokerRef()));
        assertThat(captor.getValue().clientOrderId()).isEqualTo(order.id().toString());
        verify(orderStore).markPlaced(order.id(), "EXT");
        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("선점 2분 미만 — 다른 스레드가 접수 중일 수 있어 건드리지 않는다")
    void tossYoungerThan2Min_untouched() {
        stubLeftover(Duration.ofSeconds(119));

        reconciler().reconcile(CYCLE_ID, TRADE_DATE, TOSS, STRATEGY.id());

        verify(brokerPort, never()).place(any(), any());
        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("Toss 선점 9분 이상 — 멱등키 만료 위험이라 재요청 없이 알림")
    void toss9MinOrOlder_alertsWithoutResend() {
        Order order = stubLeftover(Duration.ofMinutes(9));

        reconciler().reconcile(CYCLE_ID, TRADE_DATE, TOSS, STRATEGY.id());

        verify(brokerPort, never()).place(any(), any());
        expectUnresolvedAlert(order);
    }

    @Test
    @DisplayName("Meritz — 멱등키가 없어 재요청 없이 알림")
    void noIdempotencyKey_alertsWithoutResend() {
        Order order = stubLeftover(Duration.ofMinutes(5));

        reconciler().reconcile(CYCLE_ID, TRADE_DATE, MERITZ, STRATEGY.id());

        verify(brokerPort, never()).place(any(), any());
        expectUnresolvedAlert(order);
    }

    @Test
    @DisplayName("재확인 시 더 이상 SUBMITTING이 아니면 재요청하지 않는다")
    void toss_rowNoLongerSubmitting_skips() {
        Order order = stubLeftover(Duration.ofMinutes(3));
        when(orderStore.findById(order.id())).thenReturn(Optional.of(order.withPlaced("EXT")));

        reconciler().reconcile(CYCLE_ID, TRADE_DATE, TOSS, STRATEGY.id());

        verify(brokerPort, never()).place(any(), any());
    }

    @Test
    @DisplayName("재요청에서 증권사가 주문 내용을 거부하면 FAILED")
    void toss_resendRejected_marksFailed() {
        Order order = stubLeftover(Duration.ofMinutes(3));
        when(orderStore.findById(order.id())).thenReturn(Optional.of(order));
        when(brokerPort.place(any(), any())).thenThrow(StubBrokerApiException.orderRefused("주문가능금액 초과"));

        reconciler().reconcile(CYCLE_ID, TRADE_DATE, TOSS, STRATEGY.id());

        verify(orderStore).markFailed(order.id());
    }

    // 첫 접수라면 확정 거절인 실패도 재요청에서는 원 주문의 결과를 말해 주지 않는다 — FAILED로 쓰면 살아 있는 주문이 원장에서 빠지고 중복 접수된다
    @Test
    @DisplayName("재요청이 토큰·한도·송신 전 실패면 SUBMITTING 유지 + 알림")
    void toss_resendNotDelivered_keepsAndAlerts() {
        for (RuntimeException failure : List.of(
                new BrokerCredentialException(),
                new BrokerRateLimitException(),
                StubBrokerApiException.rejected("토큰 확보 실패(송신 전)"))) {
            reset(orderStore, brokerPort, eventPublisher);
            Order order = stubLeftover(Duration.ofMinutes(3));
            when(orderStore.findById(order.id())).thenReturn(Optional.of(order));
            when(brokerPort.place(any(), any())).thenThrow(failure);

            reconciler().reconcile(CYCLE_ID, TRADE_DATE, TOSS, STRATEGY.id());

            verify(orderStore, never()).markFailed(any());
            expectUnresolvedAlert(order);
        }
    }

    @Test
    @DisplayName("재요청도 결과 불명(409 처리 중 등)이면 SUBMITTING 유지 + 알림")
    void toss_resendAmbiguous_keepsAndAlerts() {
        Order order = stubLeftover(Duration.ofMinutes(3));
        when(orderStore.findById(order.id())).thenReturn(Optional.of(order));
        when(brokerPort.place(any(), any())).thenThrow(new StubBrokerApiException("request-in-progress"));

        reconciler().reconcile(CYCLE_ID, TRADE_DATE, TOSS, STRATEGY.id());

        verify(orderStore, never()).markFailed(any());
        verify(orderStore, never()).markPlaced(any(), any());
        expectUnresolvedAlert(order);
    }

    @Test
    @DisplayName("잔류 주문이 없으면 아무것도 하지 않는다")
    void noLeftover_noop() {
        when(orderStore.findSubmittingByCycleAndDate(CYCLE_ID, TRADE_DATE)).thenReturn(List.of());

        reconciler().reconcile(CYCLE_ID, TRADE_DATE, TOSS, STRATEGY.id());

        verifyNoInteractions(brokerPort, eventPublisher);
    }

    @Test
    @DisplayName("같은 잔류 주문은 접수 경로를 여러 번 타도 알림 1회")
    void sameLeftover_alertsOnce() {
        Order order = stubLeftover(Duration.ofMinutes(5));
        OrderSubmissionReconciler reconciler = reconciler();

        reconciler.reconcile(CYCLE_ID, TRADE_DATE, MERITZ, STRATEGY.id());
        reconciler.reconcile(CYCLE_ID, TRADE_DATE, MERITZ, STRATEGY.id());

        verify(eventPublisher, times(1)).publishEvent(any(Object.class));
        expectUnresolvedAlert(order);
    }

    // 원 요청이 증권사에 닿지 않았다면 재요청이 곧 새 접수다 — 배치가 읽은 뒤 정지·삭제된 전략에는 보내지 않는다
    @Test
    @DisplayName("그 사이 정지·삭제된 전략의 잔류 주문은 재요청하지 않고 알림")
    void toss_strategyNoLongerActive_alertsWithoutResend() {
        Order order = stubLeftover(Duration.ofMinutes(3));
        lenient().when(orderStore.findById(order.id())).thenReturn(Optional.of(order));
        lenient().when(brokerPort.place(any(), any())).thenReturn(new OrderResult("EXT"));
        when(strategyStore.findById(STRATEGY.id()))
                .thenReturn(Optional.of(aStrategy().id(STRATEGY.id()).status(StrategyStatus.PAUSED).build()))
                .thenReturn(Optional.empty());

        newReconciler().reconcile(CYCLE_ID, TRADE_DATE, TOSS, STRATEGY.id()); // 정지
        newReconciler().reconcile(CYCLE_ID, TRADE_DATE, TOSS, STRATEGY.id()); // 삭제

        verify(brokerPort, never()).place(any(), any());
        verify(orderStore, never()).markFailed(any());
        verify(eventPublisher, times(2)).publishEvent(any(TradingErrorEvent.class));
    }
}
