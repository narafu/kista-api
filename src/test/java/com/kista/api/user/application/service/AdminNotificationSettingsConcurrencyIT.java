package com.kista.api.user.application.service;

import com.kista.api.user.domain.model.UserRole;
import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.NotificationChannel;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 강등이 끝나기 전에 들어온 설정 변경이 지운 행을 되살리지 않는다 — 되살아나면 재승격 때 옛 봇으로 알림이 간다
@Tag("integration")
@SpringBootTest
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB
class AdminNotificationSettingsConcurrencyIT {

    @Autowired UserService userService;
    @Autowired AdminNotificationSettingsService settingsService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired TransactionTemplate transactionTemplate;

    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final UUID demoted = UUID.randomUUID();
    private final UUID other = UUID.randomUUID(); // 마지막 관리자 강등 금지에 걸리지 않게 하는 다른 관리자

    @BeforeEach
    void setUp() {
        insertAdmin(demoted);
        insertAdmin(other);
        settingsService.updateType(demoted, AdminNotificationType.SYSTEM, false); // 강등이 지울 행
        assertThat(settingsRows()).isEqualTo(1);
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        executor.shutdownNow();
        executor.awaitTermination(5, TimeUnit.SECONDS); // 끝나지 않은 변경이 정리와 겹치지 않게 한다
        jdbcTemplate.update("DELETE FROM public.admin_notification_settings WHERE user_id IN (?, ?)", demoted, other);
        jdbcTemplate.update("DELETE FROM public.users WHERE id IN (?, ?)", demoted, other);
    }

    @Test
    void 강등과_겹친_설정_변경은_거절되고_행이_남지_않는다() {
        // 강등을 커밋하지 않은 채 설정 변경이 잠금 대기에 들어가게 한 뒤 커밋한다
        Future<?> change = transactionTemplate.execute(status -> {
            userService.changeRole(demoted, UserRole.USER);
            Future<?> submitted = executor.submit(() -> settingsService.updateChannel(demoted, NotificationChannel.NONE));
            awaitLockWaiters(1);
            return submitted;
        });

        assertThatThrownBy(() -> change.get(5, TimeUnit.SECONDS))
                .hasCauseInstanceOf(IllegalStateException.class).hasMessageContaining("관리자만");
        assertThat(settingsRows()).isZero();
    }

    // 설정을 모르는 이전 이미지에서 강등돼 행이 남은 회원 — 두 요청이 같은 행을 지워도 둘 다 성공해야 한다
    @Test
    void 남은_설정이_있는_회원을_동시에_승격해도_실패하지_않는다() throws Exception {
        jdbcTemplate.update("UPDATE public.users SET role = 'USER' WHERE id = ?", demoted);

        // 설정 행을 먼저 잡아 두 승격이 모두 잠금 대기에 들어간 뒤 놓는다
        List<Future<Boolean>> promotions = transactionTemplate.execute(status -> {
            jdbcTemplate.queryForList("SELECT user_id FROM public.admin_notification_settings WHERE user_id = ? FOR UPDATE", demoted);
            List<Future<Boolean>> submitted = List.of(
                    executor.submit(() -> userService.changeRole(demoted, UserRole.ADMIN)),
                    executor.submit(() -> userService.changeRole(demoted, UserRole.ADMIN)));
            awaitLockWaiters(2);
            return submitted;
        });

        for (Future<Boolean> promotion : promotions) assertThat(promotion.get(5, TimeUnit.SECONDS)).isTrue();
        assertThat(settingsRows()).isZero();
    }

    private void awaitLockWaiters(int expected) {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            Integer waiting = jdbcTemplate.queryForObject("SELECT count(*) FROM pg_locks WHERE NOT granted", Integer.class);
            if (waiting != null && waiting >= expected) return;
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("요청이 잠금 대기에 들어가지 않았다");
    }

    private Integer settingsRows() {
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM public.admin_notification_settings WHERE user_id = ?", Integer.class, demoted);
    }

    private void insertAdmin(UUID id) {
        jdbcTemplate.update("INSERT INTO public.users (id, kakao_id, nickname, status, role, notification_channel, created_at, updated_at) "
                + "VALUES (?, ?, 'admin', 'ACTIVE', 'ADMIN', 'FCM', now(), now())", id, "admin-" + id);
    }
}
