package com.kista.api.app;

import org.junit.jupiter.api.BeforeEach;
import static org.mockito.ArgumentMatchers.eq;
import com.kista.api.user.application.port.output.AdminNotificationSettingsPort;
import com.kista.api.notify.adapter.out.gateway.FcmAdapter;
import com.kista.api.user.adapter.out.redis.RedisBlacklistAdapter;
import com.kista.api.user.application.service.ConsentService;
import com.kista.api.user.application.service.SignupCanceller;
import com.kista.api.user.application.service.UserService;
import com.kista.api.user.application.service.WithdrawnUserPurger;
import com.kista.api.user.domain.model.ConsentItem;
import com.kista.api.user.domain.model.ConsentKind;
import com.kista.api.user.domain.model.SignupNotCancellableException;
import com.kista.api.user.domain.model.User;
import com.kista.api.user.domain.model.UserStatus;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

// 약관 시행 중 가입 → 동의·취소·정리를 실 컨텍스트·실 DB·실 Redis로 잠근다. 같은 회원에 대한 동시 요청의 승자 판정도 여기서 본다
@Tag("integration")
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = {"terms.versions[0].version=v1", "terms.versions[0].effective-at=2026-01-01T00:00:00+09:00"})
@Execution(ExecutionMode.SAME_THREAD) // 실 DB 커밋
class SignupConsentEndToEndIT {

    private static final List<ConsentItem> ALL = List.of(ConsentItem.values());

    @Autowired UserService userService;
    @Autowired ConsentService consentService;
    @Autowired SignupCanceller canceller;
    @Autowired WithdrawnUserPurger purger;
    @Autowired RedisBlacklistAdapter redisBlacklistAdapter;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired JdbcTemplate jdbc;
    @Autowired AdminNotificationSettingsPort adminNotificationSettingsPort;
    @MockitoBean TelegramHttpClient telegram; // 실제 발송 차단 + 알림 횟수 확인
    @MockitoBean FcmAdapter fcm;

    private static final String ADMIN_CHAT = "signup-it-chat"; // 이 테스트가 만든 관리자의 채팅 ID

    private final UUID userId = UUID.randomUUID();
    private final UUID adminId = UUID.randomUUID(); // 알림을 받을 관리자
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    // 커밋 뒤 리스너가 실제 DB에서 받는 사람과 봇을 읽는 경로까지 지난다
    @BeforeEach
    void insertAdmin() {
        jdbc.update("INSERT INTO public.users (id, kakao_id, status, role, notification_channel, created_at, updated_at) "
                + "VALUES (?, ?, 'ACTIVE', 'ADMIN', 'NONE', now(), now())", adminId, "k-" + adminId);
        adminNotificationSettingsPort.update(adminId, s -> s.withTelegram("admin-token", ADMIN_CHAT, "admin_bot"));
    }

    @AfterEach
    void tearDown() {
        executor.shutdownNow();
        jdbc.update("DELETE FROM public.users WHERE id = ?", adminId); // 알림 설정은 FK CASCADE로 지워진다
        jdbc.update("DELETE FROM public.event_publication WHERE serialized_event LIKE ?", "%" + userId + "%");
        jdbc.update("DELETE FROM trading.accounts WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM finance.finance_categories WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM public.user_consents WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM public.user_settings WHERE user_id = ?", userId);
        jdbc.update("DELETE FROM public.users WHERE id = ?", userId);
    }

    @Test
    void 동의해야_가입_신청이_끝나고_관리자_알림이_간다() {
        User newcomer = register();
        assertThat(consentService.requirementFor(newcomer).kind()).isEqualTo(ConsentKind.SIGNUP);
        verify(telegram, never()).sendMessage(eq(TelegramHttpClient.Target.ADMIN), eq(ADMIN_CHAT), contains(userId.toString()), any());

        consentService.agree(userId, "v1", ALL);

        User member = userService.getById(userId);
        assertThat(member.signupPending()).isFalse();
        assertThat(consentService.requirementFor(member)).isNull();
        assertThat(consentRows()).isEqualTo(3);
        assertThat(redisBlacklistAdapter.claimsChangedAt(userId)).isNotNull();
        verifyNotifiedOnce();
    }

