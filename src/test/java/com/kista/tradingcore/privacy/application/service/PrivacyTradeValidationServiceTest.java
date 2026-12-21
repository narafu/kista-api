package com.kista.tradingcore.privacy.application.service;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBaseView;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeValidationReport;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// 관리자 수정 결과(view)도 FIDA 저장과 같은 기준표 규칙으로 검사한다
class PrivacyTradeValidationServiceTest {

    private final PrivacyTradeValidationService service = new PrivacyTradeValidationService();

    private static PrivacyTradeBaseView view(int holdings, PrivacyTradeBaseView.OrderLine... orders) {
        return new PrivacyTradeBaseView(UUID.randomUUID(), LocalDate.of(2026, 6, 10), "SOXL",
                new BigDecimal("30.00"), BigDecimal.ZERO, null, holdings, List.of(orders));
    }

    private static PrivacyTradeBaseView.OrderLine line(OrderDirection direction, Integer quantity) {
        return new PrivacyTradeBaseView.OrderLine(UUID.randomUUID(), direction, OrderType.LOC, new BigDecimal("30.00"), quantity);
    }

    private static List<String> codes(PrivacyTradeValidationReport report) {
        return report.issues().stream().map(PrivacyTradeValidationReport.Issue::code).toList();
    }

    @Test
    void 매수_수량이_없으면_차단() {
        PrivacyTradeValidationReport report = service.inspect(view(10, line(OrderDirection.BUY, null), line(OrderDirection.SELL, 10)));

        assertThat(report.hasBlockingIssues()).isTrue();
        assertThat(codes(report)).contains("BUY_WITHOUT_QUANTITY");
    }

    @Test
    void 수정으로_명시_매도_합이_보유를_넘으면_차단() {
        PrivacyTradeValidationReport report = service.inspect(view(5, line(OrderDirection.BUY, 1), line(OrderDirection.SELL, 6)));

        assertThat(codes(report)).contains("EXPLICIT_SELL_EXCEEDS_HOLDINGS");
        assertThat(report.hasBlockingIssues()).isTrue();
    }

    @Test
    void 규칙을_지키면_차단_없음() {
        PrivacyTradeValidationReport report = service.inspect(view(5, line(OrderDirection.BUY, 1), line(OrderDirection.SELL, null)));

        assertThat(report.hasBlockingIssues()).isFalse();
    }
}
