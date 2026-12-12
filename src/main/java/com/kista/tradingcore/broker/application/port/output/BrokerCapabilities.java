package com.kista.tradingcore.broker.application.port.output;

import com.kista.shared.kernel.Broker;

import java.util.Objects;

// 증권사 하나가 제공하는 공통 6개 Port 구현 묶음 — 벤더 Config가 @Bean으로 등록하고 BrokerRouter가 broker로 골라 위임한다.
// 벤더 API 클래스(MeritzTradingApi·TossOrderApi 등)가 Port를 직접 구현하므로 위임만 하던 *BrokerAdapter 파사드가 없다(04 단계 E).
public record BrokerCapabilities(
        Broker broker,                       // 이 묶음이 맡는 증권사
        PortfolioPort portfolio,             // 잔고
        MarginPort margin,                   // USD 매수가능금액
        SellableQuantityPort sellable,       // 판매가능수량
        BrokerOrderCorrectionPort correction, // 주문 접수·취소
        ExecutionPort execution,             // 체결 조회
        BrokerPricePort price                // 계좌 기준 현재가
) {
    public BrokerCapabilities {
        // 빈 등록 시점에 빠진 구현을 잡는다 — 런타임 NPE로 주문 경로에서 터지지 않도록
        Objects.requireNonNull(broker, "broker");
        Objects.requireNonNull(portfolio, "portfolio");
        Objects.requireNonNull(margin, "margin");
        Objects.requireNonNull(sellable, "sellable");
        Objects.requireNonNull(correction, "correction");
        Objects.requireNonNull(execution, "execution");
        Objects.requireNonNull(price, "price");
    }
}
