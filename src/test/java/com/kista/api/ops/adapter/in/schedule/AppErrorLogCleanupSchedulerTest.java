package com.kista.api.ops.adapter.in.schedule;

import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import com.kista.shared.platform.scheduling.LockedJobRunner;
import com.kista.shared.support.FixedClockTestConfig;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AppErrorLogCleanupSchedulerTest {

    @Test
    void 처리_30일_전체_90일을_기준으로_지운다() throws InterruptedException {
        AppErrorLogStore store = mock(AppErrorLogStore.class);
        LockedJobRunner runner = mock(LockedJobRunner.class);
        when(store.deleteExpired(any(), any())).thenReturn(Map.of("TypeError", 2L));

        new AppErrorLogCleanupScheduler(store, runner, FixedClockTestConfig.FIXED).cleanup();

        ArgumentCaptor<Runnable> job = ArgumentCaptor.forClass(Runnable.class);
        verify(runner).run(eq("app-error-log-cleanup"), eq(Duration.ofMinutes(30)), eq("오류 로그 정리 스케쥴러"), job.capture());
        job.getValue().run();
        Instant now = Instant.now(FixedClockTestConfig.FIXED);
        verify(store).deleteExpired(now.minus(Duration.ofDays(30)), now.minus(Duration.ofDays(90)));
    }

    @Test
    void 요약은_제어_문자를_지우고_많이_지운_20개만_담는다() {
        Map<String, Long> deleted = new HashMap<>(Map.of("TypeError\nforged", 100L));
        for (long i = 1; i <= 20; i++) deleted.put("E" + i, i);

        String summary = AppErrorLogCleanupScheduler.summarize(deleted);

        assertThat(summary).startsWith("TypeError forged 100건, E20 20건").endsWith("E2 2건");
    }
}
