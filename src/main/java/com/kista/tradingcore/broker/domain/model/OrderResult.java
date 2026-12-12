package com.kista.tradingcore.broker.domain.model;

import org.springframework.modulith.NamedInterface;

// 주문 접수 결과 — BrokerOrderCorrectionPort.place() 응답. trading이 이 값으로 자신의 Order를 order.withPlaced(externalOrderId)로 갱신한다
@NamedInterface("api")
public record OrderResult(String externalOrderId) {}
