package com.kista.shared.platform;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import tools.jackson.databind.exc.InvalidFormatException;

class PlatformJsonConfigTest {

    // PlatformJsonConfig의 customizer를 매퍼 빌더에 적용해 BigDecimal이 과학 표기 없이 number 토큰으로 나가는지 확인
    @Test
    void BigDecimal은_과학표기_없이_plain_number로_직렬화된다() {
        JsonMapper.Builder builder = JsonMapper.builder();
        new PlatformJsonConfig().plainBigDecimalCustomizer().customize(builder);
        JsonMapper mapper = builder.build();

        assertThat(mapper.writeValueAsString(new BigDecimal("1E+2"))).isEqualTo("100");
        assertThat(mapper.writeValueAsString(new BigDecimal("5E-7"))).isEqualTo("0.0000005");
    }

    record Ints(Integer boxed, int primitive, Long big, List<Integer> list) {}
    record Field<T>(List<T> allowedValues, T defaultValue) {}
    record Settings(Field<Integer> divisionCount) {}

    private static JsonMapper strictMapper() {
        JsonMapper.Builder builder = JsonMapper.builder();
        new PlatformJsonConfig().rejectFloatForIntCustomizer().customize(builder);
        return builder.build();
    }

    // 2.5를 2로 잘라 저장하던 기본 동작 대신 거절한다 — 박싱·원시·long·컬렉션 원소 모두
    @Test
    void 정수_칸의_소수는_거절한다() {
        JsonMapper mapper = strictMapper();

        assertThatThrownBy(() -> mapper.readValue("{\"boxed\":2.5,\"primitive\":1}", Ints.class)).isInstanceOf(InvalidFormatException.class);
        assertThatThrownBy(() -> mapper.readValue("{\"primitive\":3.7}", Ints.class)).isInstanceOf(InvalidFormatException.class);
        assertThatThrownBy(() -> mapper.readValue("{\"primitive\":1,\"big\":1.5}", Ints.class)).isInstanceOf(InvalidFormatException.class);
        assertThatThrownBy(() -> mapper.readValue("{\"primitive\":1,\"list\":[1,2.5]}", Ints.class)).isInstanceOf(InvalidFormatException.class);
        // 운영 설정처럼 제네릭 필드(FieldRequest<Integer>)도 같다
        assertThatThrownBy(() -> mapper.readValue("{\"divisionCount\":{\"allowedValues\":[20],\"defaultValue\":2.5}}", Settings.class))
                .isInstanceOf(InvalidFormatException.class);
    }

    // 소수 표기는 소수부가 0이어도 거절하고, 정수·null은 그대로 받는다
    @Test
    void 소수부가_0이어도_거절하고_정수와_null은_그대로_받는다() {
        JsonMapper mapper = strictMapper();

        assertThatThrownBy(() -> mapper.readValue("{\"boxed\":2.0,\"primitive\":1}", Ints.class)).isInstanceOf(InvalidFormatException.class);
        assertThat(mapper.readValue("{\"boxed\":2,\"primitive\":3,\"big\":4,\"list\":[1,2]}", Ints.class))
                .isEqualTo(new Ints(2, 3, 4L, List.of(1, 2)));
        assertThat(mapper.readValue("{\"boxed\":null,\"primitive\":1}", Ints.class).boxed()).isNull();
    }

    record Amount(BigDecimal value) {}

    private static JsonMapper boundedMapper() {
        JsonMapper.Builder builder = JsonMapper.builder();
        new PlatformJsonConfig().boundedDecimalCustomizer().customize(builder);
        return builder.build();
    }

    // 지수 표기는 몇 글자로 수백만 자리 수를 만든다 — 문자열로 보내도 같다
    @ParameterizedTest
    @ValueSource(strings = {"1e1000000", "1e-1000000", "\"1e1000000\"", "0e1000000", "1e18", "1234567890123456789"})
    void 범위를_넘는_소수는_거절한다(String json) {
        JsonMapper mapper = boundedMapper();

        assertThatThrownBy(() -> mapper.readValue("{\"value\":" + json + "}", Amount.class)).isInstanceOf(InvalidFormatException.class);
    }

    @ParameterizedTest
    @CsvSource({"123456789012345678.99, 123456789012345678.99", "1e3, 1E+3", "-0.0000000001, -1E-10", "0, 0"})
    void 범위_안의_소수는_값을_바꾸지_않고_받는다(String json, BigDecimal expected) {
        assertThat(boundedMapper().readValue("{\"value\":" + json + "}", Amount.class).value()).isEqualTo(expected);
        assertThat(boundedMapper().readValue("{\"value\":\"" + json + "\"}", Amount.class).value()).isEqualTo(expected);
    }

    @Test
    void 소수의_null과_빈_문자열은_기본_동작을_유지한다() {
        assertThat(boundedMapper().readValue("{\"value\":null}", Amount.class).value()).isNull();
        assertThat(boundedMapper().readValue("{\"value\":\"\"}", Amount.class).value())
                .isEqualTo(JsonMapper.builder().build().readValue("{\"value\":\"\"}", Amount.class).value());
    }
}
