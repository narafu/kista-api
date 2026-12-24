package com.kista.api.user.adapter.in.web.security;

import com.kista.api.user.domain.auth.TokenConstants;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Duration;

// 불변 조건: RT 쿠키의 Secure·SameSite는 설정값(app.cookie.*)으로만 만들고 Domain을 달지 않는다 — 요청의 scheme·Host로 만들지 않는다.
// kista-ui 서버가 Caddy 내부 리스너(http://caddy:8080, X-Forwarded-Proto: http)로 호출해 받은 Set-Cookie를 브라우저에 그대로 중계하므로,
// Secure를 request.isSecure()·요청 scheme에서 가져오면 Secure가 빠진 쿠키가 브라우저로 간다(05 지침서 7절).
// server.forward-headers-strategy도 끈다 — 켜면 내부 리스너의 X-Forwarded-Proto: http가 request.isSecure()와 리다이렉트 주소에 반영된다.
// 고정 테스트: RefreshTokenCookieHelperTest, AuthControllerTokenTest(내부 리스너 http 요청)
@Component
public class RefreshTokenCookieHelper {

    private static final String COOKIE_NAME = "refresh_token";
    private static final String COOKIE_PATH = "/"; // proxy가 모든 경로에서 RT를 읽어 자동 갱신할 수 있도록

    @Value("${app.cookie.secure:true}")
    private boolean secure;

    @Value("${app.cookie.same-site:None}")
    private String sameSite;

    // 로그인 — 새 RT를 HttpOnly 쿠키로 발급
    public ResponseCookie issue(String rawRefreshToken) {
        return issue(rawRefreshToken, TokenConstants.RT_TTL);
    }

    // 갱신 — 쿠키가 RT의 남은 수명보다 오래 남지 않게 한다
    public ResponseCookie issue(String rawRefreshToken, Duration maxAge) {
        return ResponseCookie.from(COOKIE_NAME, rawRefreshToken)
                .httpOnly(true)
                .secure(secure)
                .sameSite(sameSite)
                .path(COOKIE_PATH)
                .maxAge(maxAge)
                .build();
    }

    // 로그아웃 시 쿠키 삭제 (maxAge=0)
    public ResponseCookie clear() {
        return ResponseCookie.from(COOKIE_NAME, "")
                .httpOnly(true)
                .secure(secure)
                .sameSite(sameSite)
                .path(COOKIE_PATH)
                .maxAge(0)
                .build();
    }

    // 요청 쿠키에서 rawToken 추출
    public String extract(HttpServletRequest request) {
        if (request.getCookies() == null) return null;
        for (Cookie cookie : request.getCookies()) {
            if (COOKIE_NAME.equals(cookie.getName())) return cookie.getValue();
        }
        return null;
    }
}
