package com.kista.tradingcore.broker.domain.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import org.springframework.modulith.NamedInterface;

// USD/KRW 참고 환율 — 계좌·증권사와 무관한 공용 기준율(체결·주문 환산에는 쓰지 않는다)
@NamedInterface("api")
public record ReferenceExchangeRate(
        BigDecimal rate,     // 1 USD당 KRW
        LocalDate rateDate,  // 환율 기준일(공급자 발표일)
        String source        // 출처 라벨
) {}
