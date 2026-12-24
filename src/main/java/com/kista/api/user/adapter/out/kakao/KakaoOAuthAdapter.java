package com.kista.api.user.adapter.out.kakao;

import com.kista.api.user.application.port.output.KakaoOAuthPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;

import java.util.Map;

@Slf4j
@Component
@RequiredArgsConstructor
public class KakaoOAuthAdapter implements KakaoOAuthPort {

    private static final String INVALID_CODE = "카카오 로그인 정보가 만료되었거나 올바르지 않습니다.";
    private static final String REDIRECT_URI_MISMATCH = "\"KOE303\""; // 인가·토큰 요청의 redirect_uri 불일치 — 문구에 섞인 code와 헷갈리지 않게 따옴표까지 비교

    private final RestClient kakaoRestClient;
    private final KakaoProperties kakaoProperties;

    @Override
    public String exchangeCodeForToken(String code, String redirectUri) {
        if (code == null || code.isBlank()) {
            throw new IllegalArgumentException(INVALID_CODE);
        }
        MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
        body.add("grant_type", "authorization_code");
        body.add("client_id", kakaoProperties.clientId());
        body.add("redirect_uri", redirectUri);
        body.add("code", code);
        if (kakaoProperties.clientSecret() != null && !kakaoProperties.clientSecret().isBlank()) {
            body.add("client_secret", kakaoProperties.clientSecret());
        }

        // invalid_grant(만료·재사용·위조 code)만 입력 오류로 바꾼다. 같은 invalid_grant라도 redirect_uri 불일치는 설정 오류다.
        // 설정 오류와 그 밖의 4xx·5xx는 그대로 전파돼 500으로 보고된다
        Map<?, ?> response;
        try {
            response = kakaoRestClient.post()
                    .uri("https://kauth.kakao.com/oauth/token")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(body)
                    .retrieve()
                    .body(Map.class);
        } catch (HttpClientErrorException.BadRequest e) {
            String error = e.getResponseBodyAsString();
            if (!error.contains("invalid_grant") || error.contains(REDIRECT_URI_MISMATCH)) throw e;
            log.warn("[KAKAO] 인가 코드 거절: {}", e.getMessage());
            throw new IllegalArgumentException(INVALID_CODE, e);
        }

        if (response == null || !(response.get("access_token") instanceof String accessToken)) {
            throw new IllegalStateException("카카오 토큰 교환에 실패했습니다.");
        }
        return accessToken;
    }

    @Override
    public KakaoUserInfo getUserInfo(String kakaoAccessToken) {
        Map<?, ?> responseBody = kakaoRestClient.get()
                .uri("https://kapi.kakao.com/v2/user/me")
                .headers(headers -> headers.setBearerAuth(kakaoAccessToken))
                .retrieve()
                .body(Map.class);

        // id가 없으면 "null"이라는 kakaoId로 가입돼 여러 사람이 한 계정을 쓰게 된다
        if (responseBody == null || responseBody.get("id") == null) {
            throw new IllegalStateException("카카오 사용자 정보 조회에 실패했습니다.");
        }

        Map<?, ?> account = (Map<?, ?>) responseBody.get("kakao_account");
        String kakaoId = String.valueOf(responseBody.get("id"));
        String nickname = extractNickname(responseBody, account);
        String email = extractEmail(account);
        return new KakaoUserInfo(kakaoId, nickname, email);
    }

    private String extractNickname(Map<?, ?> body, Map<?, ?> account) {
        Map<?, ?> properties = (Map<?, ?>) body.get("properties");
        if (properties != null && properties.get("nickname") instanceof String n) return n;

        if (account != null) {
            Map<?, ?> profile = (Map<?, ?>) account.get("profile");
            if (profile != null && profile.get("nickname") instanceof String n) return n;
        }
        return "사용자";
    }

    // 이메일 동의를 하지 않은 사용자는 kakao_account.email 자체가 없어 null 반환
    private String extractEmail(Map<?, ?> account) {
        if (account != null && account.get("email") instanceof String email) return email;
        return null;
    }
}
