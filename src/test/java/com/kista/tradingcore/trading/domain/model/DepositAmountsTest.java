package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.Currency;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

@DisplayName("DepositAmounts 단위 테스트")
class DepositAmountsTest {

    @Test
    @DisplayName("등록 예수금 생략은 0")
    void normalizeForRegistration_nullIsZero() {
        assertThat(DepositAmounts.normalizeForRegistration(null, Currency.USD)).isEqualTo(BigDecimal.ZERO);
    }

    @ParameterizedTest(name = "{0} {1}")
    @DisplayName("0 이상이고 통화 자릿수 안이면 그대로 받는다 — 끝자리 0은 자릿수로 세지 않는다")
    @CsvSource({"0, USD", "100.12, USD", "100.1200, USD", "1000, KRW", "1000.00, KRW"})
    void normalizeForRegistration_accepts(BigDecimal deposit, Currency currency) {
        assertThat(DepositAmounts.normalizeForRegistration(deposit, currency)).isEqualTo(deposit);
    }

    @ParameterizedTest(name = "{0} {1} → {2}")
    @DisplayName("음수와 통화 자릿수 초과는 거절한다")
    @CsvSource({
            "-1,      USD, 예수금은 0 이상이어야 합니다.",
            "-0.01,   USD, 예수금은 0 이상이어야 합니다.",
            "100.123, USD, 금액은 소수 2자리까지 입력할 수 있습니다.",
            "1000.5,  KRW, 금액은 정수로 입력해야 합니다."
    })
    void normalizeForRegistration_rejects(BigDecimal deposit, Currency currency, String message) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> DepositAmounts.normalizeForRegistration(deposit, currency))
                .withMessage(message);
    }
}
