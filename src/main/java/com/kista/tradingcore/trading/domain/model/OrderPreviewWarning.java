package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderTiming;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.modulith.NamedInterface;

// 다음 주문 미리보기 경고 — kista-ui computeOrderReadiness 판정을 옮긴 SSOT. 미리보기의 점검값(ledgerCheck·droppedSellQuantity·accountCashCheck·accountHoldingsCheck)과 주문 목록에서만 파생한다
// 다음 주문 응답의 warnings로 그대로 나간다. 스키마 이름은 다른 Warning 레코드와 겹치지 않게 명시한다
@Schema(name = "NextOrderWarning")
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record OrderPreviewWarning(
        @Schema(description = "경고 코드", example = "LEDGER_SHORTFALL")
        Code code,     // 라벨은 메타 orderPreviewWarningCodes
        @Schema(description = "한국어 안내 문장")
        String detail
) {
    @Getter
    @RequiredArgsConstructor
    @NamedInterface("api")
    public enum Code {
        LEDGER_SHORTFALL("전략 매수 가능 금액 부족"),      // 원장 부족으로 신규 BUY 전체 거절
        ACCOUNT_CASH_SHORTFALL("계좌 예수금 부족"),     // 계좌 주문가능 USD 부족 — 증권사가 BUY를 거절할 수 있음
        ACCOUNT_CASH_PARTIAL("보정 주문 거절 가능"),    // 부족하지만 보정 주문을 빼면 충분 — 일부 BUY만 거절될 수 있음
        HOLDINGS_SHORTFALL("보유 수량 부족"),          // 판매 가능 수량 부족 — 배치가 SELL을 빼거나 증권사가 거절할 수 있음
        BUY_UNPLACED("매수 미접수"),                   // 접수 시점이 지난 BUY 계획이 오늘 미접수
        SELL_UNPLACED("매도 미접수");                  // 접수 시점이 지난 SELL 계획이 오늘 미접수

        private final String label; // 한국어 표시 이름 (메타 번들)
    }

    public static List<OrderPreviewWarning> of(NextOrdersPreview preview) {
        List<PlannedOrder> orders = preview.orders();
        List<Order> todayOrders = preview.todayOrders();
        Set<OrderDirection> planned = orders.stream().map(PlannedOrder::direction).collect(Collectors.toSet());
        // AT_CLOSE는 마감 배치 대상이라 개장 선접수(AT_OPEN)만 된 시점엔 아직 접수 전 — 오늘 AT_CLOSE 주문이 하나라도 있으면 마감 접수가 시도된 것으로 본다
        boolean closePlaced = todayOrders.stream().anyMatch(o -> o.timing() == OrderTiming.AT_CLOSE);
        Set<OrderDirection> due = orders.stream()
                .filter(o -> o.timing() != OrderTiming.AT_CLOSE || closePlaced)
                .map(PlannedOrder::direction).collect(Collectors.toSet());
        Set<OrderDirection> placed = todayOrders.stream().map(Order::direction).collect(Collectors.toSet());
        boolean hasBuy = planned.contains(OrderDirection.BUY);
        boolean hasSell = planned.contains(OrderDirection.SELL);

        List<OrderPreviewWarning> warnings = new ArrayList<>();
        // 원장 부족 — BUY 계획이 있을 때만
        LedgerCheckPreview ledger = preview.ledgerCheck();
        boolean ledgerRejected = hasBuy && ledger != null && !ledger.sufficient();
        if (ledgerRejected) {
            warnings.add(new OrderPreviewWarning(Code.LEDGER_SHORTFALL, "전략이 매수에 쓸 수 있는 금액 %s로는 매수 %s를 접수할 수 없습니다."
                    .formatted(usd(ledger.remainingLedger()), usd(ledger.requiredBuyUsd()))));
        }
        // 계좌 예수금 — 계좌 단위 값이라 BUY 계획이 있을 때만, 원장 거절이면 BUY가 나가지 않아 생략
        AccountCashCheckPreview cash = preview.accountCashCheck();
        if (hasBuy && !ledgerRejected && cash != null && !cash.sufficient()) {
            // 숫자를 괄호에 나열하지 않고 문장으로 풀어 쓴다 — UI가 문장마다 줄을 나누므로 줄바꿈은 넣지 않는다
            String head = "계좌 예수금 %s로는 매수 %s를 다 접수할 수 없습니다.".formatted(usd(cash.availableUsd()), usd(cash.requiredBuyUsd()));
            if (cash.correctionBuyUsd().signum() <= 0) {
                warnings.add(new OrderPreviewWarning(Code.ACCOUNT_CASH_SHORTFALL, head));
            } else {
                // 보정 주문 지정가는 접수 시 묶이지만 체결은 단위금액 안에서 끝난다 — 보정분을 빼면 충분한지로 부분 부족을 가른다
                BigDecimal excluded = cents(cash.requiredBuyUsd()).subtract(cents(cash.correctionBuyUsd()));
                boolean partial = cents(cash.availableUsd()).compareTo(excluded) >= 0; // 부족·부분 부족 중 하나만 싣는다
                warnings.add(partial
                        ? new OrderPreviewWarning(Code.ACCOUNT_CASH_PARTIAL, head + " 보정 주문을 뺀 %s는 접수할 수 있어 보정 주문만 거절될 수 있습니다.".formatted(usd(excluded)))
                        : new OrderPreviewWarning(Code.ACCOUNT_CASH_SHORTFALL, head + " 보정 주문을 빼도 %s가 필요합니다.".formatted(usd(excluded))));
            }
        }
        // 보유 수량 — (계좌, 종목) 단위 값이라 SELL 계획이 있을 때만
        AccountHoldingsCheckPreview holdings = preview.accountHoldingsCheck();
        if (preview.droppedSellQuantity() > 0) {
            // 배치가 저장 직전에 빼는 매도 — 접수 자체가 없으므로 증권사 거절 가능성 경고보다 우선한다
            warnings.add(new OrderPreviewWarning(Code.HOLDINGS_SHORTFALL, "팔 수 있는 수량이 부족해 매도 %d주를 내지 않습니다."
                    .formatted(preview.droppedSellQuantity())));
        } else if (hasSell && holdings != null && !holdings.sufficient()) {
            warnings.add(new OrderPreviewWarning(Code.HOLDINGS_SHORTFALL, "판매 가능 수량 %s주로는 매도 %s주를 다 접수할 수 없습니다."
                    .formatted(holdings.availableQuantity().stripTrailingZeros().toPlainString(),
                            holdings.requiredSellQuantity().stripTrailingZeros().toPlainString())));
        }
        // 방향별 미접수 — 오늘 시도 자체가 없으면(todayOrders 비어 있음) 판정하지 않는다
        if (!todayOrders.isEmpty()) {
            if (due.contains(OrderDirection.BUY) && !placed.contains(OrderDirection.BUY)) {
                warnings.add(new OrderPreviewWarning(Code.BUY_UNPLACED, "접수 시점이 지난 매수 주문이 오늘 접수되지 않았습니다."));
            }
            if (due.contains(OrderDirection.SELL) && !placed.contains(OrderDirection.SELL)) {
                warnings.add(new OrderPreviewWarning(Code.SELL_UNPLACED, "접수 시점이 지난 매도 주문이 오늘 접수되지 않았습니다."));
            }
        }
        return List.copyOf(warnings);
    }

    // USD 금액 자릿수로 반올림 — 경계값 비교를 표시값 기준으로 맞춘다
    private static BigDecimal cents(BigDecimal usd) {
        return usd.setScale(Currency.USD.amountScale(), RoundingMode.HALF_UP);
    }

    // USD 전용 경로 — 표기는 Currency.display
    private static String usd(BigDecimal amount) {
        return Currency.USD.display(amount);
    }
}
