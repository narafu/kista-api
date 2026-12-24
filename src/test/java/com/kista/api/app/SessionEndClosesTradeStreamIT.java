package com.kista.api.app;

import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.api.user.adapter.in.web.security.JwtIssuerService;
import com.kista.api.user.application.event.UserSessionsEndedEvent;
import com.kista.api.user.application.service.TokenService;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

// 세션이 끝나면 열려 있던 체결 스트림이 실제로 끊기고 같은 토큰으로 다시 붙지 못하는지 실 서버·DB·Redis로 잠근다
@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB
class SessionEndClosesTradeStreamIT {

    @LocalServerPort int port;
    @Autowired JwtIssuerService jwtIssuerService;
    @Autowired TokenService tokenService;
    @Autowired ApplicationEventPublisher eventPublisher;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired JdbcTemplate jdbcTemplate;
    @MockitoBean TelegramHttpClient telegramHttpClient; // 탈퇴 완료 관리자 텔레그램 차단

    private final HttpClient http = HttpClient.newHttpClient();
    private final UUID userId = UUID.randomUUID();
    private final UUID otherId = UUID.randomUUID();
    private Stream mine; // 세션이 끝날 사용자의 스트림
    private Stream other; // 무관한 사용자의 스트림

    @BeforeEach
    void openStreams() throws Exception {
        for (UUID id : List.of(userId, otherId)) {
            jdbcTemplate.update("INSERT INTO public.users (id, kakao_id, status, role, notification_channel, created_at, updated_at) VALUES (?, ?, 'ACTIVE', 'USER', 'FCM', now(), now())",
                    id, "kakao_" + id);
            jdbcTemplate.update("INSERT INTO public.fcm_device_tokens (user_id, token, platform) VALUES (?, ?, 'WEB')", id, "tok_" + id);
            jdbcTemplate.update("INSERT INTO public.fcm_installations (id, user_id, fid, platform) VALUES (?, ?, ?, 'WEB')", UUID.randomUUID(), id, "fid_" + id);
        }
        mine = open(userId);
        other = open(otherId);
    }

    @AfterEach
    void tearDown() throws Exception {
        for (Stream stream : new Stream[]{mine, other}) {
            if (stream != null) stream.body.close(); // 준비 중에 실패했으면 null — 아래 행 정리는 계속한다
        }
        for (UUID id : List.of(userId, otherId)) {
            jdbcTemplate.update("DELETE FROM public.event_publication WHERE serialized_event LIKE ?", "%" + id + "%");
            jdbcTemplate.update("DELETE FROM public.fcm_device_tokens WHERE user_id = ?", id);
            jdbcTemplate.update("DELETE FROM public.fcm_installations WHERE user_id = ?", id);
            jdbcTemplate.update("DELETE FROM public.refresh_tokens WHERE user_id = ?", id);
            jdbcTemplate.update("DELETE FROM public.users WHERE id = ?", id);
        }
    }

    @Test
    void 로그아웃하면_스트림이_끊기고_같은_토큰으로_다시_붙지_못한다() throws Exception {
        String rt = tokenService.issueRefreshToken(userId, "ua", null);

        HttpResponse<String> logout = send(request("/api/auth/logout").POST(HttpRequest.BodyPublishers.noBody())
                .header("Authorization", "Bearer " + mine.accessToken).header("Cookie", "refresh_token=" + rt));

        assertThat(logout.statusCode()).isEqualTo(204);
        assertOnlyMineClosed();
        assertThat(pushRegistrations(userId)).as("다른 기기의 푸시는 남긴다").isEqualTo(2);
        assertThat(reconnectStatus(mine.accessToken)).isEqualTo(401);
        // 놓쳐도 5분 안에 끊기므로 재시도 행을 남기지 않는다
        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM public.event_publication WHERE serialized_event LIKE ?", Integer.class, "%" + userId + "%"))
                .isZero();
    }

    @Test
    void 다른_기기는_끊긴_뒤_자기_토큰으로_다시_붙는다() throws Exception {
        String otherDevice = jwtIssuerService.issue(userId, UserRole.USER, UserStatus.ACTIVE, null);

        send(request("/api/auth/logout").POST(HttpRequest.BodyPublishers.noBody()).header("Authorization", "Bearer " + mine.accessToken));

        assertOnlyMineClosed();
        assertThat(reconnectStatus(otherDevice)).isEqualTo(200);
    }

