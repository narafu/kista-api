package com.kista.shared.platform.security;

import com.kista.shared.platform.web.ErrorCode;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

@Slf4j
@Component
@RequiredArgsConstructor
public class JwtAuthFilter extends OncePerRequestFilter {

    // platform은 user 모듈 enum을 모른다 — JwtIssuerService가 발급하는 UserRole·UserStatus 이름과 같아야 한다
    private static final String ADMIN_ROLE = "ADMIN";
    private static final String ACTIVE_STATUS = "ACTIVE";
    // 승인된(ACTIVE) 계정이 아닌 AT에 붙이는 권한 — SecurityConfig의 마지막 규칙이 이 권한을 거절한다
    public static final String UNAPPROVED = "UNAPPROVED";

    // 약관 동의 클레임 — JwtIssuerService가 동의가 필요한 사용자의 AT에만 싣는다
    public static final String CONSENT_CLAIM = "consent";            // SIGNUP|EXISTING
    public static final String CONSENT_DUE_AT_CLAIM = "consentDueAt"; // 동의 기한(epoch 초) — EXISTING만
    private static final String CONSENT_SIGNUP = "SIGNUP";
    // ProblemDetail 응답 본문 — ProblemDetailExceptionHandler와 같은 필드
    private static final String CONSENT_REQUIRED_BODY = """
            {"type":"about:blank","title":"Consent Required","status":403,"detail":"약관에 동의해야 이용할 수 있습니다.","code":"%s"}"""
            .formatted(ErrorCode.CONSENT_REQUIRED.name());

