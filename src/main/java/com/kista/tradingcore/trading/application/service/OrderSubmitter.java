package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.broker.application.port.output.BrokerOrderCorrectionPort;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.broker.domain.model.BrokerApiException;
import com.kista.tradingcore.broker.domain.model.CancelInstruction;
import com.kista.tradingcore.broker.domain.model.CancelOutcome;
import com.kista.tradingcore.broker.domain.model.OrderInstruction;
import com.kista.tradingcore.broker.domain.model.OrderResult;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.OrderStateConflictException;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.UUID;

// 주문 1건 증권사 접수 단일 경로 — 선점(PLANNED→SUBMITTING) → 접수 → PLACED/FAILED 기록. 배치 접수 공용
// 결과 불명(I/O·타임아웃 등)은 SUBMITTING으로 남겨 어떤 재실행도 재접수하지 않는다 — 대사·런북 정정 대상
@Component
@Slf4j
class OrderSubmitter {

    enum Outcome { PLACED, REJECTED, INSUFFICIENT_FUNDS, UNKNOWN, SKIPPED }

    static final String METRIC = "kista.orders.submit"; // 접수 결과 지표 — 태그 broker·outcome

    // 지표 결과 — Outcome은 호출자 분기용이라 수동 확인이 필요한 경우(기록 실패·취소 경합)를 구분하지 못해 따로 둔다.
    // 접수 전 취소·정리됐거나 경합 뒤 취소까지 끝난 정상 생략은 세지 않는다
    enum Metric {
        PLACED,
        REJECTED,                  // 확정 거절(FAILED 기록)
        INSUFFICIENT_FUNDS,        // 잔고·수량 부족 거절 — 사용자 조치 사안
        UNKNOWN,                   // 접수 여부 불명 또는 FAILED 기록 실패 — SUBMITTING 잔류
        CLAIM_FAILED,              // 선점 중 DB 오류 — 미접수
        RECORD_FAILED,             // 접수됐으나 PLACED 기록 실패
        CANCEL_AFTER_CHANGE_FAILED // 접수 중 DB 상태가 바뀌었는데 증권사 주문을 취소하지 못함(취소 실패·이미 체결)
    }

    // 접수 결과 — externalOrderId는 PLACED일 때만
    record Submission(Outcome outcome, String externalOrderId) {}

    private final OrderStore orderStore;
    private final BrokerOrderCorrectionPort brokerOrderCorrectionPort;
    private final ApplicationEventPublisher eventPublisher;
    private final MeterRegistry registry;

    OrderSubmitter(OrderStore orderStore, BrokerOrderCorrectionPort brokerOrderCorrectionPort,
                   ApplicationEventPublisher eventPublisher, MeterRegistry registry) {
        this.orderStore = orderStore;
        this.brokerOrderCorrectionPort = brokerOrderCorrectionPort;
        this.eventPublisher = eventPublisher;
        this.registry = registry;
        // 조합별로 0을 미리 등록한다 — Prometheus increase()는 새 시리즈의 첫 값을 증가로 보지 않는다
        for (Broker broker : Broker.values()) {
            for (Metric metric : Metric.values()) count(broker, metric, 0);
        }
    }

