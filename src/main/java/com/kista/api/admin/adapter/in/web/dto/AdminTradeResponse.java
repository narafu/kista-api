package com.kista.api.admin.adapter.in.web.dto;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.OrderTiming;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import org.jspecify.annotations.Nullable;
import com.kista.api.admin.domain.model.AccountSummaryResponse;
import com.kista.api.admin.domain.model.OrderResponse;
import com.kista.api.admin.domain.model.StrategySummaryResponse;
import com.kista.api.user.domain.model.UserSummary;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

// 어드민 거래 내역 응답 DTO
public record AdminTradeResponse(
        @Schema(description = "주문 고유 ID")
        UUID id,
        @Schema(description = "계좌 소유자 사용자 ID")
        @Nullable UUID userId,
        @Schema(description = "소속 계좌 ID")
        UUID accountId,
        @Schema(description = "소속 전략 ID (조회 실패 시 null)")
        @Nullable UUID strategyId,
        @Schema(description = "소속 전략 사이클 ID (리오더 예산 cycleRemaining 키, 사이클 미연결 시 null)")
        @Nullable UUID strategyCycleId,
        @Schema(description = "계좌 소유자 닉네임")
        @Nullable String ownerNickname,    // 계좌 소유자 닉네임
        @Schema(description = "전략 종류 (조회 실패 시 null)", example = "INFINITE")
        @Nullable String strategyType,     // INFINITE | PRIVACY (null 가능)
        @Schema(description = "거래일 (KST)")
        LocalDate tradeDate,
        @Schema(description = "거래 종목", example = "SOXL")
        String ticker,
        @Schema(description = "매매 방향", example = "BUY")
        OrderDirection direction,        // BUY | SELL
        @Schema(description = "주문 유형", example = "LOC")
        OrderType orderType,        // LOC | MOC | LIMIT
        @Schema(description = "접수 시점", example = "AT_OPEN")
        OrderTiming timing,           // AT_OPEN | AT_CLOSE
        @Schema(description = "주문 수량")
        BigDecimal quantity,
        @Schema(description = "주문 가격")
        BigDecimal price,
        @Schema(description = "주문 상태", example = "FILLED")
        OrderStatus status,           // PLACED | FILLED | FAILED
        @Schema(description = "브로커 측 주문 ID")
        @Nullable String externalOrderId,
        @Schema(description = "체결 수량 (미체결 시 null)")
        @Nullable BigDecimal filledQuantity,
        @Schema(description = "체결 가격 (미체결 시 null)")
        @Nullable BigDecimal filledPrice,
        @Schema(description = "price·filledPrice 통화 (Currency name, 계좌를 찾지 못하면 null)", example = "USD")
        @Nullable String currency
) {
    public static AdminTradeResponse from(OrderResponse t, Map<UUID, AccountSummaryResponse> accountMap,
                                          Map<UUID, UserSummary> userMap,
                                          Map<UUID, StrategySummaryResponse> strategySummaryMap) {
        // accountId → userId → nickname 순서로 역방향 조회
        AccountSummaryResponse account = t.accountId() != null ? accountMap.get(t.accountId()) : null;
        UUID userId = account != null ? account.userId() : null;
        UserSummary user = userId != null ? userMap.get(userId) : null;
        String nickname = user != null ? user.nickname() : "(알 수 없음)";
        StrategySummaryResponse strategySummary = t.strategyCycleId() != null ? strategySummaryMap.get(t.strategyCycleId()) : null;
        return new AdminTradeResponse(
                t.id(), userId, t.accountId(),
                strategySummary != null ? strategySummary.strategyId() : null,
                t.strategyCycleId(),
                nickname,
                strategySummary != null ? strategySummary.strategyType().name() : null,
                t.tradeDate(), t.ticker().name(),
                t.direction(), t.orderType(), t.timing(),
                t.quantity(), t.price(), t.status(),
                t.externalOrderId(), t.filledQuantity(), t.filledPrice(),
                account != null ? account.broker().getCurrency().name() : null);
    }
}
