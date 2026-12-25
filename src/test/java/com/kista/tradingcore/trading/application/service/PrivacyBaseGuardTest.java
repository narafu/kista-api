package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.privacy.application.service.PrivacyTradeValidationService;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeValidationReport;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.context.ApplicationEventPublisher;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class PrivacyBaseGuardTest {

    @Mock PrivacyTradeValidationService validationService;
    @Mock ApplicationEventPublisher eventPublisher;
    @InjectMocks PrivacyBaseGuard guard;

    PrivacyTradeBase base = new PrivacyTradeBase(
            UUID.randomUUID(), new BigDecimal("20.00"), 10, BigDecimal.ZERO, new BigDecimal("20.00"), List.of());
    LocalDate today = LocalDate.of(2026, 10, 6);

    PrivacyTradeValidationReport issues() {
        return new PrivacyTradeValidationReport(List.of(new PrivacyTradeValidationReport.Issue(
                PrivacyTradeValidationReport.Severity.WARNING, "MISSING_SELL", "SELL 주문이 없습니다")));
    }

    PrivacyTradeValidationReport clean() {
        return new PrivacyTradeValidationReport(List.of());
    }

    @Test
    void screen_withIssues_returnsNullAndAlerts() {
        when(validationService.inspect(base)).thenReturn(issues());

        assertThat(guard.screen(base, true, today, "개장 배치")).isNull();

        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent t && t.userId() == null && t.message().contains("개장 배치") && t.message().contains("MISSING_SELL")));
    }

    @Test
    void screen_noIssues_returnsSameBaseWithoutAlert() {
        when(validationService.inspect(base)).thenReturn(clean());

        assertThat(guard.screen(base, true, today, "마감 배치")).isSameAs(base);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    void screen_nullBase_notRequired_returnsNullSilently() {
        assertThat(guard.screen(null, false, today, "마감 배치")).isNull();

        verifyNoInteractions(validationService, eventPublisher);
    }

    // PRIVACY 전략이 있는데 기준표가 없으면 그날 주문이 통째로 빠진다 — 관리자가 배치 시점에 알아야 한다
    @Test
    void screen_nullBase_required_alertsAdmin() {
        assertThat(guard.screen(null, true, today, "개장 배치")).isNull();

        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent t && t.userId() == null
                && t.message().contains("개장 배치") && t.message().contains("기준 매매표 없음")));
    }

    @Test
    void screen_inspectThrows_failsClosedAndAlerts() {
        when(validationService.inspect(base)).thenThrow(new IllegalStateException("db down"));

        assertThat(guard.screen(base, true, today, "마감 배치")).isNull();

        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent t && t.userId() == null && t.message().contains("점검 실패")));
    }

    @Test
    void usable_variants() {
        when(validationService.inspect(base)).thenReturn(clean(), issues());

        assertThat(guard.usable(null)).isFalse();
        assertThat(guard.usable(base)).isTrue();
        assertThat(guard.usable(base)).isFalse();
        verify(eventPublisher, never()).publishEvent(any(TradingErrorEvent.class));
    }

    @Test
    void usable_inspectThrows_returnsFalseWithoutAlert() {
        when(validationService.inspect(base)).thenThrow(new IllegalStateException("db down"));

        assertThat(guard.usable(base)).isFalse();

        verifyNoInteractions(eventPublisher);
    }

    private PrivacyTradeBase sellAt(String price) {
        return new PrivacyTradeBase(UUID.randomUUID(), new BigDecimal("20.00"), 10, BigDecimal.ZERO, new BigDecimal("20.00"),
                List.of(new PrivacyTradeBase.PrivacyTrade(today, StrategyTicker.SOXL, OrderType.LIMIT, OrderDirection.SELL, 10, new BigDecimal(price))));
    }

    @Test
    void warnLowSellPrices_전일종가보다_30퍼센트_넘게_싸면_관리자에게_알린다() {
        guard.warnLowSellPrices(sellAt("69.99"), new BigDecimal("100"), today);

        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent t && t.userId() == null
                && t.message().contains("매도가 확인 필요") && t.message().contains("30% 넘게 낮습니다")));
    }

    @Test
    void warnLowSellPrices_범위_안이거나_비싸거나_비교값이_없으면_조용하다() {
        guard.warnLowSellPrices(sellAt("70.00"), new BigDecimal("100"), today);
        guard.warnLowSellPrices(sellAt("247.00"), new BigDecimal("100"), today); // FIDA가 물려 있으면 매일 나오는 비싼 매도
        guard.warnLowSellPrices(sellAt("1.00"), null, today);
        guard.warnLowSellPrices(null, new BigDecimal("100"), today);

        verifyNoInteractions(eventPublisher);
    }
}
