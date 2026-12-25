package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.trading.application.event.TradingReportReadyEvent;
import com.kista.tradingcore.trading.domain.model.TradeLegSummary;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.broker.domain.model.Execution;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.trading.domain.model.*;
import com.kista.shared.kernel.NotificationType;
import com.kista.tradingcore.trading.application.port.output.*;
import com.kista.tradingcore.broker.domain.model.CancelInstruction;
import com.kista.tradingcore.broker.domain.model.CancelOutcome;
import com.kista.tradingcore.broker.application.port.output.BrokerOrderCorrectionPort;
import com.kista.tradingcore.broker.application.port.output.ExecutionPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import com.kista.shared.platform.time.TimeZones;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;

// 체결 조회 + 알림 발송 (포지션 저장은 CyclePositionPersistor에 위임)
@Component
@RequiredArgsConstructor
@Slf4j
class TradingReporter {

    private final ExecutionPort executionPort;

    private final BrokerOrderCorrectionPort brokerOrderCorrectionPort;
    private final OrderPort orderPort;                              // 주문 체결 상태 갱신
    private final CyclePositionPersistor cyclePositionPersistor;   // 포지션 스냅샷 저장 위임
    private final ApplicationEventPublisher eventPublisher;        // 리포트/SSE 알림 이벤트 발행
    private final Clock clock;                                     // 지난 거래일 재리포트 판정

    void recordAndNotify(LocalDate today, BatchContext ctx, AccountBalance balance,
                         BigDecimal closingPrice, List<Order> mainOrders, PrivacyTradeBase privacyBase) {
        Strategy strategy = ctx.strategy();
        TradingAccount account = ctx.account();
        TradingUserProfile userProfile = ctx.userProfile();
        warnLeftoverSubmitting(today, ctx);
        // 장마감 후에도 체결 가능한 잔여 PLACED 주문을 취소 — 애프터마켓 체결이 CANCELLED로 오기록되는 것을 방지
        // 취소는 그 거래일의 미국 날짜가 끝나기 전에만 — 이후엔 주문이 이미 만료됐고, 주문번호가 일자별 채번이라 같은 번호의 새 거래일 주문을 취소할 수 있다
        // (지난 거래일 재리포트뿐 아니라 같은 KST 날짜라도 다음 거래일 개장 뒤에 도는 매시 재시도 포함)
        boolean cancellable = LocalDate.now(clock.withZone(TimeZones.NY)).isBefore(today);
        LeftoverCancel leftover = cancellable ? cancelUnresolvedOrders(mainOrders, account) : LeftoverCancel.NONE;

        // today는 KST — Toss는 KST 날짜 그대로 전달
        List<Execution> executions = executionPort.getExecutions(today, today, strategy.ticker(), account.brokerRef());
        // 원장 = 우리 매매 원칙의 기록, 외부 매매는 수동 보정으로만 반영 — 자기 주문(externalOrderId) 체결만 사용
        // 당일 취소된 주문(CANCELLED)도 부분 체결분이 있을 수 있어 자기 주문에 포함 — 수동 체결 보정 FILLED 행(UNKNOWN_LEG)은 포지션을 직접 기록했으므로 제외
        // 외부 주문번호가 없는 체결은 우리 것이 아닌 것으로 본다 (ownIds에 null이 없어 걸러짐)
        List<Order> cancelledOrders = orderPort.findCancelledByCycleAndDate(ctx.currentCycle().id(), today);
        Set<String> ownIds = Stream.concat(mainOrders.stream(), cancelledOrders.stream())
                .map(Order::externalOrderId).filter(Objects::nonNull).collect(Collectors.toSet());
        executions = executions.stream().filter(e -> ownIds.contains(e.externalOrderId())).toList();
        log.info("[accountId={}] 체결 내역 {}건 조회", account.id(), executions.size());
        requireUsableFills(leftover, executions);

        // 체결 결과로 매매 후 잔고 계산 (체결 없으면 pre-trade 그대로)
        List<AccountBalance.Fill> fills = executions.stream()
                .map(ExecutionFillMapper::toFill)
                .toList();
        AccountBalance postBalance = balance.applyExecutions(fills);
        // 접수된 주문별 체결 현황 기록 (FILLED / PARTIALLY_FILLED) — 포지션 저장(rotation 포함)보다 먼저:
        // rotation 실패가 예외로 끝나도 주문이 PLACED로 남지 않게 한다 (리포트 마커가 이미 찍혀 재개로도 복구되지 않음)
        markFilledOrders(mainOrders, cancelledOrders, executions);

        cyclePositionPersistor.saveCyclePosition(today, postBalance, ctx, closingPrice, privacyBase);

        // TRADING_ALERT 알림 활성 여부 확인(기본값 true) 후 리포트/SSE 알림 이벤트 발행 — 실제 발송은 TradingReportNotifier에 위임
        TradingReport report = buildReport(today, strategy.type(), strategy.ticker(), executions);
        boolean reportEnabled = userProfile.isNotificationEnabled(NotificationType.TRADING_ALERT);
        List<TradeLegSummary> legs = executions.stream()
                .map(e -> new TradeLegSummary(e.direction(), e.ticker(), e.quantity(), e.price(), e.amount()))
                .toList();
        eventPublisher.publishEvent(new TradingReportReadyEvent(userProfile.userId(), account.id(), strategy.id(), account.nickname(), report, legs, reportEnabled));
        log.info("[accountId={}] 매매 리포트 이벤트 발행 완료 (executions={}건)", account.id(), executions.size());
    }