    Submission submit(Order order, BrokerAccountRef account, String accountLabel) {
        // 선점 — 그 사이 취소·삭제·재캡 취소됐으면 HTTP를 보내지 않는다
        try {
            orderStore.markSubmitting(order.id());
        } catch (OrderStateConflictException e) {
            log.info("[orderId={}] [accountId={}] 접수 직전 주문이 취소·정리됨 — 접수 생략", order.id(), order.accountId());
            return new Submission(Outcome.SKIPPED, null);
        } catch (Exception e) {
            count(account.broker(), Metric.CLAIM_FAILED, 1);
            // 일시적 DB 오류 — HTTP 없이 이 주문만 건너뛴다(남은 주문 접수는 계속). 커밋 응답 단계 오류면 이미 SUBMITTING일 수 있다
            log.error("{} 접수 선점 실패 — 이 주문 접수 생략",
                    logTag(order), e);
            eventPublisher.publishEvent(new TradingErrorEvent(null, "[%s %s %s 선점 실패] orderId=%s — 미접수(DB 상태 PLANNED 또는 SUBMITTING 확인 필요): %s"
                    .formatted(accountLabel, order.ticker(), order.direction(), order.id(), e.getMessage())));
            return new Submission(Outcome.SKIPPED, null);
        }
        // 선점 직후 종료 요청 — 아직 보내지 않았으므로 확정 실패(Toss는 호출 간격 게이트가 없어 송신 전 인터럽트를 놓친다)
        if (Thread.interrupted()) {
            // FAILED 기록 동안만 플래그를 내린다 — 가상 스레드는 인터럽트 상태로 소켓·커넥션 대기에 들어가면 즉시 끊긴다
            try {
                return rejected(order, account, accountLabel, new InterruptedException("접수 직전 인터럽트(종료 요청) — 미송신"));
            } finally {
                Thread.currentThread().interrupt(); // 호출자 루프가 남은 주문 접수를 중단하도록 복원
            }
        }

        OrderResult result;
        try {
            result = brokerOrderCorrectionPort.place(instructionOf(order), account);
        } catch (Exception e) {
            return BrokerApiException.isRejection(e) ? rejected(order, account, accountLabel, e) : unknown(order, account, accountLabel, e);
        }

        // 증권사 접수 성공 후 DB 동기화 — 실패해도 SUBMITTING이라 재접수되지 않는다(1회 재시도로 창 축소)
        try {
            markPlacedWithRetry(order.id(), result.externalOrderId());
            count(account.broker(), Metric.PLACED, 1);
            return new Submission(Outcome.PLACED, result.externalOrderId());
        } catch (OrderStateConflictException e) {
            cancelRacedOrder(order, result.externalOrderId(), account, accountLabel);
            return new Submission(Outcome.SKIPPED, null);
        } catch (Exception e) {
            count(account.broker(), Metric.RECORD_FAILED, 1);
            log.error("{} 증권사 접수 완료됐으나 DB PLACED 기록 실패 — 수동 확인 필요 (externalOrderId={})",
                    logTag(order), result.externalOrderId(), e);
            eventPublisher.publishEvent(new TradingErrorEvent(null,
                    "[DB 불일치] %s %s %s 증권사 접수 완료 후 PLACED 기록 실패 — orderId=%s, externalOrderId=%s. DB는 SUBMITTING이라 자동 재접수되지 않음 — 런북으로 정정"
                            .formatted(accountLabel, order.ticker(), order.direction(), order.id(), result.externalOrderId())));
            return new Submission(Outcome.UNKNOWN, null);
        }
    }

    // 접수 결과 지표 — 주문·계좌 id는 태그에 넣지 않는다
    private void count(Broker broker, Metric metric, int amount) {
        registry.counter(METRIC, "broker", broker.name().toLowerCase(Locale.ROOT),
                "outcome", metric.name().toLowerCase(Locale.ROOT)).increment(amount);
    }

    // 로그 문맥 접두사 — "[orderId=..] [accountId=..] 방향 종목"
    private static String logTag(Order order) {
        return "[orderId=%s] [accountId=%s] %s %s".formatted(order.id(), order.accountId(), order.direction(), order.ticker());
    }

    // 증권사 접수 지시 — 주문 id를 멱등키로 실어 같은 주문의 재요청을 안전하게 한다(Toss만 사용)
    static OrderInstruction instructionOf(Order order) {
        return new OrderInstruction(order.ticker(), order.direction(), order.orderType(), order.quantity().intValueExact(), order.price(),
                order.id().toString());
    }

    // 확정 거절 — FAILED 기록(그 사이 다른 경로가 상태를 바꿨으면 그 상태 존중)
    // 증권사의 잔고·수량 부족 거절(BUY 주문가능금액·SELL 판매가능수량)은 운영 오류가 아니라 사용자 조치 사안 — 관리자 이벤트 없이 INSUFFICIENT_FUNDS로 돌려 호출자가 사용자 알림으로 묶는다
    private Submission rejected(Order order, BrokerAccountRef account, String accountLabel, Exception e) {
        boolean insufficientFunds = BrokerApiException.isInsufficientFundsRejection(e);
        log.warn("{} 주문 접수 실패{}: {}", logTag(order), insufficientFunds ? (order.direction() == OrderDirection.BUY ? "(잔고 부족)" : "(보유 수량 부족)") : "", e.getMessage());
        if (!insufficientFunds) {
            eventPublisher.publishEvent(new TradingErrorEvent(null, "[%s %s %s 접수 실패] orderId=%s — %s"
                    .formatted(accountLabel, order.ticker(), order.direction(), order.id(), e.getMessage())));
        }
        try {
            orderStore.markFailed(order.id());
        } catch (OrderStateConflictException conflict) {
            log.info("[orderId={}] [accountId={}] 접수 실패 주문이 그 사이 정리됨 — FAILED 기록 생략", order.id(), order.accountId());
        } catch (Exception dbError) {
            // FAILED를 못 써 SUBMITTING 잔류 — 재접수되지 않으므로 결과 불명과 같은 정정 대상
            return unknown(order, account, accountLabel, dbError);
        }
        count(account.broker(), insufficientFunds ? Metric.INSUFFICIENT_FUNDS : Metric.REJECTED, 1);
        return new Submission(insufficientFunds ? Outcome.INSUFFICIENT_FUNDS : Outcome.REJECTED, null);
    }

