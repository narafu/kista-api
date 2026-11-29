package com.kista.api.benchmark.domain.model;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public record CurrentExchangeRate(
        BigDecimal midRate,
        Instant fetchedAt,
        LocalDate rateDate, // 환율 기준일(공급자 발표일)
        String source
) {}
