package com.kista.tradingcore.trading.application.service;

import jakarta.persistence.EntityManager;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

// 실 DB에서 두 요청의 트랜잭션을 겹치게 만드는 *IT 도우미
record OverlappedRequests(TransactionOperations transactions, EntityManager entityManager, JdbcTemplate jdbc) {

    // first를 커밋하지 않고 세워 둔 채 second를 시작하고, second가 잠금을 기다리면 first를 커밋한다
    void runSecondWhileFirstUncommitted(Runnable first, Runnable second) throws Exception {
        CountDownLatch firstDone = new CountDownLatch(1);
        CountDownLatch commitAllowed = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<?> firstResult = pool.submit(() -> transactions.executeWithoutResult(_ -> {
                first.run();
                entityManager.flush(); // 실제 요청처럼 변경 행이 잠긴 상태로 세운다
                firstDone.countDown();
                await(commitAllowed);
            }));
            Future<?> secondResult;
            try {
                if (!firstDone.await(10, TimeUnit.SECONDS)) firstResult.get(1, TimeUnit.SECONDS); // 앞 요청이 실패했으면 그 예외를 드러낸다
                secondResult = pool.submit(second);
                awaitDoneOrBlocked(secondResult);
            } finally {
                commitAllowed.countDown();
            }
            firstResult.get(20, TimeUnit.SECONDS);
            secondResult.get(20, TimeUnit.SECONDS);
        }
    }

    // 끝나거나 이 DB의 다른 세션이 trading 테이블 잠금을 기다릴 때까지 확인한다 — 고정 대기 시간에 기대지 않는다
    void awaitDoneOrBlocked(Future<?> task) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(20));
        while (Instant.now().isBefore(deadline)) {
            if (task.isDone()) return;
            jdbc.execute("SELECT pg_stat_clear_snapshot()"); // 트랜잭션 안에서 부르면 pg_stat_activity가 첫 조회 값으로 고정된다
            Long waiting = jdbc.queryForObject("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND cardinality(pg_blocking_pids(pid)) > 0 AND query LIKE '%trading.strategy%'", Long.class);
            if (waiting != null && waiting > 0) return;
            Thread.sleep(50);
        }
        throw new AssertionError("겹친 요청이 끝나지도 잠금을 기다리지도 않았습니다.");
    }

    private static void await(CountDownLatch latch) {
        try {
            assertThat(latch.await(30, TimeUnit.SECONDS)).isTrue();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
