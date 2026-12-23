package com.kista.api.app;

import com.kista.api.benchmark.adapter.in.schedule.KbLandHousingBenchmarkScheduler;
import com.kista.api.benchmark.adapter.in.schedule.KbLandPriceIndexScheduler;
import com.kista.api.benchmark.adapter.in.schedule.MarketIndexPriceSyncScheduler;
import com.kista.api.app.dto.SchedulerTriggerResponse;
import com.kista.api.ops.application.event.AdminActionPerformedEvent;
import com.kista.tradingcore.trading.adapter.in.schedule.TradingBatchScheduler;
import com.kista.tradingcore.trading.domain.model.ManualRunCheck;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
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
// 트리거마다 누가 무엇을 눌렀는지 감사 로그(SCHEDULER_TRIGGER)를 남긴다 — 실행 결과가 아니라 접수 기록이다(응답과 같은 시점). 개장·마감 거절은 사유(reasonCode)를 함께 남긴다.
@Slf4j
@RestController
@RequestMapping("/api/admin/scheduler")
@RequiredArgsConstructor
@ConditionalOnWorkerRole
@Tag(name = "Admin", description = "관리자 API")
public class AdminSchedulerController {

    // 컨트롤러 빈이 존재하면 동일 게이트로 스케쥴러 빈도 항상 함께 존재 — null 체크 불필요
    private final KbLandHousingBenchmarkScheduler kbLandScheduler;
    private final KbLandPriceIndexScheduler kbLandPriceIndexScheduler;
    private final MarketIndexPriceSyncScheduler marketIndexPriceSyncScheduler; // ETF 지수 종가 동기화
    private final TradingBatchScheduler tradingBatchScheduler; // 개장·마감 매매 수동 실행
    private final ApplicationEventPublisher eventPublisher; // 수동 트리거 감사 기록 — ops가 받아 저장

    private interface InterruptibleAction {
        void run() throws InterruptedException;
    }

    private static final String AUDIT_ACTION = "SCHEDULER_TRIGGER";
    private static final String AUDIT_TARGET_TYPE = "SCHEDULER";

    // 트리거 엔드포인트 공통 골격 — 감사 기록 후 백그라운드 가상 스레드 실행 + 인터럽트/예외 처리
    private void triggerAsync(UUID adminId, String job, String label, InterruptibleAction action) {
        audit(adminId, Map.of("job", job));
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

    // 벤치마크 ETF 지수 종가 동기화 스케쥴러 수동 트리거 — 09:00 크론을 기다리지 않고 즉시 실행, 202 반환 후 백그라운드 실행
    @Operation(summary = "벤치마크 ETF 지수 종가 동기화 스케쥴러 수동 트리거", description = "운영 이슈 발생 시 다음 크론까지 기다리지 않고 즉시 실행하며, 202 반환 후 백그라운드에서 처리합니다.")
    @PostMapping("/market-index-prices")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void triggerMarketIndexPriceSync(@AuthenticationPrincipal UUID adminId) {
        triggerAsync(adminId, "market-index-prices", "벤치마크 ETF 지수 종가 동기화 스케쥴러", marketIndexPriceSyncScheduler::runNow);
    }

    // 개장·마감은 받을 수 있는지 먼저 판정해 응답한다 — 거절은 실행 스레드를 띄우지 않는다. 받은 뒤의 재판정 실패는 관리자 알림으로만 간다
    @Operation(summary = "개장 스케쥴러 수동 트리거", description = "접수하면 202 반환 후 백그라운드에서 주문을 냅니다. 받을 수 없으면 200과 거절 사유를 반환하고 실행하지 않습니다.")
    @ApiResponse(responseCode = "202", description = "접수함 — 실행은 백그라운드")
    @ApiResponse(responseCode = "200", description = "접수하지 않음 — reasonCode 참고")
    @PostMapping("/open")
    public ResponseEntity<SchedulerTriggerResponse> triggerOpen(@AuthenticationPrincipal UUID adminId) {
        return triggerTrading(adminId, "open", "개장 스케쥴러", tradingBatchScheduler.checkOpenNow(), tradingBatchScheduler::runOpenNow);
    }

    @Operation(summary = "마감 스케쥴러 수동 트리거", description = "접수하면 202 반환 후 백그라운드에서 주문을 냅니다. 받을 수 없으면 200과 거절 사유를 반환하고 실행하지 않습니다.")
    @ApiResponse(responseCode = "202", description = "접수함 — 실행은 백그라운드")
    @ApiResponse(responseCode = "200", description = "접수하지 않음 — reasonCode 참고")
    @PostMapping("/close")
    public ResponseEntity<SchedulerTriggerResponse> triggerClose(@AuthenticationPrincipal UUID adminId) {
        return triggerTrading(adminId, "close", "마감 스케쥴러", tradingBatchScheduler.checkCloseNow(), tradingBatchScheduler::runCloseNow);
    }

    private ResponseEntity<SchedulerTriggerResponse> triggerTrading(UUID adminId, String job, String label, ManualRunCheck check, InterruptibleAction action) {
        SchedulerTriggerResponse response = SchedulerTriggerResponse.from(check);
        if (response.accepted()) {
            triggerAsync(adminId, job, label, action);
            return ResponseEntity.accepted().body(response);
        }
        audit(adminId, Map.of("job", job, "reasonCode", check.rejectReason().name()));
        log.info("{} 수동 트리거 거절: adminId={}, 사유={}", label, adminId, check.rejectReason());
        return ResponseEntity.ok(response);
    }

    private void audit(UUID adminId, Map<String, Object> payload) {
        eventPublisher.publishEvent(new AdminActionPerformedEvent(adminId, AUDIT_ACTION, AUDIT_TARGET_TYPE, null, payload));
    }
}
