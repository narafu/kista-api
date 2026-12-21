package com.kista.api.app;

import com.kista.api.benchmark.adapter.in.schedule.KbLandHousingBenchmarkScheduler;
import com.kista.api.benchmark.adapter.in.schedule.KbLandPriceIndexScheduler;
import com.kista.api.benchmark.adapter.in.schedule.MarketIndexPriceSyncScheduler;
import com.kista.api.ops.application.event.AdminActionPerformedEvent;
import com.kista.tradingcore.trading.adapter.in.schedule.TradingCloseScheduler;
import com.kista.tradingcore.trading.adapter.in.schedule.TradingOpenScheduler;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.UUID;

// worker role에만 등록 — kista.role=web에서는 참조하는 스케쥴러 빈과 동일 게이트로 이 컨트롤러 빈 자체가 등록되지 않는다(오라우팅 시 404).
// @EngineEndpoint 컨트롤러는 두 role에 다 떠 web으로 오면 RoleRoutingGuard가 503 WRONG_ROLE을 주지만, 이 컨트롤러는 web에 빈이 없어 핸들러를 못 찾고 404다
// (스케쥴러 빈이 worker에만 있어 web에 띄울 수 없다).
// 벤치마크 3종과 trading 개장/마감(/open, /close)의 수동 트리거를 한 곳에 둔다 — trading 스케쥴러는 같은 프로세스 빈을 직접 호출한다.
// 트리거마다 누가 무엇을 눌렀는지 감사 로그(SCHEDULER_TRIGGER)를 남긴다 — 실행 결과가 아니라 접수 기록이다(202 응답과 같은 시점).
@Slf4j
@RestController
@RequestMapping("/api/admin/scheduler")
@RequiredArgsConstructor
@ConditionalOnWorkerRole
@Tag(name = "Admin", description = "관리자 API")
public class AdminSchedulerController {

    // 컨트롤러 빈이 존재하면 동일 게이트로 3개 스케쥴러 빈도 항상 함께 존재 — null 체크 불필요
    private final KbLandHousingBenchmarkScheduler kbLandScheduler;
    private final KbLandPriceIndexScheduler kbLandPriceIndexScheduler;
    private final MarketIndexPriceSyncScheduler marketIndexPriceSyncScheduler; // ETF 지수 종가 동기화
    private final TradingOpenScheduler openScheduler; // 개장 매매 수동 실행
    private final TradingCloseScheduler closeScheduler; // 마감 매매 수동 실행
    private final ApplicationEventPublisher eventPublisher; // 수동 트리거 감사 기록 — ops가 받아 저장

    private interface InterruptibleAction {
        void run() throws InterruptedException;
    }

    private static final String AUDIT_ACTION = "SCHEDULER_TRIGGER";
    private static final String AUDIT_TARGET_TYPE = "SCHEDULER";

    // 트리거 엔드포인트 공통 골격 — 감사 기록 후 백그라운드 가상 스레드 실행 + 인터럽트/예외 처리
    private void triggerAsync(UUID adminId, String job, String label, InterruptibleAction action) {
        eventPublisher.publishEvent(new AdminActionPerformedEvent(adminId, AUDIT_ACTION, AUDIT_TARGET_TYPE, null, Map.of("job", job)));
        log.info("{} 수동 트리거: adminId={}", label, adminId);
        Thread.ofVirtual().start(() -> {
            try {
                action.run();
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
                log.warn("{} 수동 트리거 인터럽트", label);
            } catch (Exception e) {
                log.error("{} 수동 트리거 오류: {}", label, e.getMessage(), e);
            }
        });
    }

    // KB Land 주택 벤치마크 스케쥴러 수동 트리거 — 수동으로 즉시 실행, 202 반환 후 백그라운드 실행
    @Operation(summary = "KB Land 주택 벤치마크 스케쥴러 수동 트리거", description = "운영 이슈 발생 시 다음 크론까지 기다리지 않고 즉시 실행하며, 202 반환 후 백그라운드에서 처리합니다.")
    @PostMapping("/kbland-housing-benchmark")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void triggerKbLandHousingBenchmark(@AuthenticationPrincipal UUID adminId) {
        triggerAsync(adminId, "kbland-housing-benchmark", "KB Land 주택 벤치마크 스케쥴러", kbLandScheduler::runNow);
    }

    // KB Land 주간 아파트 매매가격지수 스케쥴러 수동 트리거 — 수동으로 즉시 실행, 202 반환 후 백그라운드 실행
    @Operation(summary = "KB Land 주간 아파트 매매가격지수 스케쥴러 수동 트리거", description = "운영 이슈 발생 시 다음 크론까지 기다리지 않고 즉시 실행하며, 202 반환 후 백그라운드에서 처리합니다.")
    @PostMapping("/kbland-price-index")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void triggerKbLandPriceIndex(@AuthenticationPrincipal UUID adminId) {
        triggerAsync(adminId, "kbland-price-index", "KB Land 주간 아파트 매매가격지수 스케쥴러", kbLandPriceIndexScheduler::runNow);
    }

    // KB Land 주간 아파트 매매가격지수 월간 풀 리프레시 수동 트리거 — 과거 값 보정을 다음 달 1일까지 기다리지 않고 즉시 반영
    @Operation(summary = "KB Land 주간 아파트 매매가격지수 월간 풀 리프레시 수동 트리거", description = "20년 전체를 다시 받아 KB Land 과거 값 보정을 즉시 반영하며, 202 반환 후 백그라운드에서 처리합니다.")
    @PostMapping("/kbland-price-index/full-refresh")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void triggerKbLandPriceIndexFullRefresh(@AuthenticationPrincipal UUID adminId) {
        triggerAsync(adminId, "kbland-price-index-full-refresh", "KB Land 주간 아파트 매매가격지수 월간 풀 리프레시", kbLandPriceIndexScheduler::runFullRefreshNow);
    }

    // 벤치마크 ETF 지수 종가 동기화 스케쥴러 수동 트리거 — 09:00 크론을 기다리지 않고 즉시 실행, 202 반환 후 백그라운드 실행
    @Operation(summary = "벤치마크 ETF 지수 종가 동기화 스케쥴러 수동 트리거", description = "운영 이슈 발생 시 다음 크론까지 기다리지 않고 즉시 실행하며, 202 반환 후 백그라운드에서 처리합니다.")
    @PostMapping("/market-index-prices")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void triggerMarketIndexPriceSync(@AuthenticationPrincipal UUID adminId) {
        triggerAsync(adminId, "market-index-prices", "벤치마크 ETF 지수 종가 동기화 스케쥴러", marketIndexPriceSyncScheduler::runNow);
    }

    // 개장 스케쥴러 수동 트리거 — 202 반환 후 백그라운드 실행
    @Operation(summary = "개장 스케쥴러 수동 트리거")
    @PostMapping("/open")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void triggerOpen(@AuthenticationPrincipal UUID adminId) {
        triggerAsync(adminId, "open", "개장 스케쥴러", openScheduler::runNow);
    }

    // 마감은 접수 창 밖이면 실행 단계에서 조용히 거부하고 관리자 알림만 보낸다(개장 runNow는 창 판정 없음) — 응답은 항상 202(CQ-60 현행 유지)
    @Operation(summary = "마감 스케쥴러 수동 트리거")
    @PostMapping("/close")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void triggerClose(@AuthenticationPrincipal UUID adminId) {
        triggerAsync(adminId, "close", "마감 스케쥴러", closeScheduler::runNow);
    }
}
