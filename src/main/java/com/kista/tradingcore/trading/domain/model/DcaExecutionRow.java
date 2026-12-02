package com.kista.tradingcore.trading.domain.model;

import org.jspecify.annotations.Nullable;

import java.time.LocalDate;

// DCA 회차 이력 한 행 — 회차 판정에 주문·US 세션일을 합쳐 조립
public record DcaExecutionRow(
        DcaExecution execution,  // 회차 판정 결과
        LocalDate usSessionDate, // 대응하는 US 세션일
        @Nullable Order order    // ORDERED 회차의 주문 (없으면 null)
) {}
