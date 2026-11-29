package com.kista.tradingcore.trading.adapter.in.web;

import com.kista.shared.contract.trading.OrderResponse;
import com.kista.shared.contract.trading.StrategyResponse;
import com.kista.shared.contract.trading.StrategySummaryResponse;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.domain.model.AdminOrderPageQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.UUID;

// admin의 TradingQueryHttpAdapter가 소비하는 내부 전용 읽기 엔드포인트 — X-Internal-Token 인증
@Tag(name = "내부 API", description = "서버 간 내부 호출 전용 엔드포인트 (X-Internal-Token 인증)")
@RestController
@RequestMapping("/api/internal/trading")
@RequiredArgsConstructor
public class TradingInternalQueryController {

    private final OrderPort orderPort;
    private final StrategyPort strategyPort;

    @Operation(summary = "관리자 주문 조회", description = "관리자 거래내역 조회용. X-Internal-Token 필수. 모든 파라미터 선택 — 정렬 trade_date DESC, id DESC, limit 생략 시 전량.")
    @GetMapping("/orders")
    public List<OrderResponse> listOrders(
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) UUID userId,
            @RequestParam(required = false) UUID accountId,
            @RequestParam(required = false) UUID strategyId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate cursorDate,
            @RequestParam(required = false) UUID cursorId,
            @RequestParam(required = false) Integer limit) {
        return orderPort.findPageForAdmin(new AdminOrderPageQuery(from, to, userId, accountId, strategyId, cursorDate, cursorId, limit))
                .stream().map(TradingContractMapper::toResponse).toList();
    }

    @Operation(summary = "기간 내 distinct 계좌 ID", description = "이상징후 감지용.")
    @GetMapping("/orders/distinct-account-ids")
    public List<UUID> listDistinctAccountIds(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return orderPort.findDistinctAccountIdsByTradeDateBetween(from, to);
    }

    @Operation(summary = "계좌 단건 전략 목록")
    @GetMapping("/accounts/{accountId}/strategies")
    public List<StrategyResponse> listStrategiesByAccount(@PathVariable UUID accountId) {
        return strategyPort.findByAccountId(accountId).stream().map(TradingContractMapper::toResponse).toList();
    }

    @Operation(summary = "계좌 다건 전략 배치 조회", description = "N+1 방지 배치 조회.")
    @PostMapping("/strategies/by-account-ids")
    public Map<UUID, List<StrategyResponse>> listStrategiesByAccountIds(@RequestBody Set<UUID> accountIds) {
        return strategyPort.findByAccountIds(accountIds).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey,
                        e -> e.getValue().stream().map(TradingContractMapper::toResponse).toList()));
    }

    @Operation(summary = "사이클 ID 기준 전략 요약 배치 조회")
    @PostMapping("/strategy-summaries")
    public Map<UUID, StrategySummaryResponse> getStrategySummariesByCycleIds(@RequestBody Set<UUID> cycleIds) {
        return strategyPort.findSummariesByCycleIds(cycleIds).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> TradingContractMapper.toResponse(e.getValue())));
    }
}
