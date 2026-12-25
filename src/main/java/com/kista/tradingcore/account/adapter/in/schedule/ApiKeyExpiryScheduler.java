package com.kista.tradingcore.account.adapter.in.schedule;

import org.jspecify.annotations.Nullable;
import java.time.temporal.ChronoUnit;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.account.domain.model.ApiKeyExpiry;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.tradingcore.account.application.event.ApiKeyExpiringEvent;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Set;

// 증권사 API 키 만료 일일 점검 — 30·7·0일 전에만 알림 이벤트 발행. 점검을 거른 날의 단계는 다음 실행이 이어서 보낸다
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole // web role(kista-api)에서는 미등록 — 운영 DB·텔레그램 중복 실행 방지
public class ApiKeyExpiryScheduler {

    private static final String LOCK_NAME = "api-key-expiry"; // 스케쥴러 락 이름
    private static final Set<Integer> NOTIFY_DAYS_LEFT = Set.of(30, 7, 0); // 알림 시점(만료까지 남은 일수)

    private final AccountPort accountPort;
    private final ApplicationEventPublisher eventPublisher;
    private final SchedulerLockService schedulerLockService;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    @Scheduled(cron = "0 0 10 * * *", zone = TimeZones.KST_ID) // 매일 10:00 KST
    public void run() throws InterruptedException {
        // 락을 잡으면 완료 시각이 지워지므로 먼저 읽는다
        LocalDate previousRun = previousRunDate();
        schedulerLockService.tryRun(LOCK_NAME, Duration.ofMinutes(30), () -> publishDue(previousRun));
    }

    // 마지막으로 끝까지 돈 점검의 날짜(KST) — 기록이 없으면 null
    @Nullable LocalDate previousRunDate() {
        return schedulerLockService.lastFinishedAt(LOCK_NAME).map(at -> LocalDate.ofInstant(at, TimeZones.KST)).orElse(null);
    }

    void publishDue(@Nullable LocalDate previousRun) {
        LocalDate today = LocalDate.now(clock);
        // 이번에 살필 날수 — 매일 돌면 1(오늘 단계만), 거른 날이 있으면 그만큼 지나친 단계까지
        long days = previousRun == null ? 1 : ChronoUnit.DAYS.between(previousRun, today);
        accountPort.findAll().stream().filter(a -> a.broker().isApiKeyExpiring() && a.apiKeyExpiresAt() != null).forEach(a -> {
            ApiKeyExpiry expiry = ApiKeyExpiry.of(a.apiKeyExpiresAt(), today); // 만료일·남은 일수는 계좌 응답과 같은 판정
            if (NOTIFY_DAYS_LEFT.stream().anyMatch(stage -> expiry.daysLeft() <= stage && stage < expiry.daysLeft() + days)) {
                // 리스너가 동기로 돌아 예외가 여기로 올라온다 — 한 계좌 실패가 나머지 계좌 알림을 막지 않게 격리
                try {
                    eventPublisher.publishEvent(new ApiKeyExpiringEvent(
                            a.userId(), a.id(), a.nickname(), a.broker(), expiry.expiresOn(), expiry.daysLeft()));
                } catch (RuntimeException e) {
                    log.error("[accountId={}] API 키 만료 알림 실패", a.id(), e);
                }
            }
        });
    }
}