    private final JwtDecoder jwtDecoder;
    private final TokenBlacklistPort tokenBlacklistPort; // Redis 블랙리스트 체크 (포트 역전 — user/trading 각자 구현)
    private final ObjectProvider<SecurityRoutePolicy> policies; // 무효 토큰을 익명으로 통과시킬 공개 경로, 동의 없이 쓰는 경로 공급원
    private final Clock clock; // 동의 기한 판정 — 테스트에서 Clock.fixed 주입

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String token = extractBearerToken(request);
        if (token != null && !authenticate(token, request, response)) {
            return;
        }
        filterChain.doFilter(request, response); // try 밖 — 하위 체인 예외를 인증 실패(401)로 삼키지 않는다
    }

    // 토큰 검증 후 SecurityContext 설정 — 체인을 계속 진행하면 true, 401·503을 이미 썼으면 false.
    // 무효 토큰이라도 공개 경로(anonymousFallbackMatchers)면 컨텍스트를 비우고 익명으로 진행한다 —
    // 만료 AT 쿠키가 남은 비로그인 사용자가 공개 API에서 401(→UI 강제 로그아웃)을 받지 않게
    private boolean authenticate(String token, HttpServletRequest request, HttpServletResponse response) throws IOException {
        try {
            Jwt jwt = jwtDecoder.decode(token);
            UUID userId = UUID.fromString(jwt.getSubject()); // sub 클레임 = 사용자 UUID

            // jti 블랙리스트 체크 (로그아웃된 AT) → userId 블랙리스트 체크 (탈퇴)
            String jti = jwt.getId();
            if ((jti != null && tokenBlacklistPort.isJtiBlacklisted(jti)) || tokenBlacklistPort.isBlacklisted(userId)) {
                log.debug("[userId={}] 블랙리스트 차단: jti={}", userId, jti);
                return anonymousFallback(request) || reject(response, HttpServletResponse.SC_UNAUTHORIZED,
                        "{\"error\":\"TOKEN_BLACKLISTED\",\"message\":\"로그아웃된 토큰입니다. 다시 로그인해 주세요.\"}");
            }

            // 클레임(role·status) 변경 이전 발급 AT 차단 — 강등/승격/승인/반려 즉시 반영 (UI refresh가 DB 값으로 새 AT 발급)
            // iat 없는 구버전 AT는 발급 시점 확인 불가 → 보수적으로 차단
            Instant claimsChangedAt = tokenBlacklistPort.claimsChangedAt(userId);
            if (claimsChangedAt != null
                    && (jwt.getIssuedAt() == null || jwt.getIssuedAt().isBefore(claimsChangedAt))) {
                log.debug("[userId={}] stale claims AT 차단: iat={}, claimsChangedAt={}", userId, jwt.getIssuedAt(), claimsChangedAt);
                return anonymousFallback(request) || reject(response, HttpServletResponse.SC_UNAUTHORIZED,
                        "{\"error\":\"TOKEN_STALE_ROLE\",\"message\":\"계정 상태 또는 권한이 변경되었습니다. 다시 로그인해 주세요.\"}");
            }

            // 약관 동의가 필요하면 정책이 열어 둔 경로 말고는 막는다 — 관리자도 같다
            ConsentBlock block = consentBlock(jwt);
            if (block != null && !matchesAny(policy -> policy.consentExemptMatchers(block), request)) {
                log.debug("[userId={}] 약관 동의 필요: {}", userId, block);
                return reject(response, HttpServletResponse.SC_FORBIDDEN, MediaType.APPLICATION_PROBLEM_JSON_VALUE, CONSENT_REQUIRED_BODY);
            }

            // role claim → ROLE_* authority 변환 (claim 없으면 빈 authorities).
            // ADMIN 권한은 승인된(status=ACTIVE) 계정에만 준다 — 승인 대기·반려 상태로 남은 관리자 계정의 refresh AT가 관리자 API를 열지 않게
            String roleClaim = jwt.getClaimAsString("role");
            // 승인되지 않은 계정에는 UNAPPROVED를 더해 승인 화면이 쓰는 경로 말고는 막는다
            boolean approved = ACTIVE_STATUS.equals(jwt.getClaimAsString("status"));
            List<SimpleGrantedAuthority> authorities = new ArrayList<>();
            if (roleClaim != null && (approved || !ADMIN_ROLE.equals(roleClaim))) {
                authorities.add(new SimpleGrantedAuthority("ROLE_" + roleClaim));
            }
            if (!approved) {
                authorities.add(new SimpleGrantedAuthority(UNAPPROVED));
            }
            SecurityContextHolder.getContext().setAuthentication(
                    new UsernamePasswordAuthenticationToken(userId, null, authorities)
            );
            return true;
        } catch (DataAccessException e) {
            // 블랙리스트(Redis)를 읽지 못했다 — 통과시키지 않되 401도 아니다. 401이면 ui가 갱신 뒤 또 401을 받아 사용자를 로그아웃시킨다
            log.warn("토큰 차단 여부 확인 실패: {}", e.getMessage());
            return anonymousFallback(request) || reject(response, HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "{\"error\":\"AUTH_UNAVAILABLE\",\"message\":\"로그인 상태를 확인할 수 없습니다. 잠시 후 다시 시도해 주세요.\"}");
        } catch (Exception e) { // JwtException + NPE + IAE 등 모두 처리
            log.warn("JWT 인증 실패: {}", e.getMessage());
            if (anonymousFallback(request)) {
                return true;
            }
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return false;
        }
    }

    // 신규는 바로, 기존 회원은 기한이 지나면 막힌다. 동의 클레임이 없으면 null
    private @Nullable ConsentBlock consentBlock(Jwt jwt) {
        String consent = jwt.getClaimAsString(CONSENT_CLAIM);
        if (consent == null) return null;
        if (CONSENT_SIGNUP.equals(consent)) return ConsentBlock.SIGNUP;
        Instant dueAt = jwt.getClaimAsInstant(CONSENT_DUE_AT_CLAIM);
        return dueAt != null && Instant.now(clock).isBefore(dueAt) ? null : ConsentBlock.OVERDUE;
    }

    // 상태 코드 + 오류 코드 body(kista-ui가 error 필드를 읽음) — 항상 false(체인 중단)
    private static boolean reject(HttpServletResponse response, int status, String body) throws IOException {
        return reject(response, status, "application/json", body);
    }

    private static boolean reject(HttpServletResponse response, int status, String contentType, String body) throws IOException {
        // ASYNC(SSE 타임아웃) 재디스패치 시 응답이 이미 커밋돼 있으면 getWriter() 호출이 IllegalStateException을 던짐
        if (!response.isCommitted()) {
            response.setStatus(status);
            response.setContentType(contentType + ";charset=UTF-8");
            response.getWriter().write(body);
        }
        return false;
    }

    // 공개 경로면 컨텍스트를 비우고 true
    private boolean anonymousFallback(HttpServletRequest request) {
        boolean fallback = matchesAny(SecurityRoutePolicy::anonymousFallbackMatchers, request);
        if (fallback) {
            SecurityContextHolder.clearContext();
        }
        return fallback;
    }

    // 정책들이 기여한 매처 중 하나라도 맞는지 — OrRequestMatcher는 빈 목록에 IAE라(정책 없는 슬라이스 테스트) stream으로 판정
    private boolean matchesAny(Function<SecurityRoutePolicy, List<RequestMatcher>> matchers, HttpServletRequest request) {
        return policies.orderedStream()
                .flatMap(policy -> matchers.apply(policy).stream())
                .anyMatch(matcher -> matcher.matches(request));
    }

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        // ASYNC(타임아웃) 재처리 시에도 재인증 — 기본값(true)이면 SSE 타임아웃마다 SecurityContext가 비어 AuthorizationFilter가 접근을 거부함
        return false;
    }

    private String extractBearerToken(HttpServletRequest request) {
        String header = request.getHeader("Authorization");
        if (header != null && header.startsWith("Bearer ")) {
            return header.substring(7);
        }
        return null;
    }
}
