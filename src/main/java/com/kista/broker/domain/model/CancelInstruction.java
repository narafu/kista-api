package com.kista.broker.domain.model;

import com.kista.kernel.StrategyTicker;
import org.springframework.modulith.NamedInterface;

// 주문 취소 지시 — BrokerOrderCorrectionPort.cancel() 요청
@NamedInterface("api")
public record CancelInstruction(StrategyTicker ticker, String externalOrderId) {}
