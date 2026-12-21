package com.kista.api.benchmark.adapter.in.schedule;

import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.api.benchmark.application.service.MarketIndexPriceSyncService;
import lombok.RequiredArgsConstructor;
import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import org.springframework.modulith.NamedInterface;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole
@NamedInterface("api")
public class MarketIndexPriceSyncScheduler {

    private static final String LOCK_NAME = "market-index-price-sync";
    private static final String LABEL = "벤치마크 ETF 지수 종가 동기화 스케쥴러";

    private final MarketIndexPriceSyncService marketIndexPriceSyncService;
    private final SchedulerJobRunner jobRunner;
    private final SchedulerLockService schedulerLockService;

    // 매일 09:00 KST — 미국 장마감(EDT 기준 KST 05:00, EST 기준 KST 06:00)보다 충분히 뒤라
    // 표준시 구간에도 통합(sip) 종가 확정 시각(뉴욕 16:16)을 넉넉히 넘기고, 비거래일엔 Alpaca가 빈 배열을 반환하는
    // 무해한 no-op이라 요일 조건 없이 매일 실행
    @Scheduled(cron = "0 0 9 * * *", zone = TimeZones.KST_ID)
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
                () -> jobRunner.run(label, marketIndexPriceSyncService::syncAndSave));
    }
}
