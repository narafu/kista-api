package com.kista.api.app;

import com.kista.shared.platform.security.ConsentBlock;
import com.kista.shared.platform.security.SecurityRoutePolicy;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AuthorizeHttpRequestsConfigurer;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.stream.Stream;

// root 프로세스(kista-web·kista-worker) 고유 공개/인증 라우트 규칙 — platform.security.SecurityConfig가
// 공통 규칙(/api/internal/**, /api/admin/**) 뒤에 이 정책을 적용한다. 여기에는 공개 경로와 승인 전 사용자가 쓰는 경로만 적는다 —
// 적지 않은 경로는 SecurityConfig의 마지막 규칙(로그인+승인)이 받으므로 규칙 순서에 기대지 않고,
// /api/auth 아래에 새 핸들러가 생겨도 기본이 인증·승인 필요다.
@Component
public class RootSecurityPolicy implements SecurityRoutePolicy {

    private static final PathPatternRequestMatcher.Builder PATHS = PathPatternRequestMatcher.withDefaults();
    // 공개 읽기 경로 — permitAll 등록과 JwtAuthFilter 무효 토큰 익명 통과 판정이 같은 인스턴스를 쓴다
    static final RequestMatcher CLIENT_ERRORS = PATHS.matcher(HttpMethod.POST, "/api/client-errors"); // UI 오류 리포트 — 로그인 전 화면도 호출 가능해야 함
    static final RequestMatcher MARKET = PATHS.matcher(HttpMethod.GET, "/api/market/**"); // 비인증 대시보드용 공개 엔드포인트
    static final RequestMatcher META = PATHS.matcher(HttpMethod.GET, "/api/meta"); // enum SSOT — 레이아웃 로드 시 인증 불필요
    // 로그아웃 — 만료·차단 AT가 실려도 컨트롤러까지 가서 RT를 지운다(AT는 컨트롤러가 직접 파싱, 실패하면 RT만 삭제)
    static final RequestMatcher LOGOUT = PATHS.matcher(HttpMethod.POST, "/api/auth/logout");

    // 약관 동의 없이 쓰는 경로(공통) — 공개 경로, 토큰 갱신·로그아웃, 동의 화면. 늘리면 동의 없이 쓰는 범위가 넓어진다
    private static final List<RequestMatcher> CONSENT_COMMON = List.of(CLIENT_ERRORS, MARKET, META, LOGOUT,
            PATHS.matcher(HttpMethod.POST, "/api/auth/kakao/callback"),
            PATHS.matcher(HttpMethod.POST, "/api/auth/refresh"),
            PATHS.matcher(HttpMethod.GET, "/api/auth/me"),
            PATHS.matcher(HttpMethod.PUT, "/api/auth/consents/*"));
    // 동의 전 신규 — 가입 취소만. 탈퇴(DELETE /me)는 회원이 된 뒤의 절차라 열지 않는다
    private static final List<RequestMatcher> CONSENT_SIGNUP = List.of(
            PATHS.matcher(HttpMethod.DELETE, "/api/auth/signup"));
    // 동의 기한이 지난 기존 회원 — 자동 주문은 계속 나가므로 전략을 멈추고 탈퇴하는 데 필요한 것만
    private static final List<RequestMatcher> CONSENT_OVERDUE = List.of(
            PATHS.matcher(HttpMethod.DELETE, "/api/auth/me"),
            PATHS.matcher(HttpMethod.GET, "/api/accounts"),
            PATHS.matcher(HttpMethod.GET, "/api/trading-cycles"),
            PATHS.matcher(HttpMethod.PATCH, "/api/trading-cycles/*/pause"),
            PATHS.matcher(HttpMethod.DELETE, "/api/trading-cycles/*/execute"),
            PATHS.matcher(HttpMethod.DELETE, "/api/fcm/tokens/*"),
            PATHS.matcher(HttpMethod.DELETE, "/api/fcm/installations/*")); // 핸들러는 푸시 설치 ID 전환 배포가 추가한다

    @Override
    public void contribute(AuthorizeHttpRequestsConfigurer<HttpSecurity>.AuthorizationManagerRequestMatcherRegistry registry) {
        registry.requestMatchers(CLIENT_ERRORS).permitAll();
        // 토큰 없이 불러야 하는 인증 경로 — 로그인·갱신(RT 쿠키)·로그아웃
        registry.requestMatchers(HttpMethod.POST, "/api/auth/kakao/callback", "/api/auth/refresh").permitAll();
        registry.requestMatchers(LOGOUT).permitAll();
        // DevAuthController(local 프로파일 전용) — 그 밖의 프로파일에는 핸들러가 없어 404
        registry.requestMatchers(HttpMethod.POST, "/api/auth/dev-*", "/api/auth/dev-approve/*").permitAll();
        registry.requestMatchers(MARKET, META).permitAll();
        // 로그인만 하면 되는 경로 — 승인 대기·반려 화면, 약관 동의·가입 취소, 로그아웃의 푸시 토큰 정리, 탈퇴가 쓴다. 나머지는 승인된 계정만 쓴다
        registry.requestMatchers("/api/auth/me").authenticated();
        registry.requestMatchers(HttpMethod.POST, "/api/auth/approval-requests").authenticated();
        registry.requestMatchers(HttpMethod.PUT, "/api/auth/consents/*").authenticated();
        registry.requestMatchers(HttpMethod.DELETE, "/api/auth/signup").authenticated();
        registry.requestMatchers("/api/settings/telegram").authenticated();
        registry.requestMatchers(HttpMethod.PATCH, "/api/settings/notification-channel").authenticated();
        registry.requestMatchers(HttpMethod.DELETE, "/api/fcm/tokens/*").authenticated();
        registry.requestMatchers(HttpMethod.DELETE, "/api/fcm/installations/*").authenticated();
    }

    // 로그인·갱신은 넣지 않는다 — 무효 토큰은 계속 401(TOKEN_* body). 로그아웃은 401이면 RT가 DB에 남으므로 넣는다
    @Override
    public List<RequestMatcher> anonymousFallbackMatchers() {
        return List.of(CLIENT_ERRORS, MARKET, META, LOGOUT);
    }

    @Override
    public List<RequestMatcher> consentExemptMatchers(ConsentBlock block) {
        return Stream.concat(CONSENT_COMMON.stream(), switch (block) {
            case SIGNUP -> CONSENT_SIGNUP.stream();
            case OVERDUE -> CONSENT_OVERDUE.stream();
        }).toList();
    }
}
