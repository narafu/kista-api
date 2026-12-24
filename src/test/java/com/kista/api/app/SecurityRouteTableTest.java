package com.kista.api.app;

import com.kista.shared.support.FixedClockTestConfig;
import com.kista.shared.platform.security.InternalTokenAuthFilter;
import com.kista.shared.platform.security.JwtAuthFilter;
import com.kista.shared.platform.security.SecurityConfig;
import com.kista.shared.platform.security.TokenBlacklistPort;
import com.tngtech.archunit.core.domain.JavaClass;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.stereotype.Controller;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.util.ReflectionUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.Function;

import static com.kista.shared.support.WebMvcTestSupport.adminToken;
import static com.kista.shared.support.WebMvcTestSupport.userTokenWithRole;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

// 운영 보안 정책(SecurityConfig + RootSecurityPolicy + 두 인증 필터)을 실제 핸들러 전부에 대어 본 라우트 표 — 401/403의 SSOT.
// main의 모든 컨트롤러 매핑을 읽어 경로마다 기대 규칙(공개·내부 토큰·관리자·로그인)을 정하고, 익명·USER·ADMIN·내부 토큰 요청의 결과를 확인한다.
// 새 경로는 따로 적지 않아도 이 표에 들어온다: /api/admin/** 밖이면 로그인 필요로 기대하고, 공개 와일드카드(GET /api/market/** 등)에 걸려
// 공개가 되면 PUBLIC_ENDPOINTS에 없다는 이유로 실패한다 — 공개 경로를 늘리는 것은 이 목록을 고치는 결정이다.
// 컨트롤러 슬라이스는 Boot 기본 Security로 돌아 운영 정책을 보지 않으므로 엔드포인트별 401/403은 여기서만 검증한다(지침서 07 2-4)
@WebMvcTest(SecurityRouteTableTest.ProbeController.class)
@Import({SecurityConfig.class, RootSecurityPolicy.class, JwtAuthFilter.class, FixedClockTestConfig.class, InternalTokenAuthFilter.class,
        SecurityRouteTableTest.ProbeController.class})
@TestPropertySource(properties = "internal.api.token=" + SecurityRouteTableTest.INTERNAL_TOKEN)
@Execution(ExecutionMode.SAME_THREAD)
class SecurityRouteTableTest {

    static final String INTERNAL_TOKEN = "route-table-internal-token";
    private static final String INTERNAL_TOKEN_HEADER = "X-Internal-Token";
    private static final String PATH_VARIABLE_VALUE = "00000000-0000-0000-0000-000000000001"; // UUID 경로 변수 자리 — 인가 규칙은 경로 변수 값을 보지 않는다

    // 익명으로 열리는 엔드포인트 전부("METHOD 경로 패턴", dev-*는 local 프로파일 전용) — 늘리면 공개 범위가 넓어지므로 리뷰 대상이다
    private static final Set<String> PUBLIC_ENDPOINTS = Set.of(
            "POST /api/auth/kakao/callback",
            "POST /api/auth/refresh",
            "POST /api/auth/logout",
            "POST /api/auth/dev-token",
            "POST /api/auth/dev-admin-token",
            "POST /api/auth/dev-e2e-token",
            "POST /api/auth/dev-approve/{userId}",
            "POST /api/client-errors",
            "GET /api/meta",
            "GET /api/market/candles",
            "GET /api/market/fear-greed",
            "GET /api/market/holidays",
            "GET /api/market/session"
    );

    // 승인 전(대기·반려) 사용자에게 여는 로그인 필요 경로 전부 — 승인 화면·로그아웃·탈퇴가 쓰는 것만. 늘리면 승인 절차를 우회할 수 있다
    private static final Set<String> UNAPPROVED_ENDPOINTS = Set.of(
            "GET /api/auth/me",
            "DELETE /api/auth/me",
            "POST /api/auth/approval-requests",
            "PUT /api/auth/consents/{version}",
            "DELETE /api/auth/signup",
            "PUT /api/settings/telegram",
            "DELETE /api/settings/telegram",
            "PATCH /api/settings/notification-channel",
            "DELETE /api/fcm/tokens/{token}",
            "DELETE /api/fcm/installations/{fid}"
    );