    @Test
    void 재사용이_탐지돼_전체_세션을_폐기하면_예외로_끝나도_스트림이_끊긴다() throws Exception {
        String t0 = tokenService.issueRefreshToken(userId, "ua", null);
        String s1 = tokenService.refresh(t0, "ua").newRawRefreshToken();
        tokenService.refresh(s1, "ua");
        jdbcTemplate.update("UPDATE public.refresh_tokens SET rotated_at = rotated_at - interval '2 minutes' WHERE user_id = ? AND rotated_at IS NOT NULL", userId);
        TimeUnit.MILLISECONDS.sleep(1100); // AT 무효화는 초 단위 비교라 발급과 폐기를 다른 초에 둔다

        HttpResponse<String> refresh = send(request("/api/auth/refresh").POST(HttpRequest.BodyPublishers.noBody()).header("Cookie", "refresh_token=" + t0));

        assertThat(refresh.statusCode()).isEqualTo(401);
        assertOnlyMineClosed();
        assertThat(reconnectStatus(mine.accessToken)).isEqualTo(401);
        // 탈취한 쪽 기기가 알림을 계속 받지 않게 푸시 등록도 모두 지운다
        assertThat(pushRegistrations(userId)).isZero();
        assertThat(pushRegistrations(otherId)).isEqualTo(2);
    }

    @Test
    void 탈퇴하면_스트림이_끊긴다() throws Exception {
        HttpResponse<String> delete = send(request("/api/auth/me").DELETE().header("Authorization", "Bearer " + mine.accessToken));

        assertThat(delete.statusCode()).isEqualTo(204);
        assertOnlyMineClosed();
        assertThat(reconnectStatus(mine.accessToken)).isEqualTo(401);
    }

    @Test
    void 롤백되면_스트림을_끊지_않는다() throws Exception {
        transactionTemplate.executeWithoutResult(status -> {
            eventPublisher.publishEvent(new UserSessionsEndedEvent(userId));
            status.setRollbackOnly();
        });

        assertThat(mine.closed.await(1, TimeUnit.SECONDS)).isFalse();
    }

    private int pushRegistrations(UUID id) {
        return jdbcTemplate.queryForObject("SELECT (SELECT count(*) FROM public.fcm_device_tokens WHERE user_id = ?) + (SELECT count(*) FROM public.fcm_installations WHERE user_id = ?)",
                Integer.class, id, id);
    }

    private void assertOnlyMineClosed() throws InterruptedException {
        assertThat(mine.closed.await(5, TimeUnit.SECONDS)).as("세션이 끝난 사용자의 스트림이 끊긴다").isTrue();
        assertThat(other.closed.await(500, TimeUnit.MILLISECONDS)).as("다른 사용자의 스트림은 남는다").isFalse();
    }

    // 스트림을 열고 첫 ping을 받은 뒤, 서버가 끊을 때까지 백그라운드로 읽는다
    private Stream open(UUID id) throws Exception {
        String accessToken = jwtIssuerService.issue(id, UserRole.USER, UserStatus.ACTIVE, null);
        HttpResponse<InputStream> response = connect(accessToken);
        assertThat(response.statusCode()).isEqualTo(200);
        InputStream body = response.body();
        assertThat(body.read()).isNotNegative();
        CountDownLatch closed = new CountDownLatch(1);
        Thread.startVirtualThread(() -> {
            try {
                body.transferTo(OutputStream.nullOutputStream());
                closed.countDown(); // 정상 종료(EOF)만 센다 — 비정상 끊김은 실패로 드러난다
            } catch (IOException _) {
                // tearDown이 닫은 경우
            }
        });
        return new Stream(accessToken, body, closed);
    }

    private int reconnectStatus(String accessToken) throws Exception {
        HttpResponse<InputStream> response = connect(accessToken);
        response.body().close();
        return response.statusCode();
    }

    private HttpResponse<InputStream> connect(String accessToken) throws Exception {
        return http.send(request("/api/trades/stream").header("Authorization", "Bearer " + accessToken).build(), HttpResponse.BodyHandlers.ofInputStream());
    }

    private HttpResponse<String> send(HttpRequest.Builder request) throws Exception {
        return http.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).timeout(Duration.ofSeconds(10));
    }

    private record Stream(String accessToken, InputStream body, CountDownLatch closed) {}
}
