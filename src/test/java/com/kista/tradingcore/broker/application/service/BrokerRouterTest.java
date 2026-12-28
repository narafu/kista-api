package com.kista.tradingcore.broker.application.service;

import com.kista.tradingcore.broker.application.port.output.*;
import com.kista.tradingcore.broker.domain.model.OrderInstruction;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.broker.domain.model.PresentBalanceResult;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyTicker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("BrokerRouter 단위 테스트")
class BrokerRouterTest {

    BrokerPricePort meritzPrice = mock(BrokerPricePort.class);
    BrokerPricePort tossPrice = mock(BrokerPricePort.class);
    BrokerOrderCorrectionPort meritzOrders = mock(BrokerOrderCorrectionPort.class);
    BrokerOrderCorrectionPort tossOrders = mock(BrokerOrderCorrectionPort.class);
    PortfolioPort tossPortfolio = mock(PortfolioPort.class);
    BrokerRouter router;

    @BeforeEach
    void setUp() {
        router = new BrokerRouter(List.of(
                capabilities(Broker.MERITZ, meritzOrders, meritzPrice),
                new BrokerCapabilities(Broker.TOSS, tossPortfolio, mock(MarginPort.class),
                        mock(SellableQuantityPort.class), tossOrders, mock(ExecutionPort.class), tossPrice)));
    }

    // 라우팅만 검증 — 나머지 포트는 빈 mock
    private BrokerCapabilities capabilities(Broker broker, BrokerOrderCorrectionPort orders, BrokerPricePort price) {
        return new BrokerCapabilities(broker, mock(PortfolioPort.class), mock(MarginPort.class),
                mock(SellableQuantityPort.class), orders, mock(ExecutionPort.class), price);
    }

    @Test
    @DisplayName("currentPrices: account.broker()에 맞는 어댑터로 위임한다")
    void currentPricesRoutesByBroker() {
        BrokerAccountRef meritzRef = ref(Broker.MERITZ);
        BrokerAccountRef tossRef = ref(Broker.TOSS);
        List<StrategyTicker> tickers = List.of(StrategyTicker.SOXL);
        when(meritzPrice.currentPrices(meritzRef, tickers)).thenReturn(Map.of(StrategyTicker.SOXL, new BigDecimal("9")));
        when(tossPrice.currentPrices(tossRef, tickers)).thenReturn(Map.of(StrategyTicker.SOXL, new BigDecimal("20")));

        assertThat(router.currentPrices(meritzRef, tickers)).containsEntry(StrategyTicker.SOXL, new BigDecimal("9"));
        assertThat(router.currentPrices(tossRef, tickers)).containsEntry(StrategyTicker.SOXL, new BigDecimal("20"));
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    @DisplayName("getPresentBalance: 현재가 없는 종목을 계좌와 함께 한 번 경고하고 결과는 그대로 돌려준다")
    void presentBalanceWarnsMissingPrice(CapturedOutput output) {
        BrokerAccountRef tossRef = ref(Broker.TOSS);
        PresentBalanceResult balance = new PresentBalanceResult(List.of(
                new PresentBalanceResult.Item(StrategyTicker.SOXL, 3, new BigDecimal("10")),
                new PresentBalanceResult.Item(StrategyTicker.TQQQ, 2, null)), BigDecimal.ZERO, BigDecimal.ZERO);
        when(tossPortfolio.getPresentBalance(tossRef)).thenReturn(balance);

        assertThat(router.getPresentBalance(tossRef)).isSameAs(balance);

        assertThat(output).containsOnlyOnce("[accountId=" + tossRef.id() + "] TOSS [TQQQ] 보유 현황 현재가 없음");
    }

    @Test
    @DisplayName("place: 계좌의 증권사 묶음 주문 포트로만 보낸다")
    void placeRoutesByBroker() {
        BrokerAccountRef tossRef = ref(Broker.TOSS);
        OrderInstruction instruction = mock(OrderInstruction.class);

        router.place(instruction, tossRef);

        verify(tossOrders).place(instruction, tossRef);
        verifyNoInteractions(meritzOrders);
    }

    @Test
    @DisplayName("같은 증권사 묶음이 둘이면 기동 시 실패한다")
    void duplicateBrokerFailsFast() {
        assertThatThrownBy(() -> new BrokerRouter(List.of(
                capabilities(Broker.TOSS, tossOrders, tossPrice),
                capabilities(Broker.TOSS, meritzOrders, meritzPrice))))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("등록되지 않은 증권사는 IllegalArgumentException")
    void unknownBroker() {
        assertThatThrownBy(() -> router.getUsdBuyableAmount(ref(Broker.MOCK)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("지원하지 않는 증권사입니다.");
    }

    private BrokerAccountRef ref(Broker broker) {
        return new BrokerAccountRef(UUID.randomUUID(), "key", "secret", "12345678-01", null, broker);
    }
}
