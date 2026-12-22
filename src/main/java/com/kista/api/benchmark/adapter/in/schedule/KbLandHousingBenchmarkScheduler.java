package com.kista.api.benchmark.adapter.in.schedule;

import com.kista.shared.platform.scheduling.LockedJobRunner;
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
    private static final Duration LOCK_TTL = Duration.ofMinutes(30);

    private final HousingBenchmarkService housingBenchmarkService;
    private final LockedJobRunner lockedJobRunner;

    @Scheduled(cron = "0 0 8 * * SAT", zone = TimeZones.KST_ID) // 매주 토요일 08:00 KST
    public void run() throws InterruptedException {
        lockedJobRunner.run(LOCK_NAME, LOCK_TTL, LABEL, housingBenchmarkService::fetchQuintilePrices);
    }

    // 수동 트리거 — 크론 대기 없이 즉시 실행. run()과 락 이름을 공유해 크론과 동시 실행되지 않음
    public void runNow() throws InterruptedException {
        lockedJobRunner.runManually(LOCK_NAME, LOCK_TTL, LABEL, housingBenchmarkService::fetchQuintilePrices);
    }
}
