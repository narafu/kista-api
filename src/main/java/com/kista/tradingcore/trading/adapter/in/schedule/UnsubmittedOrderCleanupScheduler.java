package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;

// 접수하지 못한 채 거래일이 지난 PLANNED 주문을 FAILED로 확정 — 주문 내역에 접수 대기로 남지 않게 한다
// 거래일 D(KST)의 세션은 D 아침에 끝나므로 오늘 이전 거래일 주문은 다시 접수될 일이 없다. 놓친 날은 다음 실행이 함께 정리한다
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole // web role(kista-web)에서는 미등록 — 중복 실행 방지
public class UnsubmittedOrderCleanupScheduler {

    private final OrderStore orderStore;
    private final SchedulerLockService schedulerLockService;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    @Scheduled(cron = "0 30 9 * * *", zone = TimeZones.KST_ID) // 매일 09:30 KST — 전날까지의 거래일만 정리한다(오늘 남은 주문은 내일)
    public void run() throws InterruptedException {
        schedulerLockService.tryRun("unsubmitted-order-cleanup", Duration.ofMinutes(30), this::failPastUnsubmitted);
    }

    void failPastUnsubmitted() {
        int failed = orderStore.failUnsubmittedBefore(LocalDate.now(clock));
        if (failed > 0) log.info("지난 거래일 미접수 주문 {}건을 실패로 확정", failed);
    }
}
