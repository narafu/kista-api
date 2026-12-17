package com.kista.tradingcore.trading.domain.model;

import com.kista.tradingcore.matching.domain.model.AccountBalance;

import java.math.BigDecimal;
import java.math.RoundingMode;

// 사이클 종료(holdings==0) 뒤 재시작 정책 — 자동 시작 여부 + 다음 사이클 재투자 비율(0~100%)
// 재투자 비율은 직전 사이클 수익 중 다음 사이클 시드에 넣는 몫이다. 손실은 언제나 전부 반영한다.
// 100 = 원장 전액 이월(옛 MAX), 0 = 시작 금액 유지·수익은 미배정 현금(옛 MAINTAIN). 자동 시작 꺼짐 = 옛 NONE(전략 일시중지)
public record CycleRestartPolicy(
        boolean autoStart, // 사이클 종료 후 새 사이클 자동 시작 여부 — false면 전략 PAUSED
        int reinvestRate   // 수익 재투자 비율(%) 0~100 — 자동 시작 꺼짐이어도 재개 시 시드 계산에 쓴다
) {
    public static final int MIN_RATE = 0;
    public static final int MAX_RATE = 100;

    public static final CycleRestartPolicy STOP = new CycleRestartPolicy(false, MAX_RATE);         // 연속 안 함(등록 기본값)
    public static final CycleRestartPolicy REINVEST_ALL = new CycleRestartPolicy(true, MAX_RATE);  // 수익·손실 전액 이월
    public static final CycleRestartPolicy REINVEST_NONE = new CycleRestartPolicy(true, MIN_RATE); // 시작 금액 유지, 수익은 빼 둠

    public CycleRestartPolicy {
        if (reinvestRate < MIN_RATE || reinvestRate > MAX_RATE) {
            throw new IllegalArgumentException("재투자 비율은 %d~%d 사이여야 합니다.".formatted(MIN_RATE, MAX_RATE));
        }
    }

    // 다음 사이클 시드 — 손실(원장 ≤ 시작 금액)이면 원장 전액, 수익이면 시작 금액 + 수익 × 비율(원장 자릿수 내림).
    // 시작 금액이 0인 사이클(인출로 원금을 다 뺀 VR·DCA·PRIVACY)은 수익 기준선이 없어 원장 전액이다.
    public BigDecimal nextSeed(BigDecimal startAmount, BigDecimal ledger) {
        if (reinvestRate == MAX_RATE || startAmount.signum() <= 0 || ledger.compareTo(startAmount) <= 0) {
            return ledger;
        }
        BigDecimal reinvested = ledger.subtract(startAmount)
                .multiply(BigDecimal.valueOf(reinvestRate))
                .divide(BigDecimal.valueOf(MAX_RATE), AccountBalance.LEDGER_SCALE, RoundingMode.DOWN);
        return startAmount.add(reinvested);
    }

    // 알림·로그용 한국어 표기
    public String label() {
        return autoStart ? "재투자 " + reinvestRate + "%" : "연속 안 함";
    }
}
