package com.kista.tradingcore.trading.application.service.support;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TradingBatchRunStateTest {

    @Test
    void requestStop_whileWaiting_interruptsImmediately() throws Exception {
        TradingBatchRunState state = new TradingBatchRunState();
        CountDownLatch waiting = new CountDownLatch(1);
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread batch = Thread.ofVirtual().start(() -> {
            try {
                state.track(() -> {
                    waiting.countDown();
                    new CountDownLatch(1).await(); // 임계구역 밖 대기 — 종료 요청의 인터럽트로만 풀린다
                });
            } catch (Throwable t) {
                thrown.set(t);
            }
        });
        waiting.await(5, TimeUnit.SECONDS);

        boolean stoppedCleanly = state.requestStop(Duration.ofSeconds(5));

        batch.join(5_000);
        assertThat(stoppedCleanly).isTrue();
        assertThat(thrown.get()).isInstanceOf(InterruptedException.class);
        assertThatThrownBy(() -> state.track(() -> {})).isInstanceOf(InterruptedException.class); // 종료 요청 상태 유지
    }

    @Test
    void requestStop_whileCritical_waitsUntilCriticalEnds_thenInterruptsNextWait() throws Exception {
        TradingBatchRunState state = new TradingBatchRunState();
        CountDownLatch inCritical = new CountDownLatch(1);
        CountDownLatch releaseCritical = new CountDownLatch(1);
        AtomicBoolean criticalCompleted = new AtomicBoolean();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread batch = Thread.ofVirtual().start(() -> {
            try {
                state.track(() -> {
                    state.critical(() -> {
                        inCritical.countDown();
                        releaseCritical.await();
                        criticalCompleted.set(true);
                        return null;
                    });
                    new CountDownLatch(1).await(); // 임계구역 뒤 대기 — 종료 요청으로 즉시 중단돼야 함
                });
            } catch (Throwable t) {
                thrown.set(t);
            }
        });
        inCritical.await(5, TimeUnit.SECONDS);

        Thread stopper = Thread.ofVirtual().start(() -> state.requestStop(Duration.ofSeconds(10)));
        Thread.sleep(100);
        assertThat(criticalCompleted).isFalse(); // 임계구역은 인터럽트되지 않고 진행 중
        releaseCritical.countDown();

        stopper.join(5_000);
        batch.join(5_000);
        assertThat(criticalCompleted).isTrue();
        assertThat(thrown.get()).isInstanceOf(InterruptedException.class);
    }

    @Test
    void requestStop_criticalExceedsLimit_returnsFalse() throws Exception {
        TradingBatchRunState state = new TradingBatchRunState();
        CountDownLatch inCritical = new CountDownLatch(1);
        CountDownLatch releaseCritical = new CountDownLatch(1);
        Thread batch = Thread.ofVirtual().start(() -> {
            try {
                state.track(() -> state.critical(() -> {
                    inCritical.countDown();
                    releaseCritical.await();
                    return null;
                }));
            } catch (InterruptedException _) {
            }
        });
        inCritical.await(5, TimeUnit.SECONDS);

        assertThat(state.requestStop(Duration.ofMillis(100))).isFalse();

        releaseCritical.countDown();
        batch.join(5_000);
    }

    @Test
    void requestStop_withoutBatch_returnsTrue() {
        TradingBatchRunState state = new TradingBatchRunState();

        assertThat(state.requestStop(Duration.ZERO)).isTrue(); // 실행 중 배치 없음
    }

    @Test
    void track_afterStopRequested_doesNotRunTask() {
        TradingBatchRunState state = new TradingBatchRunState();
        state.requestStop(Duration.ZERO); // 재개 스레드가 등록되기 전에 종료 요청
        AtomicBoolean ran = new AtomicBoolean();

        assertThatThrownBy(() -> state.track(() -> ran.set(true))).isInstanceOf(InterruptedException.class);
        assertThat(ran).isFalse();
    }

    @Test
    void critical_afterStopRequestedOutsideCritical_doesNotEnter() throws Exception {
        TradingBatchRunState state = new TradingBatchRunState();
        CountDownLatch tracked = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        AtomicBoolean criticalRan = new AtomicBoolean();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        Thread batch = Thread.ofVirtual().start(() -> {
            try {
                state.track(() -> {
                    tracked.countDown();
                    while (true) { // 비대기·비임계 구간(대기 0 통과 직후) 모사 — 인터럽트 무시하고 진행
                        try {
                            go.await();
                            break;
                        } catch (InterruptedException _) {
                        }
                    }
                    Thread.interrupted(); // 인터럽트 플래그를 삼킨 코드 경로 모사
                    state.critical(() -> {
                        criticalRan.set(true);
                        return null;
                    });
                });
            } catch (Throwable t) {
                thrown.set(t);
            }
        });
        tracked.await(5, TimeUnit.SECONDS);

        assertThat(state.requestStop(Duration.ofSeconds(1))).isTrue();
        go.countDown();
        batch.join(5_000);

        assertThat(criticalRan).isFalse(); // 종료 요청 후 임계구역(접수·리포트) 신규 진입 금지
        assertThat(thrown.get()).isInstanceOf(InterruptedException.class);
    }

    @Test
    void critical_whenStopping_clearsInterruptFlag() throws Exception {
        TradingBatchRunState state = new TradingBatchRunState();
        CountDownLatch tracked = new CountDownLatch(1);
        CountDownLatch go = new CountDownLatch(1);
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicBoolean interruptedAfter = new AtomicBoolean(true);
        Thread batch = Thread.ofVirtual().start(() -> {
            try {
                state.track(() -> {
                    tracked.countDown();
                    while (true) { // 종료 요청의 인터럽트를 받아도 진행
                        try {
                            go.await();
                            break;
                        } catch (InterruptedException _) {
                        }
                    }
                    Thread.currentThread().interrupt(); // 임계구역 밖에서 받은 인터럽트
                    try {
                        state.critical(() -> null);
                    } finally {
                        interruptedAfter.set(Thread.currentThread().isInterrupted());
                    }
                });
            } catch (Throwable t) {
                thrown.set(t);
            }
        });
        tracked.await(5, TimeUnit.SECONDS);

        state.requestStop(Duration.ofSeconds(1));
        go.countDown();
        batch.join(5_000);

        assertThat(thrown.get()).isInstanceOf(InterruptedException.class);
        assertThat(interruptedAfter).isFalse(); // 후속 알림 HTTP가 인터럽트로 실패하지 않도록
    }
}
