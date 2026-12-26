package com.kista.tradingcore.trading.adapter.in.web;

import com.kista.tradingcore.trading.adapter.in.web.dto.*;
import com.kista.shared.platform.web.DateRangeQuery;
import org.springdoc.core.annotations.ParameterObject;
import com.kista.tradingcore.trading.application.service.DcaConfigService;
import com.kista.tradingcore.trading.application.service.DcaExecutionQueryService;
import com.kista.tradingcore.trading.domain.model.StrategyOrderFilter;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.platform.page.Items;
import com.kista.tradingcore.trading.domain.model.DcaExecutionFilter;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import com.kista.tradingcore.trading.application.service.CapitalAdjustmentService;
import com.kista.tradingcore.trading.application.service.StrategyService;
import com.kista.tradingcore.trading.application.service.TradingExecutionFacade;
import com.kista.tradingcore.trading.application.service.VrReconfigureService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;

@Tag(name = "거래 사이클", description = "계좌별 매매 사이클 등록·조회·수정·삭제·일시중지·재개")
@RestController
@RequiredArgsConstructor
public class TradingCycleController {

    private final StrategyService tradingCycle;                  // CRUD + pause/resume + 이력·주문·시드 미리보기
    private final TradingExecutionFacade tradingExecution;      // 주문 취소
    private final VrReconfigureService vrReconfigure;            // VR 전략 운영 중 재설정
    private final CapitalAdjustmentService capitalAdjustment;     // 진행 중 사이클 투자금 추가·인출(전 종류)
    private final DcaConfigService dcaConfig;                    // DCA 설정 수정
    private final DcaExecutionQueryService dcaExecutionQueryService;           // DCA 회차 이력 조회
    private final Clock clock;                                   // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // 로그인 사용자의 전 계좌 전략 목록 — 모바일 전략 탭용
    @Operation(summary = "내 전체 거래 사이클 목록", description = "[전량형: 사용자의 전략 수 — 구조적으로 작다] 로그인 사용자의 전 계좌 전략.")
    @GetMapping("/api/trading-cycles")
    public Items<TradingCycleResponse> listMine(@AuthenticationPrincipal UUID userId,
                                                @RequestParam(defaultValue = "false") boolean includeArchived) {
        return Items.of(tradingCycle.listByUserId(userId, includeArchived).stream()
                .map(TradingCycleResponse::from)
                .toList());
    }

    // 계좌의 거래 사이클 목록 조회
    @Operation(summary = "거래 사이클 목록 조회", description = "[전량형: 계좌의 전략 수]")
    @GetMapping("/api/accounts/{accountId}/trading-cycles")
    public Items<TradingCycleResponse> list(
            @PathVariable UUID accountId,
            @AuthenticationPrincipal UUID userId) {
        return Items.of(tradingCycle.listByAccountId(accountId, userId).stream()
                .map(TradingCycleResponse::from)
                .toList());
    }

    // 거래 사이클 등록
    @Operation(summary = "거래 사이클 등록")
    @PostMapping("/api/accounts/{accountId}/trading-cycles")
    @ResponseStatus(HttpStatus.CREATED) // OpenAPI 문서용 — springdoc은 ResponseEntity.created()에서 201을 추론하지 못해 200으로 적는다(kista-ui api-types 계약)
    public ResponseEntity<TradingCycleResponse> register(
            @PathVariable UUID accountId,
            @AuthenticationPrincipal UUID userId,
            @Valid @RequestBody TradingCycleRequest request) {
        TradingCycleResponse body = TradingCycleResponse.forRegistration(
                tradingCycle.register(userId, accountId, request.toRegisterCommand()), ZonedDateTime.now(clock));
        // 201 + 신규 리소스 URI
        return ResponseEntity.created(URI.create("/api/trading-cycles/" + body.id())).body(body);
    }

    // 거래 사이클 단건 조회 — 등록 201 Location 대상
    @Operation(summary = "거래 사이클 단건 조회")
    @GetMapping("/api/trading-cycles/{id}")
    public TradingCycleResponse get(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        return TradingCycleResponse.from(tradingCycle.getById(id, userId));
    }

    // 거래 사이클 수정 (사이클 재시작 정책 등 메타 변경)
    @Operation(summary = "거래 사이클 수정")
    @PutMapping("/api/trading-cycles/{id}")
    public TradingCycleResponse update(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId,
            @RequestBody TradingCycleRequest request) {
        return TradingCycleResponse.from(
                tradingCycle.update(id, userId, request.toUpdateCommand())
        );
    }

