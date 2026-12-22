package com.kista.api.finance.domain.model;

// 가계부 금액(원화 정수) 업무 상한 — 요청 검증(@Max)과 DB CHECK(finance_*_amount_max_check)가 같은 값을 쓴다.
// 1조 원 미만이면 개인 가계부에 충분하고, 합계·배정액(월 금액 × 개월 수)이 long을 넘지 않으며 ui(Number)가 정확히 다룬다
public final class FinanceAmount {

    public static final long MAX = 999_999_999_999L; // 9,999억 9,999만 9,999원

    private FinanceAmount() {
    }
}
