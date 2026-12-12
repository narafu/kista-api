package com.kista.tradingcore.broker.adapter.out.toss;

import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.broker.application.port.output.BrokerCapabilities;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

// 토스 포트 묶음 배선 고정 — 잔고·매수가능·판매가능은 HoldingsApi, 주문·체결은 OrderApi, 시세는 PriceApi
class TossConfigTest {

    @Test
    @DisplayName("tossCapabilities는 TOSS 묶음에 각 API를 맞는 포트로 넣는다")
    void tossCapabilitiesWiring() {
        TossHoldingsApi holdings = mock(TossHoldingsApi.class);
        TossOrderApi orders = mock(TossOrderApi.class);
        TossPriceApi prices = mock(TossPriceApi.class);

        BrokerCapabilities capabilities = new TossConfig().tossCapabilities(holdings, orders, prices);

        assertThat(capabilities.broker()).isEqualTo(Broker.TOSS);
        assertThat(capabilities.portfolio()).isSameAs(holdings);
        assertThat(capabilities.margin()).isSameAs(holdings);
        assertThat(capabilities.sellable()).isSameAs(holdings);
        assertThat(capabilities.correction()).isSameAs(orders);
        assertThat(capabilities.execution()).isSameAs(orders);
        assertThat(capabilities.price()).isSameAs(prices);
    }
}
