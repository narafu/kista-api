package com.kista.tradingcore.trading.domain.model;

import java.time.LocalDate;
import java.util.UUID;

// 접수 주문이 있는데 마감 리포트가 끝나지 않은 (전략, 거래일) — 그날 체결이 원장(cycle_position)에 없다
public record UnreportedDay(
        UUID strategyId,
        LocalDate tradeDate // KST 거래일
) {}