    // VR 전략 운영 중 재설정 — 밴드·주기·적립금·램프만. 새 버전만 발급하고 다음 롤오버부터 반영
    @Operation(summary = "VR 전략 운영 중 재설정", description = "새 설정 버전만 발급하고 현재 사이클·미체결 주문은 그대로 둔다. 다음 롤오버부터 반영된다(시작 전이면 바로 반영)")
    @PutMapping("/api/trading-cycles/{id}/vr-config")
    public TradingCycleResponse reconfigureVr(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId,
            @Valid @RequestBody VrConfigRequest request) {
        vrReconfigure.reconfigure(id, userId, request.toCommand());
        return TradingCycleResponse.from(tradingCycle.getById(id, userId));
    }

    // 등록 검증 전용 — 등록과 같은 body로 저장 없이 해석·검증만, 통과·거절 모두 200
    @Operation(summary = "거래 사이클 등록 검증", description = "등록과 같은 해석·검증 경로를 저장 없이 태운다. 등록이 400·409로 거절할 입력은 fieldErrors로 돌려준다(소유권 실패는 403/404)")
    @PostMapping("/api/accounts/{accountId}/trading-cycle-validations")
    public StrategyValidationResponse validateRegistration(
            @PathVariable UUID accountId,
            @AuthenticationPrincipal UUID userId,
            @Valid @RequestBody TradingCycleRequest request) {
        return StrategyValidationResponse.from(tradingCycle.validateRegistration(userId, accountId, request.toRegisterCommand()));
    }

    // 수정 검증 전용 — PUT /api/trading-cycles/{id}와 같은 body
    @Operation(summary = "거래 사이클 수정 검증")
    @PostMapping("/api/trading-cycles/{id}/update-validations")
    public StrategyValidationResponse validateUpdate(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId,
            @RequestBody TradingCycleRequest request) {
        return StrategyValidationResponse.from(tradingCycle.validateUpdate(id, userId, request.toUpdateCommand()));
    }

    // VR 재설정 검증 전용 — PUT /api/trading-cycles/{id}/vr-config와 같은 body, 현재가 조회 외 외부 호출·저장 없음
    @Operation(summary = "VR 재설정 검증")
    @PostMapping("/api/trading-cycles/{id}/vr-config-validations")
    public StrategyValidationResponse validateVrConfig(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId,
            @Valid @RequestBody VrConfigRequest request) {
        return StrategyValidationResponse.from(vrReconfigure.validate(id, userId, request.toCommand()));
    }

    // 진행 중 사이클 투자금 추가 — 모든 전략이 사이클 유지·최신 포지션 갱신(VR은 주식 추가분만큼 V 가산)
    @Operation(summary = "진행 중 사이클 투자금 추가", description = "모든 전략이 현재 사이클 안에서 바로 반영한다. 주식 추가 매수단가는 전략 메타 requiresCapitalSharePrice가 true면 필수, false면 비울 때 현재가")
    @PostMapping("/api/trading-cycles/{id}/capital-injection")
    public TradingCycleResponse injectCapital(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId,
            @Valid @RequestBody CapitalInjectionRequest request) {
        capitalAdjustment.inject(id, userId, request.toCommand());
        return TradingCycleResponse.from(tradingCycle.getById(id, userId));
    }

    // 진행 중 사이클 투자금 인출 — 모든 전략이 예수금·주식(평단 원가) 차감, 브로커 호출·주문 취소 없음
    @Operation(summary = "진행 중 사이클 투자금 인출", description = "모든 전략이 현재 사이클 안에서 바로 반영한다. 주식은 평단 원가로 원금에서 빠지고, VR은 V를 남은 수량 비율로 줄이며 전량 인출은 거절한다")
    @PostMapping("/api/trading-cycles/{id}/capital-withdrawal")
    public TradingCycleResponse withdrawCapital(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId,
            @Valid @RequestBody CapitalWithdrawalRequest request) {
        capitalAdjustment.withdraw(id, userId, request.toCommand());
        return TradingCycleResponse.from(tradingCycle.getById(id, userId));
    }

    // DCA 설정 수정 — 새 버전 발급, 사이클 유지. 종목은 변경 불가(요청에 없음), 규칙별 방향 변경은 허용
    @Operation(summary = "DCA 설정 수정")
    @PutMapping("/api/trading-cycles/{id}/dca-config")
    public TradingCycleResponse reconfigureDca(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId,
            @Valid @RequestBody DcaConfigRequest request) {
        dcaConfig.updateConfig(id, userId, request.toDomain());
        return TradingCycleResponse.from(tradingCycle.getById(id, userId));
    }

