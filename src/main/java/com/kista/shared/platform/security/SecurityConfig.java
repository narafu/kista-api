package com.kista.shared.platform.security;

import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authorization.AuthenticatedAuthorizationManager;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.util.Assert;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

@Configuration
@EnableWebSecurity
@RequiredArgsConstructor
public class SecurityConfig {

    @Value("${cors.allowed-origins}")
    private String allowedOrigins; // 쉼표 구분 허용 origin 목록 (ex: https://kista-ui.vercel.app) — 기본값 없음, 누락 시 기동 실패

    private final JwtAuthFilter jwtFilter;
    private final InternalTokenAuthFilter internalTokenFilter;

    // 규칙은 첫 매치 우선이라 순서가 인가 결과를 결정한다:
    // 공통 permitAll → /api/internal/** → /api/admin/** → 셸 기여 정책(SecurityRoutePolicy) → anyRequest() 로그인+승인.
    // 셸 정책을 내부/관리자 규칙 뒤에 두어, 정책이 실수로 /api/admin/**·/api/internal/**을 permitAll로 뚫는 사고를 구조적으로 막는다
    // (root 셸의 기존 라우트는 어느 것도 이 두 경로와 겹치지 않아 순서 변경이 기존 인가 결과를 바꾸지 않는다)
    @Bean
    public SecurityFilterChain filterChain(HttpSecurity http, ObjectProvider<SecurityRoutePolicy> policies) throws Exception {
        return http
                .cors(cors -> cors.configurationSource(corsConfigurationSource()))
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> {
                    auth.requestMatchers("/error").permitAll();
                    // actuator·문서는 인증 없이 열되, 운영(application-prod.yml)은 actuator 웹 노출을 health로 줄이고 springdoc을 꺼서
                    // 핸들러 자체가 없다(404). 로컬은 Prometheus(infra/prometheus)·kista-ui fetch-spec이 토큰 없이 읽는다.
                    // Caddy 스니펫(deploy/server/caddy/kista-api.caddy)도 health 밖의 /actuator와 문서 경로를 404로 막는다
                    auth.requestMatchers("/actuator/**").permitAll();
                    auth.requestMatchers("/swagger-ui/**", "/api-docs/**", "/swagger-ui.html").permitAll();
                    auth.requestMatchers("/api/internal/**").hasRole("INTERNAL");
                    auth.requestMatchers("/api/admin/**").hasRole("ADMIN");
                    // 프로세스 고유 라우트 규칙 — 앱셸(root web)이 SecurityRoutePolicy 빈으로 기여, 없으면 빈 스트림
                    policies.orderedStream().forEach(policy -> policy.contribute(auth));
                    // 승인되지 않은 계정(UNAPPROVED)은 정책이 따로 연 경로 말고는 403 — 새 경로도 기본이 승인 필요다
                    auth.anyRequest().access(AuthorizationManagers.allOf(
                            AuthenticatedAuthorizationManager.authenticated(),
                            AuthorizationManagers.not(AuthorityAuthorizationManager.hasAuthority(JwtAuthFilter.UNAPPROVED))));
                })
                // 실행 순서는 JwtAuthFilter → InternalTokenAuthFilter다(아래 두 줄이 jwt를 internal 앞에 끼운다).
                // 내부 호출은 Bearer 없이 와서 JWT 필터를 그대로 지나고, 내부 필터는 /api/internal/** 밖에서 건너뛴다
                .addFilterBefore(internalTokenFilter, UsernamePasswordAuthenticationFilter.class)
                .addFilterBefore(jwtFilter, InternalTokenAuthFilter.class)
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint((req, res, e) ->
                                res.sendError(HttpServletResponse.SC_UNAUTHORIZED, "Unauthorized"))
                )
                .build();
    }

    private CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        List<String> origins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(s -> !s.isEmpty())
                .toList();
        // 빈값이면 브라우저 요청이 전부 CORS 거부되므로 filterChain 빈 생성 단계에서 기동 실패시킨다
        Assert.notEmpty(origins, "cors.allowed-origins가 비어 있음 — CORS_ALLOWED_ORIGINS 설정 필요");
        config.setAllowedOrigins(origins);
        config.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(List.of("Authorization", "Content-Type"));
        config.setAllowCredentials(true);
        config.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    // JwtAuthFilter가 서블릿 필터 체인에 중복 등록되지 않도록 비활성화
    @Bean
    public FilterRegistrationBean<JwtAuthFilter> jwtFilterRegistration(JwtAuthFilter filter) {
        FilterRegistrationBean<JwtAuthFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }

    // InternalTokenAuthFilter도 서블릿 필터 체인 중복 등록 비활성화
    @Bean
    public FilterRegistrationBean<InternalTokenAuthFilter> internalFilterRegistration(InternalTokenAuthFilter filter) {
        FilterRegistrationBean<InternalTokenAuthFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }
}
