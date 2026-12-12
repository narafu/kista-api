package com.kista.platform;

import com.kista.platform.crypto.AccountNoHasher;
import com.kista.platform.crypto.AesCryptoService;
import com.kista.platform.internalapi.InternalApiProperties;
import com.kista.platform.metrics.MetricsConfig;
import com.kista.platform.openapi.NullMarkedRecordModelConverter;
import com.kista.platform.persistence.JpaAuditingConfig;
import com.kista.platform.persistence.KistaFlywayConfig;
import com.kista.platform.redis.RedisPubSubConfig;
import com.kista.platform.role.KistaRole;
import com.kista.platform.role.RoleRoutingGuard;
import com.kista.platform.scheduling.SchedulerJobRunner;
import com.kista.platform.scheduling.SchedulerLockService;
import com.kista.platform.security.InternalTokenAuthFilter;
import com.kista.platform.security.JwtAuthFilter;
import com.kista.platform.security.JwtDecoderConfig;
import com.kista.platform.security.RedisTokenBlacklistReader;
import com.kista.platform.security.SecurityConfig;
import com.kista.platform.security.TokenBlacklistPort;
import com.kista.platform.telegram.TelegramConfig;
import com.kista.platform.telegram.TelegramProperties;
import com.kista.platform.web.ErrorCodeOpenApiCustomizer;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigureOrder;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.util.List;

// :shared 인프라 빈 등록 — 앱은 web·엔진 모듈만 컴포넌트 스캔하고 shared 모듈(platform·kernel·contract)은 스캔하지 않는다.
// HIGHEST_PRECEDENCE: Boot 자동구성의 @ConditionalOnMissingBean(기본 SecurityFilterChain·JwtDecoder 등)보다
// 먼저 평가돼야 기본 빈이 함께 등록되지 않는다(컨텍스트 로드 테스트가 SecurityFilterChain 1개를 단언)
// InternalApiProperties 등록 — internal.api.token @NotBlank 기동 검증(FIDA 수신 X-Internal-Token)
@AutoConfiguration
@AutoConfigureOrder(Ordered.HIGHEST_PRECEDENCE)
@EnableConfigurationProperties({TelegramProperties.class, InternalApiProperties.class})
@Import({
        SecurityConfig.class, JwtDecoderConfig.class, JwtAuthFilter.class, InternalTokenAuthFilter.class,
        RedisPubSubConfig.class, TelegramConfig.class, MetricsConfig.class,
        AesCryptoService.class, AccountNoHasher.class, SchedulerJobRunner.class, SchedulerLockService.class,
        JpaAuditingConfig.class, KistaFlywayConfig.class, NullMarkedRecordModelConverter.class, PlatformJsonConfig.class,
        ErrorCodeOpenApiCustomizer.class,
})
public class PlatformAutoConfiguration {

    // 블랙리스트 읽기 포트 — 앱에 TokenBlacklistPort 빈이 없을 때만(trading-core) 올린다. root는 쓰기를 더한 user.RedisBlacklistAdapter가 있다
    @Bean
    @ConditionalOnMissingBean(TokenBlacklistPort.class)
    RedisTokenBlacklistReader redisTokenBlacklistReader(StringRedisTemplate redisTemplate) {
        return new RedisTokenBlacklistReader(redisTemplate);
    }

    // role과 맞지 않는 요청 거절 가드 — MVC 핸들러 매핑이 있는 서블릿 앱에만(보안 체인 앞에서 동작)
    @Bean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    RoleRoutingGuard roleRoutingGuard(Environment env, List<RequestMappingHandlerMapping> mappings) {
        return new RoleRoutingGuard(KistaRole.parse(env.getProperty(KistaRole.PROPERTY)), mappings);
    }
}
