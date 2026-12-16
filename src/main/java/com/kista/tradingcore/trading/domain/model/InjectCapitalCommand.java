package com.kista.tradingcore.trading.domain.model;

import java.math.BigDecimal;

// 진행 중 사이클 투자금 추가 인바운드 파라미터 — 모두 nullable(예수금·주식 중 최소 하나 필수)
public record InjectCapitalCommand(
        BigDecimal depositAmount, // 추가할 예수금 (USD)
        Integer shares,           // 추가할 주식 수
        BigDecimal sharePrice     // 추가할 주식의 매수단가 (shares 없이 단독 지정 불가 — 비우면 전략별로 필수 거절 또는 현재가 대입)
) {
    // 입력 형태 검증 — 최소 하나 필수, 단가만 단독 지정 불가, 지정한 값은 양수. 단가 필수 여부는 전략 종류가 정한다(CapitalAdjustmentService)
    public void validate() {
        if (depositAmount == null && shares == null) {
            throw new FieldRejectedException("depositAmount", "추가할 예수금 또는 주식을 입력해야 합니다.");
        }
        if (shares == null && sharePrice != null) {
            throw new FieldRejectedException("sharePrice", "매수단가를 입력했다면 추가할 주식 수도 입력해야 합니다.");
        }
        if ((depositAmount != null && depositAmount.signum() <= 0) || (shares != null && shares <= 0)
                || (sharePrice != null && sharePrice.signum() <= 0)) {
            throw new IllegalArgumentException("추가 금액과 수량은 0보다 커야 합니다.");
        }
    }

    // 단가를 채운 사본 — 단가를 비운 VR·PRIVACY 주식 추가에 현재가를 대입할 때
    public InjectCapitalCommand withSharePrice(BigDecimal price) {
        return new InjectCapitalCommand(depositAmount, shares, price);
    }

    // 추가 예수금 — 미지정이면 0
    public BigDecimal depositOrZero() {
        return depositAmount != null ? depositAmount : BigDecimal.ZERO;
    }

    // 추가 주식 수 — 미지정이면 0
    public int sharesOrZero() {
        return shares != null ? shares : 0;
    }
}
