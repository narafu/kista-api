package com.kista.tradingcore.broker.application.port.output;

import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;

import java.math.BigDecimal;
import org.springframework.modulith.NamedInterface;

// 매수 가능 USD 조회 — Toss: buying-power(USD), Meritz: 주문가능금액 합
@NamedInterface("api")
public interface MarginPort {
    BigDecimal getUsdBuyableAmount(BrokerAccountRef account);
}
