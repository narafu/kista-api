package com.kista.tradingcore.matching.domain.model;

import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// VR 주기 롤오버 판정 — 운영(VrCycleRolloverService)과 백테스트(VrBacktestKind)가 같은 순서·공식을 쓰도록 한 곳에 둔다
// 순서: 인출 반영 예수금(예수금 + 적립액) < 0 → 보류(NEGATIVE_DEPOSIT)
//   → V′ = VrPosition.nextValue(V, 반영 전 예수금, G(경과 주수), 적립액, 평가금) → V′ ≤ 0 → 보류(NON_POSITIVE_VALUE)
//   → 진행(반영 뒤 예수금, 새 G·poolLimitRate는 경과 주수 기준 램프 재계산값)
// 롤오버일 판정·밀린 주기 처리(VrRolloverSchedule, 백테스트 rolloverReached)와 잠금·조회·저장·알림·경고는 호출부 몫이다
public sealed interface VrRollover permits VrRollover.Held, VrRollover.Proceed {

    // value: 현재 V, deposit: 롤오버 시점 예수금(적립·인출 반영 전), holdings: 보유 수량, closingPrice: 평가 기준 종가,
    // weeks: 새 사이클의 램프 경과 주수, detail: 적용할 VR 버전 상세(적립액·램프)
    static VrRollover decide(BigDecimal value, BigDecimal deposit, BigDecimal holdings, BigDecimal closingPrice,
                             long weeks, StrategyVrDetail detail) {
        int recurringAmount = detail.recurringAmount();
        // 인출 반영 뒤 음수면 V′ 계산 전에 보류한다 — 예수금을 0으로 깎아 진행하지 않는다
        BigDecimal adjustedDeposit = deposit.add(BigDecimal.valueOf(recurringAmount));
        if (adjustedDeposit.signum() < 0) return new Held(VrRolloverHoldReason.NEGATIVE_DEPOSIT, adjustedDeposit, null);

        // 공식의 pool 항은 반영 전 예수금 — 적립액은 별도 항(recurringAmount)으로 더한다
        BigDecimal evaluation = holdings.multiply(closingPrice);
        int gradient = detail.gradientAt(weeks);
        BigDecimal newValue = VrPosition.nextValue(value, deposit, gradient, recurringAmount, evaluation);
        if (newValue.signum() <= 0) return new Held(VrRolloverHoldReason.NON_POSITIVE_VALUE, adjustedDeposit, newValue);

        return new Proceed(newValue, adjustedDeposit, evaluation, gradient, detail.poolLimitRateAt(weeks));
    }

    // 보류 — 사이클을 유지하고 다음 거래일에 다시 판정한다. adjustedDeposit·newValue는 로그·알림 문구용(newValue는 V′까지 계산했을 때만)
    record Held(VrRolloverHoldReason reason, BigDecimal adjustedDeposit, @Nullable BigDecimal newValue) implements VrRollover {}

    // 진행 — adjustedDeposit: 적립·인출 반영 뒤 예수금(새 사이클 개장 예수금, 스케일은 호출부가 정한다),
    // evaluation: 보유 수량 × 평가 종가, gradient·poolLimitRate: 새 사이클의 램프 재계산값
    record Proceed(BigDecimal newValue, BigDecimal adjustedDeposit, BigDecimal evaluation,
                   int gradient, BigDecimal poolLimitRate) implements VrRollover {}
}
