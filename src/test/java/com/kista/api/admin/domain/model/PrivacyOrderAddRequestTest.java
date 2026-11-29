package com.kista.api.admin.domain.model;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class PrivacyOrderAddRequestTest {

    private final Validator validator = Validation.buildDefaultValidatorFactory().getValidator();

    private PrivacyOrderAddRequest request(OrderDirection direction, Integer quantity) {
        return new PrivacyOrderAddRequest(direction, OrderType.values()[0], new BigDecimal("10.5"), quantity);
    }

    @Test
    void 매수_수량_null은_위반이다() {
        assertThat(validator.validate(request(OrderDirection.BUY, null)))
                .extracting(v -> v.getMessage())
                .containsExactly("매수 주문은 수량이 필요합니다.");
    }

    @Test
    void 매수_수량이_있으면_통과한다() {
        assertThat(validator.validate(request(OrderDirection.BUY, 3))).isEmpty();
    }

    @Test
    void 매도_수량_null은_잔량_전부라_통과한다() {
        assertThat(validator.validate(request(OrderDirection.SELL, null))).isEmpty();
    }

    @Test
    void 수량이_0이면_양수_위반이다() {
        assertThat(validator.validate(request(OrderDirection.SELL, 0)))
                .extracting(v -> v.getMessage())
                .containsExactly("주문 수량은 0보다 커야 합니다.");
    }
}
