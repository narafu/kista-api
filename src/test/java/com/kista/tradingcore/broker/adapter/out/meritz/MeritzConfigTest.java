package com.kista.tradingcore.broker.adapter.out.meritz;

import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.broker.application.port.output.BrokerCapabilities;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

// 메리츠 포트 묶음 배선 고정 — 잔고·매수가능·판매가능·체결은 TradingApi, 주문은 OrderApi, 시세는 PriceApi
class MeritzConfigTest {

    @Test
    @DisplayName("meritzCapabilities는 MERITZ 묶음에 각 API를 맞는 포트로 넣는다")
    void meritzCapabilitiesWiring() {
        MeritzTradingApi trading = mock(MeritzTradingApi.class);
        MeritzOrderApi orders = mock(MeritzOrderApi.class);
        MeritzPriceApi prices = mock(MeritzPriceApi.class);

        BrokerCapabilities capabilities = new MeritzConfig().meritzCapabilities(trading, orders, prices);

        assertThat(capabilities.broker()).isEqualTo(Broker.MERITZ);
        assertThat(capabilities.portfolio()).isSameAs(trading);
        assertThat(capabilities.margin()).isSameAs(trading);
        assertThat(capabilities.sellable()).isSameAs(trading);
        assertThat(capabilities.correction()).isSameAs(orders);
        assertThat(capabilities.execution()).isSameAs(trading);
        assertThat(capabilities.price()).isSameAs(prices);
    }
}
