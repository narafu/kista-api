package com.kista.shared.platform;

import org.springframework.boot.jackson.autoconfigure.JsonMapperBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.core.StreamWriteFeature;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.module.SimpleModule;

import java.math.BigDecimal;

// 전역 JSON 직렬화 설정 — PlatformAutoConfiguration이 @Import하고, 자동구성을 로드하지 않는 @WebMvcTest 슬라이스도 직접 @Import한다
@Configuration(proxyBeanMethods = false)
public class PlatformJsonConfig {

    // 전역 BigDecimal 직렬화를 plain number로 — 1E+2 → 100, 5E-7 → 0.0000005 (과학 표기 방지, JSON은 number 토큰 유지)
    @Bean
    public JsonMapperBuilderCustomizer plainBigDecimalCustomizer() {
        return builder -> builder.enable(StreamWriteFeature.WRITE_BIGDECIMAL_AS_PLAIN);
    }

    // 정수 칸에 소수가 오면 400 — Jackson 기본값은 2.5를 2로 잘라 조용히 저장한다.
    // 2.0도 거절한다(kista-ui·FIDA는 정수로만 보낸다)
    @Bean
    public JsonMapperBuilderCustomizer rejectFloatForIntCustomizer() {
        return builder -> builder.disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
    }

    // 자릿수가 지나치게 큰 소수는 400 — 본문은 이 매퍼, 쿼리 파라미터는 공용 advice의 바인더가 같은 기준으로 거절한다
    @Bean
    public JsonMapperBuilderCustomizer boundedDecimalCustomizer() {
        return builder -> builder.addModule(new SimpleModule("bounded-decimal")
                .addDeserializer(BigDecimal.class, new BoundedDecimals.JsonDeserializer()));
    }
}
