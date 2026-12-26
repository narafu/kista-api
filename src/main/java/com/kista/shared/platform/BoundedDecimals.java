package com.kista.shared.platform;

import org.jspecify.annotations.Nullable;
import org.springframework.beans.propertyeditors.CustomNumberEditor;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.jdk.NumberDeserializers;

import java.math.BigDecimal;

// 밖에서 들어온 소수의 자릿수 상한 — 1e1000000처럼 짧은 지수 표기가 계산·출력에서 수백만 자리로 펼쳐지는 것을 해석 단계에서 막는다
public final class BoundedDecimals {

    private static final int MAX_INTEGER_DIGITS = 18; // 금액 컬럼 numeric(20,2)의 정수부 — 넘는 값은 어차피 저장하지 못한다
    private static final int MAX_SCALE = 100;         // 소수 자릿수 상한 — 정상 시세·비율은 수십 자리를 넘지 않는다

    private BoundedDecimals() {}

    static boolean within(BigDecimal value) {
        // scale이 int 끝값이어도 넘치지 않게 long으로 뺀다. 음수 scale(지수 표기)은 정수부 자릿수에 더해진다
        return value.scale() <= MAX_SCALE && (long) value.precision() - value.scale() <= MAX_INTEGER_DIGITS;
    }

    // JSON 본문용 — 해석은 Jackson 기본 구현에 맡기고 결과 범위만 본다
    static final class JsonDeserializer extends NumberDeserializers.BigDecimalDeserializer {
        @Override
        public BigDecimal deserialize(JsonParser p, DeserializationContext ctxt) {
            BigDecimal value = super.deserialize(p, ctxt);
            if (value == null || within(value)) return value;
            // 값을 문구에 싣지 않는다 — 문자열로 만드는 순간 자릿수가 펼쳐질 수 있다
            return (BigDecimal) ctxt.handleWeirdNumberValue(BigDecimal.class, 0, "decimal out of range");
        }
    }

    // 쿼리 파라미터용 — Converter로 만들면 Spring이 예외를 삼키고 기본 변환으로 되돌아가므로 편집기로 등록한다. 빈 값은 null
    public static final class QueryEditor extends CustomNumberEditor {
        public QueryEditor() {
            super(BigDecimal.class, true);
        }

        @Override
        public void setValue(@Nullable Object value) {
            super.setValue(value);
            if (getValue() instanceof BigDecimal decimal && !within(decimal)) {
                throw new IllegalArgumentException("숫자가 허용 범위를 넘었습니다.");
            }
        }
    }
}