    // 약관 동의가 없어 막힌 사용자에게 여는 경로 전부(공개 경로 제외) — 늘리면 동의 없이 쓰는 범위가 넓어진다
    private static final Set<String> SIGNUP_BLOCKED_ENDPOINTS = Set.of(
            "GET /api/auth/me",
            "PUT /api/auth/consents/{version}",
            "DELETE /api/auth/signup"
    );
    private static final Set<String> OVERDUE_ENDPOINTS = Set.of(
            "GET /api/auth/me",
            "PUT /api/auth/consents/{version}",
            "DELETE /api/auth/me",
            "GET /api/accounts",
            "GET /api/trading-cycles",
            "PATCH /api/trading-cycles/{id}/pause",
            "DELETE /api/trading-cycles/{id}/execute",
            "DELETE /api/fcm/tokens/{token}",
            "DELETE /api/fcm/installations/{fid}"
    );

    enum Rule { PUBLIC, INTERNAL, ADMIN, USER }

    record Endpoint(HttpMethod method, String pattern, String handler) {
        String key() { return method.name() + " " + pattern; }

        String samplePath() { return pattern.replaceAll("\\{[^}]+}", PATH_VARIABLE_VALUE).replace("/**", "/x"); }

        Rule expectedRule() {
            if (pattern.startsWith("/api/internal/")) return Rule.INTERNAL;
            if (pattern.startsWith("/api/admin/")) return Rule.ADMIN;
            return PUBLIC_ENDPOINTS.contains(key()) ? Rule.PUBLIC : Rule.USER;
        }
    }

    @Autowired MockMvc mockMvc;
    @Autowired RequestMappingHandlerMapping handlerMapping;
    @MockitoBean JwtDecoder jwtDecoder; // JwtAuthFilter 의존성 — 약관 동의 표만 Bearer 헤더를 싣는다
    @MockitoBean TokenBlacklistPort tokenBlacklistPort;

    // 슬라이스가 뜨려면 컨트롤러가 하나 있어야 한다 — 운영 경로와 겹치지 않는 경로만 둔다
    @RestController
    static class ProbeController {
        @GetMapping("/route-table-probe")
        String probe() { return "probe"; }
    }

    @Test
    void every_endpoint_gets_the_rule_its_path_implies() throws Exception {
        List<Endpoint> endpoints = mainEndpoints();
        List<String> mismatches = new ArrayList<>();

        for (Endpoint endpoint : endpoints) {
            Rule rule = endpoint.expectedRule();
            check(mismatches, endpoint, "익명", req -> req, rule == Rule.PUBLIC ? Outcome.PASS : Outcome.UNAUTHORIZED);
            check(mismatches, endpoint, "USER", req -> req.with(authentication(userTokenWithRole(UUID.randomUUID()))),
                    switch (rule) {
                        case INTERNAL -> Outcome.UNAUTHORIZED; // 내부 필터가 토큰 헤더부터 본다
                        case ADMIN -> Outcome.FORBIDDEN;
                        case PUBLIC, USER -> Outcome.PASS;
                    });
            check(mismatches, endpoint, "승인 전", req -> req.with(authentication(unapprovedToken())),
                    switch (rule) {
                        case INTERNAL -> Outcome.UNAUTHORIZED;
                        case ADMIN -> Outcome.FORBIDDEN;
                        case PUBLIC -> Outcome.PASS;
                        case USER -> UNAPPROVED_ENDPOINTS.contains(endpoint.key()) ? Outcome.PASS : Outcome.FORBIDDEN;
                    });
            if (rule == Rule.ADMIN) {
                check(mismatches, endpoint, "ADMIN", req -> req.with(authentication(adminToken(UUID.randomUUID()))), Outcome.PASS);
            }
            if (rule == Rule.INTERNAL) {
                check(mismatches, endpoint, "내부 토큰", req -> req.header(INTERNAL_TOKEN_HEADER, INTERNAL_TOKEN), Outcome.PASS);
                check(mismatches, endpoint, "틀린 내부 토큰", req -> req.header(INTERNAL_TOKEN_HEADER, "wrong"), Outcome.UNAUTHORIZED);
                check(mismatches, endpoint, "ADMIN", req -> req.with(authentication(adminToken(UUID.randomUUID()))), Outcome.UNAUTHORIZED);
            }
        }

        assertThat(mismatches).as("라우트 규칙과 다른 인가 결과").isEmpty();
    }

