package com.kista.tradingcore.trading.domain.model;

import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

// 전략 하나의 원장에 주식분할을 반영하는 요청
public record ApplySplitCommand(
        UUID strategyId,                   // 대상 전략
        SplitValues expectedBefore,        // 화면이 본 반영 전 값 — 잠금 뒤 최신 원장과 다르면 거절
        List<LocalDate> expectedClosedTradeDates, // 화면이 본, 리포트 없이 닫을 거래일(없으면 빈 목록) — 잠금 뒤 다시 계산한 목록과 다르면 거절
        BigDecimal holdings,               // 반영할 보유 수량 (정수 주)
        @Nullable BigDecimal avgPrice,     // 반영할 평단 (보유 0이면 null)
        @Nullable BigDecimal closingPrice, // 반영할 종가
        @Nullable BigDecimal cashInLieu,   // 끝수 정산 현금 (아직 모르면 null)
        @Nullable String reason            // 계산값과 다르거나 확인이 필요한 상태에서 반영하는 사유
) {}