    // 결과 불명 — 증권사가 접수했을 수 있어 FAILED로 쓰지 않는다(FAILED는 슬롯을 비워 재실행이 같은 leg를 다시 만든다)
    private Submission unknown(Order order, BrokerAccountRef account, String accountLabel, Exception e) {
        count(account.broker(), Metric.UNKNOWN, 1);
        log.error("{} 주문 접수 결과 불명 — SUBMITTING 유지",
                logTag(order), e);
        eventPublisher.publishEvent(new TradingErrorEvent(null,
                "[접수 결과 불명] %s %s %s orderId=%s — %s. 자동 재접수되지 않음 — 증권사 확인 후 런북 정정"
                        .formatted(accountLabel, order.ticker(), order.direction(), order.id(), e.getMessage())));
        return new Submission(Outcome.UNKNOWN, null);
    }

    // PLACED 기록 경합(선점 뒤 다른 경로가 상태를 바꿈) — 증권사 주문을 즉시 취소해 DB와 맞춘다
    private void cancelRacedOrder(Order order, String externalOrderId, BrokerAccountRef account, String accountLabel) {
        try {
            CancelOutcome outcome = brokerOrderCorrectionPort.cancel(new CancelInstruction(order.ticker(), externalOrderId), account);
            boolean filled = switch (outcome) {
                case CANCELLED -> {
                    log.warn("{} 접수 중 DB 주문 상태가 바뀜 — 증권사 주문 즉시 취소 (externalOrderId={})",
                            logTag(order), externalOrderId);
                    yield false;
                }
                case ALREADY_CANCELED -> {
                    // 증권사에서 이미 취소·만료 — DB와 맞는 상태라 알림 불필요
                    log.warn("{} 접수 중 DB 주문 상태가 바뀜 — 증권사에서 이미 취소됨 (externalOrderId={})",
                            logTag(order), externalOrderId);
                    yield false;
                }
                case ALREADY_FILLED -> true;
            };
            if (filled) {
                count(account.broker(), Metric.CANCEL_AFTER_CHANGE_FAILED, 1);
                log.error("{} 접수 중 DB 주문 상태가 바뀌었으나 증권사에서 이미 체결됨 — DB 정정 필요 (externalOrderId={})",
                        logTag(order), externalOrderId);
                eventPublisher.publishEvent(new TradingErrorEvent(null,
                        "[취소 경합] %s %s %s 접수 직후 DB 주문 상태가 바뀌었으나 증권사에서 이미 체결됨 — orderId=%s, externalOrderId=%s. DB 정정 필요"
                                .formatted(accountLabel, order.ticker(), order.direction(), order.id(), externalOrderId)));
            }
        } catch (Exception e) {
            count(account.broker(), Metric.CANCEL_AFTER_CHANGE_FAILED, 1);
            log.error("{} 접수 중 상태가 바뀐 주문의 증권사 취소 실패 — 수동 취소 필요 (externalOrderId={})",
                    logTag(order), externalOrderId, e);
            eventPublisher.publishEvent(new TradingErrorEvent(null,
                    "[취소 경합] %s %s %s 접수 직후 DB 주문 상태가 바뀌어 증권사 취소를 시도했으나 실패 — orderId=%s, externalOrderId=%s. 증권사에서 수동 취소 필요"
                            .formatted(accountLabel, order.ticker(), order.direction(), order.id(), externalOrderId)));
        }
    }

    // 일시적 DB 오류 흡수 — 1초 후 1회 재시도, 2차 실패는 호출측으로 전파 (상태 경합은 재시도로 풀리지 않아 즉시 전파)
    private void markPlacedWithRetry(UUID orderId, String externalOrderId) {
        try {
            orderStore.markPlaced(orderId, externalOrderId);
        } catch (OrderStateConflictException conflict) {
            throw conflict;
        } catch (Exception first) {
            log.warn("[orderId={}] markPlaced 1차 실패 — 1초 후 재시도: {}", orderId, first.getMessage());
            try {
                Thread.sleep(1000);
            } catch (InterruptedException _) {
                Thread.currentThread().interrupt();
            }
            orderStore.markPlaced(orderId, externalOrderId);
        }
    }
}