    // 체결 조회 전 잔여 PLACED 주문을 증권사에 취소 요청 — 전 증권사 공통.
    // 정규장 지정가 주문은 Toss·Meritz에서 애프터장까지 살아 있어(Meritz 10-29 실측: 06:10 KST 체결) 명시 취소가 필요하고,
    // 장 마감 시 만료되는 주문(LOC 등)은 어댑터가 ALREADY_FILLED/ALREADY_CANCELED로 반환해 조용히 넘긴다(포트 계약).
    // 한 주문이 실패해도 나머지 취소와 체결 조회는 계속하고, 취소 자체 실패는 관리자에게 알린다. 결과는 체결 내역과 대조한다.
    private LeftoverCancel cancelUnresolvedOrders(List<Order> mainOrders, TradingAccount account) {
        Set<String> filledIds = new HashSet<>();
        List<Order> failed = new ArrayList<>();
        for (Order order : mainOrders) {
            if (order.status() != OrderStatus.PLACED || order.externalOrderId() == null) continue;
            try {
                CancelOutcome outcome = brokerOrderCorrectionPort
                        .cancel(new CancelInstruction(order.ticker(), order.externalOrderId()), account.brokerRef());
                if (outcome == CancelOutcome.ALREADY_FILLED) filledIds.add(order.externalOrderId());
                boolean cancelled = switch (outcome) {
                    case CANCELLED -> true;
                    case ALREADY_FILLED, ALREADY_CANCELED -> false; // 취소 시점 이미 체결·만료 — 예상된 경합, 관리자 알림 불필요
                };
                if (cancelled) {
                    log.info("[orderId={}] 마감 후 잔여 주문 취소 완료", order.id());
                } else {
                    log.info("[orderId={}] 취소 시점 이미 종결({}) — 취소 생략", order.id(), outcome);
                }
            } catch (Exception e) {
                failed.add(order);
                log.warn("[orderId={}] 마감 후 잔여 주문 취소 실패: {}", order.id(), e.getMessage());
                eventPublisher.publishEvent(new TradingErrorEvent(null, "[%s %s 잔여 주문 취소 실패] orderId=%s — %s"
                        .formatted(account.nickname(), order.ticker(), order.id(), e.getMessage())));
            }
        }
        return new LeftoverCancel(filledIds, failed);
    }

    // 원장에 반영할 수 없는 체결 내역이면 실패시켜 다음 리포트 재시도가 이어받게 한다(아직 아무것도 기록하지 않았다)
    // — 전량 체결됐다는 주문이 내역에 없으면 반영이 늦은 것이고, 취소에 실패한 주문이 전량 체결이 아니면 애프터장에서 더 체결될 수 있고,
    // 체결 금액이 0이면(단가·금액 누락) 평단·예수금이 어긋난다
    // 취소 실패로 미루는 것은 취소를 시도하는 동안(그 거래일의 미국 날짜가 끝나기 전)뿐이라 다음 개장 전에 체결 내역대로 확정된다
    private static void requireUsableFills(LeftoverCancel leftover, List<Execution> executions) {
        Set<String> missing = new TreeSet<>(leftover.filledIds());
        executions.forEach(e -> missing.remove(e.externalOrderId()));
        if (!missing.isEmpty()) {
            throw new IllegalStateException("주문 " + missing + "은 증권사가 체결 완료로 답했지만 체결 내역에 없습니다.");
        }
        Map<String, OrderFill> fills = OrderFill.byExternalOrderId(executions);
        List<String> unresolved = leftover.failed().stream()
                .filter(order -> !isFullyFilled(order, fills.get(order.externalOrderId())))
                .map(Order::externalOrderId).sorted().toList();
        if (!unresolved.isEmpty()) {
            throw new IllegalStateException("주문 " + unresolved + "은 취소에 실패했고 전량 체결도 확인되지 않아 마감 리포트를 미룹니다.");
        }
        executions.stream().filter(e -> e.amount().signum() <= 0).findFirst().ifPresent(e -> {
            throw new IllegalStateException("주문 " + e.externalOrderId() + "의 체결 금액이 없습니다.");
        });
    }

