package com.kista.api.ops.application.service;

import com.kista.api.user.domain.model.UserRole;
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
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

// 관리자 둘이 서로를 동시에 강등해도 한 명은 남는다 — 관리자 행 잠금(lockAndCountActiveAdmins)이 판정을 직렬화한다
@Tag("integration")
@SpringBootTest
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB
class LastAdminConcurrencyIT {

    @Autowired AdminService adminService;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired TransactionTemplate transactionTemplate;

    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final UUID adminA = UUID.randomUUID();
    private final UUID adminB = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        insertAdmin(adminA);
        insertAdmin(adminB);
        // 다른 관리자가 남아 있으면 이 검증이 의미가 없다
        assertThat(activeAdmins()).isEqualTo(2);
    }

    @AfterEach
    void tearDown() throws InterruptedException {
        executor.shutdownNow();
        executor.awaitTermination(5, TimeUnit.SECONDS); // 끝나지 않은 강등이 정리와 겹치지 않게 한다
        jdbcTemplate.update("DELETE FROM public.audit_logs WHERE admin_id IN (?, ?)", adminA, adminB);
        jdbcTemplate.update("DELETE FROM public.users WHERE id IN (?, ?)", adminA, adminB);
    }

    @Test
    void 서로_동시에_강등하면_한쪽만_성공한다() {
        // 두 행을 먼저 잡아 두 강등이 모두 잠금 대기에 들어간 뒤 놓는다
        List<Future<?>> demotions = transactionTemplate.execute(status -> {
            jdbcTemplate.queryForList("SELECT id FROM public.users WHERE id IN (?, ?) ORDER BY id FOR UPDATE", adminA, adminB);
            List<Future<?>> submitted = List.of(
                    executor.submit(() -> adminService.changeRole(adminA, adminB, UserRole.USER)),
                    executor.submit(() -> adminService.changeRole(adminB, adminA, UserRole.USER)));
            awaitTwoLockWaiters();
            return submitted;
        });

        assertThat(demotions.stream().filter(LastAdminConcurrencyIT::succeeded).count()).isEqualTo(1);
        assertThat(activeAdmins()).isEqualTo(1);
    }

    private static boolean succeeded(Future<?> future) {
        try {
            future.get();
            return true;
        } catch (ExecutionException e) {
            assertThat(e.getCause()).isInstanceOf(IllegalStateException.class).hasMessageContaining("최소 1명");
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    private void awaitTwoLockWaiters() {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (System.nanoTime() < deadline) {
            Integer waiting = jdbcTemplate.queryForObject(
                    "SELECT count(*) FROM pg_locks WHERE NOT granted", Integer.class); // pg_stat_activity는 트랜잭션 안에서 고정돼 못 쓴다
            if (waiting != null && waiting >= 2) return;
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        throw new AssertionError("두 강등이 잠금 대기에 들어가지 않았다");
    }

    private Integer activeAdmins() {
        return jdbcTemplate.queryForObject(
                "SELECT count(*) FROM public.users WHERE role = 'ADMIN' AND status = 'ACTIVE' AND deleted_at IS NULL", Integer.class);
    }

    private void insertAdmin(UUID id) {
        jdbcTemplate.update("INSERT INTO public.users (id, kakao_id, nickname, status, role, notification_channel, created_at, updated_at) "
                + "VALUES (?, ?, 'admin', 'ACTIVE', 'ADMIN', 'FCM', now(), now())", id, "admin-" + id);
    }
}
