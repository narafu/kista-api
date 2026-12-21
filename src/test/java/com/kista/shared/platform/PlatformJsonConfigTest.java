package com.kista.shared.platform;

import org.junit.jupiter.api.Test;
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
}