    // 약관 동의가 없는 ACTIVE 관리자 — 역할·승인으로는 다 열리므로 막히는 이유는 동의뿐이다. /api/internal/**은 이 토큰을 쓰지 않는다
    @Test
    void consent_blocked_token_reaches_only_listed_endpoints() throws Exception {
        when(jwtDecoder.decode("signup")).thenReturn(consentToken("SIGNUP", null));
        when(jwtDecoder.decode("overdue")).thenReturn(consentToken("EXISTING", Instant.EPOCH));
        List<String> mismatches = new ArrayList<>();

        for (Endpoint endpoint : mainEndpoints()) {
            if (endpoint.expectedRule() == Rule.INTERNAL) continue;
            boolean open = endpoint.expectedRule() == Rule.PUBLIC;
            // dev-* 로그인은 토큰 없이 부른다 — 동의가 필요한 토큰을 실어 보낼 일이 없어 열지 않는다
            if (endpoint.pattern().startsWith("/api/auth/dev-")) continue;
            check(mismatches, endpoint, "동의 전 신규", req -> req.header("Authorization", "Bearer signup"),
                    open || SIGNUP_BLOCKED_ENDPOINTS.contains(endpoint.key()) ? Outcome.PASS : Outcome.FORBIDDEN);
            check(mismatches, endpoint, "동의 기한 지남", req -> req.header("Authorization", "Bearer overdue"),
                    open || OVERDUE_ENDPOINTS.contains(endpoint.key()) ? Outcome.PASS : Outcome.FORBIDDEN);
        }

        assertThat(mismatches).as("약관 동의 차단과 다른 결과").isEmpty();
    }

    private static Jwt consentToken(String consent, Instant dueAt) {
        Jwt.Builder token = Jwt.withTokenValue("at").header("alg", "ES256").subject(UUID.randomUUID().toString()).jti("jti")
                .issuedAt(Instant.now()).claim("role", "ADMIN").claim("status", "ACTIVE").claim("consent", consent);
        if (dueAt != null) token.claim("consentDueAt", dueAt.getEpochSecond());
        return token.build();
    }

    // 표의 규칙마다 실제 엔드포인트가 있어야 스캔이 비지 않았다는 증거가 된다 — 공개 목록에 없어진 경로가 남는 것도 막는다
    @Test
    void route_table_covers_every_rule_and_lists_only_existing_public_endpoints() {
        List<Endpoint> endpoints = mainEndpoints();
        Set<String> keys = new TreeSet<>();
        endpoints.forEach(e -> keys.add(e.key()));

        assertThat(keys).containsAll(PUBLIC_ENDPOINTS).containsAll(UNAPPROVED_ENDPOINTS)
                .containsAll(SIGNUP_BLOCKED_ENDPOINTS).containsAll(OVERDUE_ENDPOINTS);
        assertThat(endpoints).extracting(Endpoint::expectedRule).contains(Rule.values());
    }

    // 공통 permitAll(에러·actuator·문서)과, 아직 없는 경로가 어느 규칙에 떨어지는지 — 핸들러가 없어도 인가는 먼저 판정된다
    @Test
    void framework_paths_are_open_and_unknown_paths_fall_to_the_nearest_rule() throws Exception {
        List<String> mismatches = new ArrayList<>();
        for (String open : List.of("/error", "/actuator/health", "/swagger-ui/index.html", "/swagger-ui.html", "/api-docs", "/api-docs/root")) {
            check(mismatches, new Endpoint(HttpMethod.GET, open, "framework"), "익명", req -> req, Outcome.PASS);
        }
        check(mismatches, new Endpoint(HttpMethod.GET, "/api/new-feature", "없음"), "익명", req -> req, Outcome.UNAUTHORIZED);
        check(mismatches, new Endpoint(HttpMethod.POST, "/api/market/new-feature", "없음"), "익명", req -> req, Outcome.UNAUTHORIZED); // 공개는 GET만
        check(mismatches, new Endpoint(HttpMethod.GET, "/api/auth/new-feature", "없음"), "익명", req -> req, Outcome.UNAUTHORIZED);
        check(mismatches, new Endpoint(HttpMethod.GET, "/api/auth/refresh", "없음"), "익명", req -> req, Outcome.UNAUTHORIZED); // 공개는 POST만
        check(mismatches, new Endpoint(HttpMethod.GET, "/api/admin/new-feature", "없음"), "USER",
                req -> req.with(authentication(userTokenWithRole(UUID.randomUUID()))), Outcome.FORBIDDEN);
        check(mismatches, new Endpoint(HttpMethod.GET, "/api/internal/new-feature", "없음"), "익명", req -> req, Outcome.UNAUTHORIZED);
        check(mismatches, new Endpoint(HttpMethod.GET, "/no-api-prefix", "없음"), "익명", req -> req, Outcome.UNAUTHORIZED);

        assertThat(mismatches).isEmpty();
    }

