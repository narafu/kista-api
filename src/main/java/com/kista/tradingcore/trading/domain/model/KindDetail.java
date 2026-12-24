package com.kista.tradingcore.trading.domain.model;

import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// 전략 상세 중 종류마다 다른 부분 — StrategyKind.loadDetails가 만들고 응답 DTO가 패턴 매칭으로 편다
public sealed interface KindDetail {

    // 초기 입금액 — 기본은 최신 사이클 시작 금액
    default @Nullable BigDecimal initialDeposit(@Nullable BigDecimal cycleStartAmount) {
        return cycleStartAmount;
    }

    // 고유 상세가 없는 종류(PRIVACY)와 아직 상세를 만들 수 없는 전략
    record None() implements KindDetail {}

    record Infinite(
            int divisionCount,            // 활성 버전 분할 수
            boolean isReverseMode,        // 최신 사이클의 최신 INFINITE 상세 기준
            @Nullable Double currentRound // 현재 회차 (포지션 없으면 null)
    ) implements KindDetail {}

    record Vr(
            @Nullable BigDecimal openingPool, // 개장 pool — 사이클 중 현금 조정은 뺀 값 (사이클 없으면 null)
            @Nullable VrSummary summary       // 버전·사이클 상세가 없으면 null
    ) implements KindDetail {
        // VR은 시작 금액에 주식 평가액이 섞여 있어 개장 pool을 초기 입금액으로 본다
        @Override
        public @Nullable BigDecimal initialDeposit(@Nullable BigDecimal cycleStartAmount) {
            return openingPool;
        }
    }

    record Dca(DcaSummary summary) implements KindDetail {}
}
