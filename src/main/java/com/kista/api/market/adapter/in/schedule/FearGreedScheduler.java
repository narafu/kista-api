package com.kista.api.market.adapter.in.schedule;

import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.api.market.application.service.FearGreedService;
import lombok.RequiredArgsConstructor;
import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

// CNN 공포탐욕지수 수집 및 저장
// 07:00은 미국 정규장 마감(KST 05:00 DST / 06:00 비DST) 확정값. 12:00·18:00은 앞 수집이 실패했을 때의 재수집 —
// CNN 값이 바뀌지 않았으면 서비스가 저장을 건너뛴다. 18:00까지는 DCA 백테스트가 그 세션 값을 찾는 구간(다음 세션 22:00 KST 전) 안이다
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole // web role(kista-api)에서는 미등록 — 운영 DB·텔레그램 중복 실행 방지
public class FearGreedScheduler {

    private final FearGreedService fearGreedService;
    private final SchedulerJobRunner jobRunner;
    private final SchedulerLockService schedulerLockService;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    @Scheduled(cron = "0 0 7,12,18 * * *", zone = "Asia/Seoul") // KST 07:00 / 12:00 / 18:00
    public void run() throws InterruptedException {
        schedulerLockService.tryRun("fear-greed", Duration.ofMinutes(30), this::runLocked);
    }

    private void runLocked() {
        jobRunner.run("공포탐욕지수 수집 스케쥴러", () -> fearGreedService.fetchAndSave(Instant.now(clock)));
    }
}
