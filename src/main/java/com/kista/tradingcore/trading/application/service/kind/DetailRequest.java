package com.kista.tradingcore.trading.application.service.kind;

import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import org.jspecify.annotations.Nullable;

import java.util.UUID;

// 종류별 상세 조회 입력 한 건 — 공통 조립기(StrategyDetailAssembler)가 이미 배치로 읽은 값
public record DetailRequest(
        Strategy strategy,
        @Nullable UUID activeVersionId,         // 활성(최신) 전략 버전
        @Nullable StrategyCycle latestCycle,    // 최신 사이클 (종료 포함)
        @Nullable CyclePosition latestPosition, // 최신 사이클의 최신 포지션
        Currency currency                       // 계좌 통화
) {
}
