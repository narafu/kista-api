package com.kista.api.benchmark.adapter.in.schedule;

import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.api.benchmark.application.service.HousingBenchmarkService;
import lombok.RequiredArgsConstructor;
import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import org.springframework.modulith.NamedInterface;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

// 매주 토요일 KST 08:00 KB Land 주택 벤치마크(월간 5분위, 최근 1년) 수집 및 저장
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole
@NamedInterface("api")
public class KbLandHousingBenchmarkScheduler {

    private static final String LOCK_NAME = "kbland-housing-benchmark";
    private static final String LABEL = "KB Land 주택 벤치마크 수집 스케쥴러";

    private final HousingBenchmarkService housingBenchmarkService;
    private final SchedulerJobRunner jobRunner;
    private final SchedulerLockService schedulerLockService;

    @Scheduled(cron = "0 0 8 * * SAT", zone = TimeZones.KST_ID) // 매주 토요일 08:00 KST
    public void run() throws InterruptedException {
        trigger(LABEL);
    }

    // 수동 트리거 — 크론 대기 없이 즉시 실행. run()과 락 이름을 공유해 크론과 동시 실행되지 않음.
    // 락에 막히면 관리자에게 건너뜀을 알린다
    public void runNow() throws InterruptedException {
        String label = LABEL + " 수동";
        if (!trigger(label)) jobRunner.skipped(label);
    }

    private boolean trigger(String label) throws InterruptedException {
        return schedulerLockService.tryRunJob(LOCK_NAME, Duration.ofMinutes(30),
                () -> jobRunner.run(label, housingBenchmarkService::fetchQuintilePrices));
    }
}
