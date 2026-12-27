package com.kista.tradingcore.trading.domain.model;

import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

// 관리자 화면용 전략별 반영 상태
public record SplitApplicationView(
        StockSplit split,                        // 대상 분할
        SplitApplication application,            // 반영 기록
        Strategy strategy,                       // 대상 전략
        TradingAccount account,                  // 전략의 계좌
        SplitValues before,                      // 대기 중이면 지금 원장, 반영했으면 반영 직전 값
        @Nullable SplitConversion computed,      // 비율로 계산한 값 (계산할 수 없거나 이미 반영했으면 null)
        @Nullable SplitConversion computedAtApply, // 반영할 때 비교한 계산값 — 반영 결과에만 있다(감사 기록용)
        @Nullable SplitValues applied,           // 실제 반영한 값
        @Nullable BigDecimal brokerQuantity,     // 증권사 보유 수량 (목록 조회에서만, 모의계좌와 조회 실패는 null)
        @Nullable String blockedReason,          // 반영할 수 없는 이유
        @Nullable String reasonRequiredMessage,  // 사유를 적어야 반영할 수 있는 이유
        List<LocalDate> closedTradeDates         // 반영하면(반영 응답이면 이번에) 리포트 없이 닫는 분할 전 거래일
) {}
