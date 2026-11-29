package com.kista.api.admin.adapter.in.web.dto;

import com.kista.shared.contract.privacy.PrivacyTradeBaseResponse;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class AdminPrivacyBaseResponseTest {

    private static PrivacyTradeBaseResponse base(String start, String pnl, String avg, int holdings) {
        return new PrivacyTradeBaseResponse(UUID.randomUUID(), LocalDate.of(2026, 1, 2), "SOXL", new BigDecimal(start),
                new BigDecimal(pnl), avg == null ? null : new BigDecimal(avg), holdings, List.of());
    }

    @Test
    void 추정현금은_시작금액_더하기_실현손익_빼기_평단가x보유수량() {
        assertThat(AdminPrivacyBaseResponse.from(base("10000", "150.5", "20", 100)).cash()).isEqualByComparingTo("8150.50");
        assertThat(AdminPrivacyBaseResponse.from(base("10000", "150.5", null, 0)).cash()).isEqualByComparingTo("10150.50");
        assertThat(AdminPrivacyBaseResponse.from(base("10000", "0", null, 10)).cash()).isNull(); // 보유 중 평단가 없음
    }

    @Test
    void 플래그는_계약_값을_그대로_싣고_단건은_null이다() {
        var listed = new PrivacyTradeBaseResponse(UUID.randomUUID(), LocalDate.of(2026, 1, 2), "SOXL", BigDecimal.ONE,
                BigDecimal.ZERO, null, 0, List.of(), true, false);

        assertThat(AdminPrivacyBaseResponse.from(listed).cycleBoundary()).isTrue();
        assertThat(AdminPrivacyBaseResponse.from(listed).yearlyReset()).isFalse();
        assertThat(AdminPrivacyBaseResponse.from(base("1", "0", null, 0)).cycleBoundary()).isNull();
    }
}
