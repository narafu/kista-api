package com.kista.tradingcore.trading.domain.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class SplitConversionTest {

    private static BigDecimal bd(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    private static CyclePosition position(String holdings, String avgPrice, String closingPrice, String deposit) {
        return new CyclePosition(UUID.randomUUID(), UUID.randomUUID(), bd(deposit), bd(closingPrice), bd(avgPrice),
                bd(holdings), Instant.EPOCH);
    }

    private static SplitRatio ratio(String from, String to) {
        return new SplitRatio(bd(from), bd(to));
    }

    // null 기대값은 null, 그 외는 scale 무시 비교
    private static void assertValue(BigDecimal actual, String expected) {
        if (expected == null) {
            assertThat(actual).isNull();
        } else {
            assertThat(actual).isEqualByComparingTo(expected);
        }
    }

    private static void assertConversion(SplitConversion c, String holdings, String avgPrice, String closingPrice,
                                         String fraction) {
        assertValue(c.holdings(), holdings);
        assertValue(c.avgPrice(), avgPrice);
        assertValue(c.closingPrice(), closingPrice);
        assertValue(c.fraction(), fraction);
    }

    @Test
    void 이대일_분할() {
        CyclePosition latest = position("117", "100.01", "110.00", "500");
        SplitConversion c = SplitConversion.of(latest, ratio("1", "2"));

        assertConversion(c, "234", "50.01", "55.00", "0");
        assertThat(c.toPosition(latest).deposit()).isEqualByComparingTo("500");
    }

    @Test
    void 일대이_병합은_내리고_끝수를_남긴다() {
        assertConversion(SplitConversion.of(position("117", "10.00", "12.00", "500"), ratio("2", "1")),
                "58", "20.00", "24.00", "0.5");
    }

    @Test
    void 삼대이_분할() {
        assertConversion(SplitConversion.of(position("11", "30.00", "33.00", "0"), ratio("2", "3")),
                "16", "20.00", "22.00", "0.5");
    }

    @Test
    void 보유_0도_종가를_환산한다() {
        assertConversion(SplitConversion.of(position("0", null, "50.00", "500"), ratio("1", "2")),
                "0", null, "25.00", "0");
    }

    @Test
    void 종가_null은_null() {
        assertConversion(SplitConversion.of(position("10", "20.00", null, "0"), ratio("1", "2")),
                "20", "10.00", null, "0");
    }

    @Test
    void 병합으로_보유가_0이_되면_평단은_null() {
        assertConversion(SplitConversion.of(position("1", "10.00", "12.00", "0"), ratio("2", "1")),
                "0", null, "24.00", "0.5");
    }

    @Test
    void 나누어떨어지는_수량은_내림으로_깎이지_않는다() {
        assertConversion(SplitConversion.of(position("9", "10.00", "10.00", "0"), ratio("3", "1")),
                "3", "30.00", "30.00", "0");
        // 비순환 몫은 예외 없이 내림
        assertThat(SplitConversion.of(position("10", "10.00", "10.00", "0"), ratio("3", "1")).holdings())
                .isEqualByComparingTo("3");
        assertThat(ratio("1", "3").divide(bd("10"))).isEqualByComparingTo("3.3333333333");
    }

    @Test
    void 새_포지션_행은_id와_생성시각이_없다() {
        CyclePosition latest = position("117", "100.01", "110.00", "500");
        CyclePosition converted = SplitConversion.of(latest, ratio("1", "2")).toPosition(latest);

        assertThat(converted.id()).isNull();
        assertThat(converted.createdAt()).isNull();
        assertThat(converted.strategyCycleId()).isEqualTo(latest.strategyCycleId());
        assertThat(converted.deposit()).isEqualByComparingTo(latest.deposit());
        assertThat(converted.holdings()).isEqualByComparingTo("234");
        assertThat(converted.avgPrice()).isEqualByComparingTo("50.01");
        assertThat(converted.closingPrice()).isEqualByComparingTo("55.00");
    }

    @Test
    void 비율은_소수_넷째_자리까지다() {
        assertThatIllegalArgumentException().isThrownBy(() -> ratio("1", "1.00004"));
        assertThatIllegalArgumentException().isThrownBy(() -> ratio("1.00004", "2"));
        assertValue(ratio("1", "1.2345").to(), "1.2345");
        assertValue(ratio("1", "1.50000").to(), "1.5");
    }

    @Test
    void 비율은_양수이고_서로_달라야_한다() {
        assertThatIllegalArgumentException().isThrownBy(() -> ratio("0", "1"));
        assertThatIllegalArgumentException().isThrownBy(() -> ratio("1", "-2"));
        assertThatIllegalArgumentException().isThrownBy(() -> ratio("2", "2.0"));
        assertThat(ratio("2", "1").isReverse()).isTrue();
        assertThat(ratio("1", "2").isReverse()).isFalse();
    }
}