    @Test
    void 동시에_두_번_동의해도_기록과_알림은_한_번이다() throws Exception {
        register();

        // 행을 쥔 채 두 요청을 모두 대기시켰다가 함께 푼다
        List<Future<?>> requests = holdingUserRow(() -> consentService.agree(userId, "v1", ALL), () -> consentService.agree(userId, "v1", ALL));

        for (Future<?> request : requests) request.get(10, TimeUnit.SECONDS);
        assertThat(consentRows()).isEqualTo(3);
        verifyNotifiedOnce();
    }

    // 어느 쪽이 이기든 "동의한 회원이 지워지는" 결과와 "반만 지워진" 결과가 없어야 한다
    @Test
    void 동의와_취소가_겹치면_한쪽만_성공한다() throws Exception {
        register();

        List<Future<?>> requests = holdingUserRow(() -> consentService.agree(userId, "v1", ALL), () -> canceller.cancel(userId));

        boolean agreed = succeeded(requests.get(0)), cancelled = succeeded(requests.get(1));
        assertThat(agreed).isNotEqualTo(cancelled);
        assertThat(userRows()).isEqualTo(agreed ? 1 : 0);
        assertThat(consentRows()).isEqualTo(agreed ? 3 : 0);
    }

    @Test
    void 취소하면_저장_정보가_모두_지워지고_AT가_차단된다() {
        register();
        jdbc.update("INSERT INTO public.user_settings (user_id) VALUES (?)", userId);
        jdbc.update("INSERT INTO public.refresh_tokens (id, user_id, token_hash, expires_at) VALUES (?, ?, ?, now() + interval '1 day')", UUID.randomUUID(), userId, "h-" + userId);

        canceller.cancel(userId);

        assertThat(userRows()).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.refresh_tokens WHERE user_id = ?", Integer.class, userId)).isZero();
        assertThat(redisBlacklistAdapter.isBlacklisted(userId)).isTrue();
        verify(telegram, never()).sendMessage(eq(TelegramHttpClient.Target.ADMIN), eq(ADMIN_CHAT), contains(userId.toString()), any());
    }

    @Test
    void 회원이거나_남길_데이터가_있으면_취소하지_않는다() {
        register();
        jdbc.update("INSERT INTO public.user_settings (user_id) VALUES (?)", userId);

        UUID account = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.accounts (id, user_id, nickname, broker) VALUES (?, ?, '내 계좌', 'MOCK')", account, userId);
        assertNotCancellable();
        jdbc.update("DELETE FROM trading.accounts WHERE id = ?", account);

        UUID category = UUID.randomUUID();
        jdbc.update("INSERT INTO finance.finance_categories (id, user_id, type, name) VALUES (?, ?, 'CONSUMPTION', 'c')", category, userId);
        assertNotCancellable();
        jdbc.update("DELETE FROM finance.finance_categories WHERE id = ?", category);

        consentService.agree(userId, "v1", ALL);
        assertNotCancellable();
    }

    @Test
    void 정리_대상은_가입_하루_뒤부터다() {
        register();
        assertThat(canceller.findExpired()).doesNotContain(userId);

        jdbc.update("UPDATE public.users SET signup_pending_at = now() - interval '25 hours' WHERE id = ?", userId);
        assertThat(canceller.findExpired()).contains(userId);
    }

    @Test
    void 탈퇴_30일_정리가_동의_기록도_지운다() {
        register();
        consentService.agree(userId, "v1", ALL);
        jdbc.update("UPDATE public.users SET deleted_at = now() - interval '31 days' WHERE id = ?", userId);

        purger.purge(userId);

        assertThat(consentRows()).isZero();
        assertThat(userRows()).isEqualTo(1); // 비식별화한 행은 남는다
    }

    private User register() {
        return userService.register("k-" + userId, "신규", userId);
    }