    // 거래 사이클 삭제
    @Operation(summary = "거래 사이클 삭제", description = "미체결 주문을 증권사에 취소한 뒤 전략을 삭제 처리(소프트 삭제, 사이클·포지션·주문은 이력으로 남고 조회에서 숨김). 취소에 실패한 주문이 있으면 400으로 중단.")
    @DeleteMapping("/api/trading-cycles/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        tradingCycle.delete(id, userId);
    }

    // 거래 사이클 일시중지 (ACTIVE → PAUSED)
    @Operation(summary = "거래 사이클 일시중지", description = "오늘 미체결 주문을 정리(PLANNED 삭제·PLACED 증권사 취소)한 뒤 PAUSED로 바꾼다. 취소 실패분은 관리자에게 알리고 일시중지는 진행하며, 취소·실패 건수를 응답에 담는다.")
    @PatchMapping("/api/trading-cycles/{id}/pause")
    public CancelOrdersResponse pause(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        return CancelOrdersResponse.from(tradingCycle.pause(id, userId));
    }

    // 거래 사이클 보관 (→ ARCHIVED, 해제 없음)
    @Operation(summary = "전략 종료", description = "보유 수량이 없고 당일 접수 주문이 마감 반영된 전략만 종료한다. 미체결 주문을 정리한 뒤 ARCHIVED로 바꾸며 되돌릴 수 없다.")
    @PatchMapping("/api/trading-cycles/{id}/archive")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void archive(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        tradingCycle.archive(id, userId);
    }

    // 거래 사이클 재개 (PAUSED → ACTIVE)
    @Operation(summary = "거래 사이클 재개")
    @PatchMapping("/api/trading-cycles/{id}/resume")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void resume(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        tradingCycle.resume(id, userId);
    }

    // 오늘 등록된 사이클 주문 전체 취소 — PLANNED 삭제 + PLACED 증권사 취소 (best-effort)
    @Operation(summary = "사이클 주문 전체 취소 (오늘 PLANNED + PLACED 주문 전체)")
    @DeleteMapping("/api/trading-cycles/{id}/execute")
    public CancelOrdersResponse cancelExecute(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        return CancelOrdersResponse.from(tradingExecution.cancelByCycle(id, userId));
    }

    // 일시중지 때 취소하지 못한 주문 다시 취소 — PAUSED일 때만(운영 중 전략의 주문은 건드리지 않는다)
    @Operation(summary = "일시중지된 전략의 남은 주문 취소", description = "PAUSED 전략의 오늘 미체결 주문을 다시 정리한다(PLANNED 삭제·PLACED 증권사 취소). PAUSED가 아니면 아무것도 취소하지 않고 409. 처리 도중 재개돼도 재개 뒤 나온 주문은 취소하지 않는다.")
    @DeleteMapping("/api/trading-cycles/{id}/paused-orders")
    public CancelOrdersResponse cancelPausedOrders(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        return CancelOrdersResponse.from(tradingExecution.cancelPausedOrders(id, userId));
    }

    // 전략(사이클) 기준 다음 주문 미리보기 — DB 저장 없음, 휴장·상태 무관 강제 계산
    @Operation(summary = "전략 다음 주문 미리보기")
    @GetMapping("/api/trading-cycles/{id}/preview")
    public NextOrdersResponse preview(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        return NextOrdersResponse.from(tradingExecution.preview(id, userId));
    }

