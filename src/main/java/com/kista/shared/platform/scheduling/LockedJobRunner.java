package com.kista.shared.platform.scheduling;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Duration;

// 락을 잡고 SchedulerJobRunner로 작업을 돌린다 — 수집·정리 스케쥴러 공용(실패면 락을 바로 풀고, 수동 실행이 락에 막히면 알린다)
@Component
@RequiredArgsConstructor
public class LockedJobRunner {

    private final SchedulerJobRunner jobRunner;
    private final SchedulerLockService schedulerLockService;

    // 크론 실행 — 락에 막히면 조용히 건너뛴다. 반환: 락을 얻어 실행했으면 true(작업 성패와 무관)
    public boolean run(String lockName, Duration lockAtMostFor, String label, Runnable job) throws InterruptedException {
        return schedulerLockService.tryRunJob(lockName, lockAtMostFor, () -> jobRunner.run(label, job));
    }

    // 관리자 수동 실행 — 크론과 같은 락 이름을 넘겨 동시 실행을 막고, 락에 막히면 관리자에게 건너뜀을 알린다
    public void runManually(String lockName, Duration lockAtMostFor, String label, Runnable job) throws InterruptedException {
        String manualLabel = label + " 수동";
        if (!run(lockName, lockAtMostFor, manualLabel, job)) jobRunner.skipped(manualLabel);
    }
}
