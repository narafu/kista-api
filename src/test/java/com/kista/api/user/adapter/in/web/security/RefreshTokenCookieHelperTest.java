package com.kista.api.user.adapter.in.web.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// RefreshTokenCookieHelper 불변 조건 고정 — RT 쿠키의 Secure·SameSite는 설정값으로만 정하고 Domain을 달지 않는다(05 지침서 7절).
// kista-ui가 Caddy 내부 리스너(http)로 받은 Set-Cookie를 브라우저에 중계하므로 요청 scheme을 따라가면 안 된다
class RefreshTokenCookieHelperTest {

    @ParameterizedTest(name = "secure={0}, sameSite={1}")
    @CsvSource({"true, None", "false, Lax"})
    @DisplayName("발급·삭제 쿠키의 Secure·SameSite는 설정값 그대로이고 Domain은 없다")
    void cookieAttributesComeFromConfigOnly(boolean secure, String sameSite) {
        var helper = helper(secure, sameSite);

        assertThat(helper.issue("rawRt").getMaxAge()).isEqualTo(Duration.ofDays(5)); // 로그인 쿠키는 RT의 DB 만료와 같다
        for (var cookie : List.of(helper.issue("rawRt"), helper.issue("rawRt", Duration.ofDays(1)), helper.clear())) {
            assertThat(cookie.isSecure()).isEqualTo(secure);
            assertThat(cookie.getSameSite()).isEqualTo(sameSite);
            assertThat(cookie.getDomain()).isNull();
            assertThat(cookie.isHttpOnly()).isTrue();
        }
    }

    // forward-headers-strategy를 켜면 X-Forwarded-Proto: http(내부 리스너)가 request.isSecure()·리다이렉트 주소에 반영된다 — 켜지 않는다.
    // yml 키와 compose 환경변수(SERVER_FORWARD_HEADERS_STRATEGY) 둘 다 본다 — 소문자로 바꾸고 _를 -로 맞춰 비교
    @Test
    @DisplayName("server.forward-headers-strategy는 설정 파일·배포 compose에 없다")
    void forwardHeadersStrategyStaysOff() throws IOException {
        // 운영 kista-web은 서버의 .env(env_file)도 읽지만 레포 밖이라 검사할 수 없다 — 레포 안의 원본 .env.example까지만 본다
        var files = List.of("src/main/resources/application.yml", "src/main/resources/application-prod.yml",
                "deploy/server/docker-compose.yml", "docker-compose.yml", ".env.example"); // workingDir=루트
        for (var file : files) {
            var content = Files.readString(Path.of(file)).toLowerCase().replace('_', '-');
            assertThat(content).as(file).doesNotContain("forward-headers-strategy");
        }
    }

    private static RefreshTokenCookieHelper helper(boolean secure, String sameSite) {
        var helper = new RefreshTokenCookieHelper();
        ReflectionTestUtils.setField(helper, "secure", secure);
        ReflectionTestUtils.setField(helper, "sameSite", sameSite);
        return helper;
    }
}