    // JwtAuthFilter가 status가 ACTIVE가 아닌 AT에 붙이는 권한과 같은 인증
    private static UsernamePasswordAuthenticationToken unapprovedToken() {
        return new UsernamePasswordAuthenticationToken(UUID.randomUUID(), null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"), new SimpleGrantedAuthority(JwtAuthFilter.UNAPPROVED)));
    }

    // 인가를 통과했는지만 본다 — 통과하면 핸들러가 없는 슬라이스라 404(경로 없음)·405가 난다
    private enum Outcome {
        PASS, UNAUTHORIZED, FORBIDDEN;

        static Outcome of(int status) {
            return switch (status) {
                case 401 -> UNAUTHORIZED;
                case 403 -> FORBIDDEN;
                default -> PASS;
            };
        }
    }

    private void check(List<String> mismatches, Endpoint endpoint, String caller,
                       Function<MockHttpServletRequestBuilder, MockHttpServletRequestBuilder> withCaller, Outcome expected) throws Exception {
        int status = mockMvc.perform(withCaller.apply(request(endpoint.method(), endpoint.samplePath())))
                .andReturn().getResponse().getStatus();
        if (Outcome.of(status) != expected) {
            mismatches.add("%s (%s, %s): 기대 %s, 실제 %d".formatted(endpoint.key(), endpoint.handler(), caller, expected, status));
        }
    }

    // main 소스의 컨트롤러 매핑 전부 — 실제 RequestMappingHandlerMapping이 클래스·메서드 매핑을 합치는 규칙 그대로 쓴다
    private List<Endpoint> mainEndpoints() {
        Method getMapping = ReflectionUtils.findMethod(RequestMappingHandlerMapping.class, "getMappingForMethod", Method.class, Class.class);
        ReflectionUtils.makeAccessible(getMapping);

        // CaddyRoutingTest·ListEnvelopeContractTest와 같은 수집 — ArchUnit은 @Profile·역할 조건을 보지 않아 local 전용 컨트롤러도 들어온다
        List<Class<?>> controllers = new ClassFileImporter()
                .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                .importPackages("com.kista")
                .stream()
                .filter(javaClass -> javaClass.isMetaAnnotatedWith(Controller.class))
                .<Class<?>>map(JavaClass::reflect)
                .toList();

        List<Endpoint> endpoints = new ArrayList<>();
        for (Class<?> type : controllers) {
            for (Method method : ReflectionUtils.getUniqueDeclaredMethods(type, ReflectionUtils.USER_DECLARED_METHODS)) {
                RequestMappingInfo info = (RequestMappingInfo) ReflectionUtils.invokeMethod(getMapping, handlerMapping, method, type);
                if (info == null || info.getPathPatternsCondition() == null) {
                    continue;
                }
                Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
                for (String pattern : info.getPathPatternsCondition().getPatternValues()) {
                    for (RequestMethod requestMethod : methods.isEmpty() ? Set.of(RequestMethod.GET) : methods) {
                        endpoints.add(new Endpoint(requestMethod.asHttpMethod(), pattern, type.getSimpleName() + "." + method.getName()));
                    }
                }
            }
        }
        assertThat(endpoints).as("main 컨트롤러 매핑").hasSizeGreaterThan(50);
        return endpoints;
    }

}
