package com.kista.shared.platform;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.JsonParser;
import tools.jackson.core.JsonToken;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.BeanDescription;
import tools.jackson.databind.DeserializationConfig;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.deser.ValueDeserializerModifier;
import tools.jackson.databind.deser.std.DelegatingDeserializer;
import tools.jackson.databind.module.SimpleModule;

import java.util.Set;

// 전역 JSON 직렬화 설정 — PlatformAutoConfiguration이 @Import하고, 자동구성을 로드하지 않는 @WebMvcTest 슬라이스도 직접 @Import한다
@Configuration(proxyBeanMethods = false)
public class PlatformJsonConfig {

    // 전역 BigDecimal 직렬화를 plain number로 — 1E+2 → 100, 5E-7 → 0.0000005 (과학 표기 방지, JSON은 number 토큰 유지)
    @Bean
    public JsonMapperBuilderCustomizer plainBigDecimalCustomizer() {
        return builder -> builder.enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN);
    }

    // 정수 칸에 소수가 오면 400 — Jackson 기본(ACCEPT_FLOAT_AS_INT)은 2.5를 2로 잘라 조용히 저장한다.
    // 2.0처럼 소수부가 0인 값은 그대로 받는다(정수로 보내는 클라이언트·외부 연동과 호환). 문자열·null 처리 등 나머지는 기본 역직렬화기 그대로다
    @Bean
    public JsonMapperBuilderCustomizer rejectFractionalIntegerCustomizer() {
        return builder -> builder.addModule(new SimpleModule("reject-fractional-integer")
                .setDeserializerModifier(new ValueDeserializerModifier() {
                    @Override
                    public ValueDeserializer<?> modifyDeserializer(DeserializationConfig config, BeanDescription.Supplier beanDesc,
                                                                   ValueDeserializer<?> deserializer) {
                        return INTEGRAL_TYPES.contains(beanDesc.getBeanClass()) ? new RejectFractional(deserializer) : deserializer;
                    }
                }));
    }

    private static final Set<Class<?>> INTEGRAL_TYPES = Set.of(
            Integer.class, int.class, Long.class, long.class, Short.class, short.class);

    // 소수부가 있는 숫자 토큰만 거절하고 나머지는 원래 역직렬화기에 맡긴다
    static final class RejectFractional extends DelegatingDeserializer {

        RejectFractional(ValueDeserializer<?> delegatee) {
            super(delegatee);
        }

        @Override
        protected ValueDeserializer<?> newDelegatingInstance(ValueDeserializer<?> newDelegatee) {
            return new RejectFractional(newDelegatee);
        }

        @Override
        public Object deserialize(JsonParser p, DeserializationContext ctxt) {
            if (p.currentToken() == JsonToken.VALUE_NUMBER_FLOAT && p.getDecimalValue().stripTrailingZeros().scale() > 0) {
                return ctxt.handleWeirdNumberValue(handledType(), p.getNumberValue(), "정수 칸에 소수를 넣을 수 없습니다.");
            }
            return super.deserialize(p, ctxt);
        }
    }
}
