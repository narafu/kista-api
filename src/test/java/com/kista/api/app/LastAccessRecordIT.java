package com.kista.api.app;

import com.kista.api.user.application.port.output.KakaoOAuthPort;
import com.kista.api.user.application.service.TokenService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;

// 로그인·토큰 갱신이 성공할 때만 마지막 접속 시각이 남고, 세션이 사라져도 유지되는지 실 서버·DB로 잠근다
@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB
class LastAccessRecordIT {

    @LocalServerPort int port;
    @Autowired TokenService tokenService;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired JdbcTemplate jdbcTemplate;
    @MockitoBean KakaoOAuthPort kakaoOAuthPort; // 카카오 외부 호출 차단

    private final HttpClient http = HttpClient.newHttpClient();
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void insertUser() {
        jdbcTemplate.update("INSERT INTO public.users (id, kakao_id, status, role, notification_channel, created_at, updated_at) VALUES (?, ?, 'ACTIVE', 'USER', 'FCM', now(), now())",
                userId, "kakao_" + userId);
    }

    @AfterEach
    void tearDown() {
        jdbcTemplate.update("DELETE FROM public.event_publication WHERE serialized_event LIKE ?", "%" + userId + "%");
        jdbcTemplate.update("DELETE FROM public.refresh_tokens WHERE user_id = ?", userId);
        jdbcTemplate.update("DELETE FROM public.users WHERE id = ?", userId);
    }

    @Test
    void 카카오_로그인이_성공하면_남는다() throws Exception {
        given(kakaoOAuthPort.exchangeCodeForToken(any(), any())).willReturn("kakao-token");
        given(kakaoOAuthPort.getUserInfo("kakao-token")).willReturn(new KakaoOAuthPort.KakaoUserInfo("kakao_" + userId, "닉네임", null));

        HttpResponse<String> login = http.send(request("/api/auth/kakao/callback").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"code\":\"c\",\"redirectUri\":\"http://localhost\"}")).build(), HttpResponse.BodyHandlers.ofString());

        assertThat(login.statusCode()).isEqualTo(200);
        assertThat(lastAccessedAt()).isNotNull();
    }

    @Test
    void 갱신하면_남고_로그아웃과_만료_정리_뒤에도_유지된다() throws Exception {
        String rt = tokenService.issueRefreshToken(userId, "ua");
        assertThat(refresh(rt)).isEqualTo(200);
        Timestamp recorded = lastAccessedAt();
        assertThat(recorded).isNotNull();

        tokenService.logout(rt, null, null, null);
        tokenService.issueRefreshToken(userId, "ua");
        jdbcTemplate.update("UPDATE public.refresh_tokens SET expires_at = now() - interval '1 day' WHERE user_id = ?", userId);
        tokenService.cleanupExpiredTokens();

        assertThat(refreshTokens()).isZero();
        assertThat(lastAccessedAt()).isEqualTo(recorded);
    }

    @Test
    void 거부된_갱신은_남기지_않는다() throws Exception {
        assertThat(refresh("unknown")).isEqualTo(401);

        String expired = tokenService.issueRefreshToken(userId, "ua");
        jdbcTemplate.update("UPDATE public.refresh_tokens SET expires_at = now() - interval '1 day' WHERE user_id = ?", userId);
        assertThat(refresh(expired)).isEqualTo(401);

        // 후계까지 쓴 뒤 옛 토큰을 다시 낸다 — 재사용 의심
        String reused = tokenService.issueRefreshToken(userId, "ua");
        tokenService.refresh(tokenService.refresh(reused, "ua").newRawRefreshToken(), "ua");
        jdbcTemplate.update("UPDATE public.refresh_tokens SET rotated_at = rotated_at - interval '2 minutes' WHERE user_id = ? AND rotated_at IS NOT NULL", userId);
        assertThat(refresh(reused)).isEqualTo(401);
        assertThat(refreshTokens()).as("전체 폐기는 그대로 커밋된다").isZero();

        assertThat(lastAccessedAt()).isNull();
    }

    // 탈퇴는 users → refresh_tokens 순으로 잠근다. 갱신이 RT 행을 쥔 채 users 행을 기다리면 서로 막힌다
    @Test
    void 사용자_행이_잠긴_동안_갱신해도_RT_행을_쥐고_기다리지_않는다() throws Exception {
        String rt = tokenService.issueRefreshToken(userId, "ua");

        CompletableFuture<HttpResponse<String>> refresh = transactionTemplate.execute(status -> {
            jdbcTemplate.queryForList("SELECT id FROM public.users WHERE id = ? FOR NO KEY UPDATE", userId); // 탈퇴의 소프트 삭제와 같은 잠금
            var pending = http.sendAsync(refreshRequest(rt), HttpResponse.BodyHandlers.ofString());
            awaitLockWaiter();
            jdbcTemplate.execute("SET LOCAL lock_timeout = '500ms'"); // RT 행이 잡혀 있으면 여기서 실패한다
            assertThat(jdbcTemplate.update("DELETE FROM public.refresh_tokens WHERE user_id = ?", userId)).isEqualTo(2);
            return pending;
        });

        assertThat(refresh.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
    }

    private void awaitLockWaiter() {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            // 내가 막은 대기만 센다 — pg_locks는 다른 DB의 대기까지 보여 준다
            if (jdbcTemplate.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted AND pg_backend_pid() = ANY(pg_blocking_pids(pid))", Integer.class) > 0) return;
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("접속 기록이 사용자 행 잠금을 기다리지 않았다");
    }

    private Timestamp lastAccessedAt() {
        return jdbcTemplate.queryForObject("SELECT last_accessed_at FROM public.users WHERE id = ?", Timestamp.class, userId);
    }

    private int refreshTokens() {
        return jdbcTemplate.queryForObject("SELECT count(*) FROM public.refresh_tokens WHERE user_id = ?", Integer.class, userId);
    }

    private int refresh(String rt) throws Exception {
        return http.send(refreshRequest(rt), HttpResponse.BodyHandlers.ofString()).statusCode();
    }

    private HttpRequest refreshRequest(String rt) {
        return request("/api/auth/refresh").POST(HttpRequest.BodyPublishers.noBody()).header("Cookie", "refresh_token=" + rt).build();
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(10));
    }
}