    // 취소가 거절되면 앞서 지운 설정까지 되돌아와야 한다
    private void assertNotCancellable() {
        assertThatThrownBy(() -> canceller.cancel(userId)).isInstanceOf(SignupNotCancellableException.class);
        assertThat(userRows()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.user_settings WHERE user_id = ?", Integer.class, userId)).isEqualTo(1);
    }

    // 문구는 커밋된 새 상태로 정해진다 — 알림 리스너가 동의 전에 읽은 상태를 쓰면 자동 승인인데 승인 신청으로 나간다
    private void verifyNotifiedOnce() {
        boolean active = userService.getById(userId).status() == UserStatus.ACTIVE;
        verify(telegram, times(1)).sendMessage(eq(TelegramHttpClient.Target.ADMIN), eq(ADMIN_CHAT), contains(userId.toString()), any());
        verify(telegram, times(1)).sendMessage(eq(TelegramHttpClient.Target.ADMIN), eq(ADMIN_CHAT), contains(active ? "자동 승인" : "신규 가입 신청"), any());
    }

    private List<Future<?>> holdingUserRow(Runnable first, Runnable second) throws Exception {
        CountDownLatch held = new CountDownLatch(1), release = new CountDownLatch(1);
        Future<?> holder = executor.submit(() -> transactionTemplate.executeWithoutResult(status -> {
            jdbc.queryForObject("SELECT id FROM public.users WHERE id = ? FOR UPDATE", UUID.class, userId);
            held.countDown();
            await(release);
        }));
        await(held);
        List<Future<?>> requests = List.of(executor.submit(first), executor.submit(second));
        awaitLockWaiters(2);
        release.countDown();
        holder.get(10, TimeUnit.SECONDS);
        return requests;
    }

    // 요청이 실제로 잠금에서 멈췄는지 확인한다 — 확인하지 않으면 순서대로 돌아도 통과한다.
    // pg_stat_activity는 한 트랜잭션 안에서 첫 조회 값에 고정되므로, 부르는 쪽 트랜잭션과 다른 연결로 읽는다
    private void awaitLockWaiters(int count) throws Exception {
        executor.submit(() -> {
            for (int i = 0; i < 250; i++) {
                Integer waiting = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                        + "AND wait_event_type = 'Lock'", Integer.class);
                if (waiting != null && waiting >= count) return null;
                Thread.sleep(20);
            }
            throw new AssertionError("요청이 잠금에서 대기하지 않았다");
        }).get(10, TimeUnit.SECONDS);
    }

    private static boolean succeeded(Future<?> request) throws Exception {
        try {
            request.get(10, TimeUnit.SECONDS);
            return true;
        } catch (ExecutionException e) {
            // 진 쪽은 정해진 예외로만 끝난다 — 취소가 지면 409, 동의가 지면 사용자 없음
            assertThat(e.getCause()).isInstanceOfAny(SignupNotCancellableException.class, java.util.NoSuchElementException.class);
            return false;
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(10, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private int userRows() {
        return jdbc.queryForObject("SELECT count(*) FROM public.users WHERE id = ?", Integer.class, userId);
    }

    private int consentRows() {
        return jdbc.queryForObject("SELECT count(*) FROM public.user_consents WHERE user_id = ?", Integer.class, userId);
    }

    // 다른 탭의 토큰 갱신과 같은 순서(RT 행 → users FK 잠금)로 잡는다 — 취소가 users를 먼저 잠그면 교착한다
    @Test
    void 토큰_갱신과_겹쳐도_취소가_교착하지_않는다() throws Exception {
        register();
        String insertRt = "INSERT INTO public.refresh_tokens (id, user_id, token_hash, expires_at) VALUES (?, ?, ?, now() + interval '1 day')";
        jdbc.update(insertRt, UUID.randomUUID(), userId, "old-" + userId);

        Future<?> cancel = executor.submit(() -> transactionTemplate.execute(status -> {
            jdbc.update("UPDATE public.refresh_tokens SET rotated_at = now() WHERE user_id = ?", userId);
            Future<?> started = executor.submit(() -> canceller.cancel(userId));
            try {
                awaitLockWaiters(1);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
            jdbc.update(insertRt, UUID.randomUUID(), userId, "new-" + userId); // 교착이면 어느 한쪽이 여기서 중단된다
            return started;
        })).get(20, TimeUnit.SECONDS);

        cancel.get(10, TimeUnit.SECONDS);
        assertThat(userRows()).isZero();
    }
}
