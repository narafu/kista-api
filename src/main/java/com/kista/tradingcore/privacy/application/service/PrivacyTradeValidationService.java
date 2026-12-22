package com.kista.tradingcore.privacy.application.service;

import com.kista.tradingcore.privacy.domain.model.FidaOrderCommand;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBaseView;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeValidationReport;
import org.jspecify.annotations.Nullable;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

// PRIVACY 기준 매매표 방어 규칙 — FIDA 저장 시 경고/차단, 장전 전 자동 가드에 공통 사용
@Service
@NamedInterface("api")
public class PrivacyTradeValidationService {

    public PrivacyTradeValidationReport inspect(FidaOrderCommand command) {
        return inspect(command.holdings(), command.avgPrice(), command.orders().stream()
                .map(o -> new OrderLine(o.direction(), o.quantity()))
                .toList());
    }

    public PrivacyTradeValidationReport inspect(PrivacyTradeBase base) {
        return inspect(base.holdings(), base.avgPrice(), base.trades().stream()
                .map(t -> new OrderLine(t.direction(), t.quantity()))
                .toList());
    }

    // 관리자 수정 결과(저장 직전 상태) 검사 — 수정·추가·삭제 뒤 기준표 전체가 같은 규칙을 지키는지 본다
    public PrivacyTradeValidationReport inspect(PrivacyTradeBaseView view) {
        return inspect(view.holdings(), view.avgPrice(), view.orders().stream()
                .map(o -> new OrderLine(o.direction(), o.quantity()))
                .toList());
    }

    private PrivacyTradeValidationReport inspect(int holdings, @Nullable BigDecimal avgPrice, List<OrderLine> orders) {
        List<PrivacyTradeValidationReport.Issue> issues = new ArrayList<>();

        // 매수는 수량이 있어야 한다 — SELL만 null("잔량 전부")을 허용한다(FIDA 요청·관리자 추가·수정 공통 규칙)
        if (orders.stream().anyMatch(o -> o.direction() == OrderDirection.BUY && o.quantity() == null)) {
            issues.add(new PrivacyTradeValidationReport.Issue(
                    PrivacyTradeValidationReport.Severity.BLOCKING,
                    "BUY_WITHOUT_QUANTITY",
                    "매수 주문은 수량이 필요합니다."));
        }

        // 보유가 있는데 평단이 없으면 FIDA 자산(배수의 분모)을 계산할 수 없어 그날 PRIVACY 주문이 전부 실패한다
        if (holdings > 0 && avgPrice == null) {
            issues.add(new PrivacyTradeValidationReport.Issue(
                    PrivacyTradeValidationReport.Severity.BLOCKING,
                    "HOLDINGS_WITHOUT_AVG_PRICE",
                    "보유가 있으면 평단가가 필요합니다."));
        }

        List<OrderLine> sellOrders = orders.stream()
                .filter(o -> o.direction() == OrderDirection.SELL)
                .toList();
        long nullSellCount = sellOrders.stream().filter(o -> o.quantity() == null).count();
        int explicitSellQuantity = sellOrders.stream()
                .filter(o -> o.quantity() != null)
                .mapToInt(OrderLine::quantity)
                .sum();

        // SELL null quantity는 "남은 전부 매도" 의미이므로 최대 1건만 허용
        if (nullSellCount > 1) {
            issues.add(new PrivacyTradeValidationReport.Issue(
                    PrivacyTradeValidationReport.Severity.BLOCKING,
                    "MULTIPLE_NULL_SELLS",
                    "수량 없는 매도(잔량 전부)는 1건만 넣을 수 있습니다."));
        }

        // 보유 수량이 있는데 매도 계획이 전혀 없으면 재발 위험이 높으므로 저장 시 경고, 장전 시 차단 대상
        if (holdings > 0 && sellOrders.isEmpty()) {
            issues.add(new PrivacyTradeValidationReport.Issue(
                    PrivacyTradeValidationReport.Severity.WARNING,
                    "MISSING_SELL",
                    "보유가 있는데 매도 주문이 없습니다."));
        }

        // 보유가 없는데 SELL이 있으면 구조적으로 잘못된 기준표
        if (holdings == 0 && !sellOrders.isEmpty()) {
            issues.add(new PrivacyTradeValidationReport.Issue(
                    PrivacyTradeValidationReport.Severity.BLOCKING,
                    "SELL_WITHOUT_HOLDINGS",
                    "보유가 0이면 매도 주문을 넣을 수 없습니다."));
        }

        // 명시 SELL 합이 현재 보유를 초과하면 실제 주문 시 초과 매도로 이어질 수 있으므로 차단
        if (explicitSellQuantity > holdings) {
            issues.add(new PrivacyTradeValidationReport.Issue(
                    PrivacyTradeValidationReport.Severity.BLOCKING,
                    "EXPLICIT_SELL_EXCEEDS_HOLDINGS",
                    "매도 수량 합계가 보유 수량을 넘습니다."));
        }

        return new PrivacyTradeValidationReport(issues);
    }

    // 검증에 필요한 최소 주문 필드만 추출한 내부 표현
    private record OrderLine(
            OrderDirection direction,
            Integer quantity
    ) {
    }
}
