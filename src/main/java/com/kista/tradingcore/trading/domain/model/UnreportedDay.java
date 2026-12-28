package com.kista.tradingcore.trading.domain.model;

import java.time.LocalDate;
import java.util.UUID;

// 그날 체결이 원장(cycle_position)에 없거나 있는지 모르는 (전략, 거래일) — 접수 주문이 있는데 마감 리포트가 끝나지 않았거나, 접수 결과 불명(SUBMITTING) 주문이 남았다
public record UnreportedDay(
        UUID strategyId,
        LocalDate tradeDate, // KST 거래일
        boolean reportable   // 다시 리포트할 접수 주문이 있다(마커 없음) — false면 결과 불명 주문의 정정을 기다린다
) {}
