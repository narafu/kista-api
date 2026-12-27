package com.kista.tradingcore.broker.domain.model;

import com.kista.shared.kernel.StrategyTicker;
import org.springframework.modulith.NamedInterface;

import java.math.BigDecimal;
import java.time.LocalDate;

// 분할·병합 공시 1건 — 기존 oldRate주가 newRate주가 된다(newRate < oldRate면 병합)
@NamedInterface("api")
public record CorporateSplit(
        String externalId,      // 공급자 공시 식별자
        StrategyTicker ticker,  // 종목
        LocalDate exDate,       // 분할 적용일(미국 세션일)
        BigDecimal oldRate,     // 분할 전 주식 수
        BigDecimal newRate      // 분할 후 주식 수
) {}