    // 계좌 내 전략 전체 다음 주문 미리보기 일괄 조회 — 전략 목록 화면에서 전략별 N회 호출 대신 1회로 축소
    @Operation(summary = "계좌 내 전략 전체 다음 주문 미리보기 일괄 조회", description = "[전량형: 계좌의 전략 수 — 전략 id → 미리보기 맵]")
    @GetMapping("/api/accounts/{accountId}/trading-cycles/previews")
    public Map<UUID, NextOrdersResponse> previewBatch(
            @PathVariable UUID accountId,
            @AuthenticationPrincipal UUID userId) {
        return tradingExecution.previewBatch(accountId, userId).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> NextOrdersResponse.from(e.getValue())));
    }

    // 전략 등록/수정 폼용 최소시드·기준가 미리보기
    @Operation(summary = "전략 최소 투자금·기준가 미리보기")
    @GetMapping("/api/accounts/{accountId}/strategy-seed-preview")
    public StrategySeedPreviewResponse seedPreview(
            @PathVariable UUID accountId,
            @AuthenticationPrincipal UUID userId,
            @RequestParam StrategyType type,
            @RequestParam StrategyTicker ticker,
            @RequestParam(defaultValue = "20") int divisionCount) {
        return StrategySeedPreviewResponse.from(
                tradingCycle.strategySeedPreview(accountId, userId, type, ticker, divisionCount));
    }

    // 전략(사이클) 기준 거래 이력 조회 — 커서 기반 페이지네이션
    @Operation(summary = "전략 거래 이력 조회", description = "[페이지형] 전략(사이클) 기준 거래 이력. 정렬: 기록 시각 내림차순, id 내림차순. from·to는 기록일(KST, 둘 다 포함) 필터이며 to는 모든 페이지에 적용된다. 기간: range(메타 dateRangePresets) 또는 from·to, 함께 쓰면 400. cursor는 이전 응답의 nextCursor(불투명 값)를 그대로 넘긴다.")
    @GetMapping("/api/trading-cycles/{id}/history")
    public CursorPage<CycleHistoryResponse> getStrategyHistory(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId,
            @ParameterObject DateRangeQuery period,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer size) {
        // size 기본값·상한은 PageQuery가 정하고, 커서 해석은 서비스가 한다
        var bounds = period.resolve(LocalDate.now(clock));
        return tradingCycle.getByStrategy(id, userId, bounds.from(), bounds.to(), PageQuery.of(cursor, size))
                .map(CycleHistoryResponse::from);
    }

    // 전략(사이클) 기준 주문 내역 조회 — 사용자 전략 상세 화면용
    @Operation(summary = "전략 주문 내역 조회", description = "[페이지형] 전략 기준 주문 내역. 정렬: 매매일 내림차순, id 내림차순(id는 UUID v7이라 같은 날 주문은 대체로 생성 역순이며 2026-10-13 이전 v4 행은 id 순). 필터 from·to(매매일, 둘 다 포함)·direction·orderType·status는 전부 선택이고 서버 기본값이 없다. 기간: range(메타 dateRangePresets) 또는 from·to, 함께 쓰면 400. cursor는 이전 응답의 nextCursor(불투명 값)를 그대로 넘긴다.")
    @GetMapping("/api/trading-cycles/{id}/orders")
    public CursorPage<StrategyOrderResponse> getStrategyOrders(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId,
            @ParameterObject DateRangeQuery period,
            @RequestParam(required = false) OrderDirection direction,
            @RequestParam(required = false) OrderType orderType,
            @RequestParam(required = false) OrderStatus status,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer size) {
        var bounds = period.resolve(LocalDate.now(clock));
        StrategyOrderFilter filter = new StrategyOrderFilter(bounds.from(), bounds.to(), direction, orderType, status);
        return tradingCycle.getOrdersByStrategy(id, userId, filter, PageQuery.of(cursor, size))
                .map(StrategyOrderResponse::from);
    }

    // DCA 회차 이력 — 거래일 DESC 커서 페이지 (미주문 사유 포함)
    @Operation(summary = "DCA 회차 이력 조회", description = "[페이지형] DCA 회차 이력(미주문 사유 포함). 정렬: 거래일 내림차순, 같은 날은 현재 전략 버전의 규칙 순서(삭제된 규칙은 맨 뒤), id 내림차순. 필터 from·to(거래일, 둘 다 포함)·direction·ruleKey는 전부 선택. 기간: range(메타 dateRangePresets) 또는 from·to, 함께 쓰면 400. cursor는 이전 응답의 nextCursor(불투명 값)를 그대로 넘긴다.")
    @GetMapping("/api/trading-cycles/{id}/dca-executions")
    public CursorPage<DcaExecutionResponse> listDcaExecutions(
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId,
            @ParameterObject DateRangeQuery period,
            @RequestParam(required = false) OrderDirection direction,
            @RequestParam(required = false) String ruleKey,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer size) {
        var bounds = period.resolve(LocalDate.now(clock));
        DcaExecutionFilter filter = new DcaExecutionFilter(bounds.from(), bounds.to(), direction, ruleKey);
        return dcaExecutionQueryService.list(id, userId, filter, PageQuery.of(cursor, size))
                .map(DcaExecutionResponse::from);
    }
}
