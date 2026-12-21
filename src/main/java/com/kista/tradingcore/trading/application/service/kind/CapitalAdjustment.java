package com.kista.tradingcore.trading.application.service.kind;

import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// 진행 중 사이클 투자금 추가·인출 한 건 — 잠근 사이클·최신 포지션과 조정 전후 원장 잔고 (CapitalLedgerService가 종류 훅에 넘긴다)
public record CapitalAdjustment(
        Strategy strategy,
        StrategyCycle cycle,       // 잠금 후 재조회한 진행 중 사이클
        CyclePosition latest,      // in-place로 고치는 최신 포지션 행
        AccountBalance before,     // 조정 전 원장 잔고
        AccountBalance after,      // 조정 후 원장 잔고
        int shares,                // 추가·인출 주식 수 (없으면 0)
        @Nullable BigDecimal currentPrice // 추가 주식의 현재가 — VR 주식 추가 V 증분 기준(인출·그 외는 null)
) {
}
