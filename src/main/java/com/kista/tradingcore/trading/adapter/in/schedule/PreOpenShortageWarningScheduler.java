package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.trading.application.service.PreOpenShortageWarningService;
import com.kista.tradingcore.trading.application.service.support.TradingErrorReporter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;

// 개장 전 부족 경고(노션 16번 A안) — 개장 배치(개장 시각 DST 22:30·비DST 23:30) 2시간 반 이상 전에 미리보기와 같은 조회로 원장·계좌 예수금·보유 수량 부족을 찾아 사용자에게 알린다.
// 경고 전용: 주문 경로·부족 처리는 바꾸지 않는다. 휴장(다음 거래일 세션 없음)이면 개장 배치도 돌지 않으므로 건너뛴다
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole // web role(kista-api)에서는 미등록 — 운영 DB·텔레그램 중복 실행 방지
public class PreOpenShortageWarningScheduler {

    static final String LOCK_NAME = "pre-open-shortage-warning";
    private static final Duration LOCK_TTL = Duration.ofMinutes(30);

    private final PreOpenShortageWarningService warningService; // 부족 판정과 알림 발행
    private final MarketCalendarPort marketCalendarPort;
    private final SchedulerLockService schedulerLockService;
    private final TradingErrorReporter errorReporter; // 점검 전체 실패만 관리자에게 — 계좌별 실패는 서비스가 로그로 넘긴다
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    @Scheduled(cron = "0 0 20 * * MON-FRI", zone = TimeZones.KST_ID) // 월~금 20:00 KST — 개장 배치(개장 시각)와 같은 거래일, 입금·확인할 2시간 반 이상 여유
    public void run() throws InterruptedException {
        LocalDate tradeDate = LocalDate.now(clock.withZone(TimeZones.KST)).plusDays(1); // 개장 배치(TradingBatchScheduler#reconcile이 예약하는 내일 몫)와 같은 거래일
        schedulerLockService.tryRun(LOCK_NAME, LOCK_TTL, () -> warn(tradeDate));
    }

    void warn(LocalDate tradeDate) {
        try {
            if (marketCalendarPort.findSession(tradeDate).isEmpty()) return;
            int warned = warningService.warn(tradeDate);
            log.info("개장 전 부족 경고 완료 — 거래일 {}, 경고 계좌 {}개", tradeDate, warned);
        } catch (RuntimeException e) {
            log.error("개장 전 부족 경고 실패 — 거래일 {}: {}", tradeDate, e.getMessage(), e);
            errorReporter.reportError(new IllegalStateException("[개장 전 부족 경고 실패] 거래일 " + tradeDate, e));
        }
    }
}
