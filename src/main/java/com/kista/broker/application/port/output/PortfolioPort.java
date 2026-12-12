package com.kista.broker.application.port.output;

import com.kista.broker.domain.model.BrokerAccountRef;
import com.kista.broker.domain.model.PresentBalanceResult;
import org.springframework.modulith.NamedInterface;

// 체결기준현재잔고 조회 — Toss: 보유종목+예수금 직접 산출
@NamedInterface("api")
public interface PortfolioPort {
    PresentBalanceResult getPresentBalance(BrokerAccountRef account);
}