    // 체결 합계가 주문 수량 이상 — 더 체결될 잔량이 없다
    private static boolean isFullyFilled(Order order, OrderFill fill) {
        return fill != null && order.quantity() != null && fill.quantity().compareTo(order.quantity()) >= 0;
    }

    // 마감 후 잔여 주문 취소 결과
    private record LeftoverCancel(
            Set<String> filledIds, // 증권사가 이미 전량 체결됐다고 답한 주문번호
            List<Order> failed     // 취소에 실패해 아직 살아 있을 수 있는 주문
    ) {
        static final LeftoverCancel NONE = new LeftoverCancel(Set.of(), List.of()); // 취소를 시도하지 않음
    }

    // 접수 주문과 실체결 내역을 externalOrderId 기준으로 매칭하여 FILLED / PARTIALLY_FILLED 기록
    // 취소 전 부분 체결된 CANCELLED 주문은 상태를 유지한 채 체결 수량·가중평균가만 기록 — 원장에 반영된 체결을
    // 원금 집계(filled_quantity > 0)도 같이 보게 한다. 상태를 바꾸면 리포트 재개 시 ownIds에서 빠져 원장이 체결을 잃는다
    private void markFilledOrders(List<Order> mainOrders, List<Order> cancelledOrders, List<Execution> executions) {
        // externalOrderId → 체결 목록 그룹핑 (1:N 체결 허용)
        Map<String, OrderFill> byOrderId = OrderFill.byExternalOrderId(executions);

        for (Order order : cancelledOrders) {
            OrderFill fill = order.externalOrderId() == null ? null : byOrderId.get(order.externalOrderId());
            if (fill == null) continue;
            orderPort.markFilled(order.id(), fill.quantity(), fill.avgPrice(), OrderStatus.CANCELLED);
            log.info("[orderId={}] 취소 전 부분 체결 기록 — CANCELLED 유지, 체결수량={}", order.id(), fill.quantity());
        }

        // 리포트 재개는 상태 무관 당일 주문을 mainOrders로 넘긴다 — 취소 주문은 위에서 처리했으니 FILLED로 뒤집지 않는다
        Set<UUID> cancelledIds = cancelledOrders.stream().map(Order::id).collect(Collectors.toSet());
        for (Order order : mainOrders) {
            if (order.externalOrderId() == null || cancelledIds.contains(order.id())) continue;
            OrderFill fill = byOrderId.get(order.externalOrderId());
            if (fill == null) {
                // 체결 내역 없음 → 미체결(LOC/MOC 당일 자동 취소) → CANCELLED
                orderPort.markCancelled(order.id());
                log.info("[orderId={}] 미체결 → CANCELLED", order.id());
                continue;
            }

            int filledQuantity = fill.quantity().intValueExact();

            int orderedQuantity = order.quantity() != null ? order.quantity().intValueExact() : 0;
            OrderStatus newStatus = filledQuantity >= orderedQuantity
                    ? OrderStatus.FILLED
                    : OrderStatus.PARTIALLY_FILLED;

            orderPort.markFilled(order.id(), fill.quantity(), fill.avgPrice(), newStatus);
            log.info("[orderId={}] {} → {}, 체결수량={}/{}", order.id(), order.status(), newStatus, filledQuantity, orderedQuantity);
        }
    }

    private TradingReport buildReport(LocalDate today, StrategyType strategyType, StrategyTicker ticker, List<Execution> executions) {
        BigDecimal totalBought = executions.stream()
                .filter(e -> e.direction() == OrderDirection.BUY)
                .map(Execution::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal totalSold = executions.stream()
                .filter(e -> e.direction() == OrderDirection.SELL)
                .map(Execution::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return new TradingReport(today, strategyType, ticker, totalBought, totalSold);
    }

    // 접수 결과 불명(SUBMITTING) 잔류 — 체결 매칭(PLACED만)에서 빠져 실제 체결 시 포지션이 어긋나므로 런북 정정·수동 체결 보정을 알린다
    private void warnLeftoverSubmitting(LocalDate today, BatchContext ctx) {
        List<UUID> leftoverIds = orderPort.findSubmittingByCycleAndDate(ctx.currentCycle().id(), today).stream()
                .map(s -> s.order().id()).toList();
        if (leftoverIds.isEmpty()) return;
        log.error("[accountId={}] 리포트 시점 SUBMITTING 잔류 — 리포트 제외: {}", ctx.account().id(), leftoverIds);
        eventPublisher.publishEvent(new TradingErrorEvent(null,
                "[접수 결과 불명 — 리포트 제외] %s %s 거래일 %s orderId=%s — 증권사 확인 후 런북 정정, 체결분은 수동 체결 보정"
                        .formatted(ctx.account().nickname(), ctx.strategy().ticker(), today, leftoverIds)));
    }
}

