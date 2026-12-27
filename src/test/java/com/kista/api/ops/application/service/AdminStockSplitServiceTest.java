package com.kista.api.ops.application.service;

import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.api.ops.domain.model.AuditAction;
import com.kista.api.ops.domain.model.SplitApplyRequest;
import com.kista.api.ops.domain.model.SplitLedgerValues;
import com.kista.api.ops.domain.model.StockSplitConfirmRequest;
import com.kista.api.ops.domain.model.StockSplitRegisterRequest;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.application.service.StockSplitService;
import com.kista.tradingcore.trading.domain.model.ApplySplitCommand;
import com.kista.tradingcore.trading.domain.model.ConfirmSplitCommand;
import com.kista.tradingcore.trading.domain.model.RegisterSplitCommand;
import com.kista.tradingcore.trading.domain.model.SplitApplication;
import com.kista.tradingcore.trading.domain.model.SplitApplicationStatus;
import com.kista.tradingcore.trading.domain.model.SplitApplicationView;
import com.kista.tradingcore.trading.domain.model.SplitConversion;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import com.kista.tradingcore.trading.domain.model.SplitValues;
import com.kista.tradingcore.trading.domain.model.StockSplit;
import com.kista.tradingcore.trading.domain.model.StockSplitSource;
import com.kista.tradingcore.trading.domain.model.StockSplitStatus;
import com.kista.tradingcore.trading.domain.model.StockSplitSummary;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// 환산 로직은 trading-core StockSplitService — 여기는 위임과 감사 기록만 본다
@ExtendWith(MockitoExtension.class)
class AdminStockSplitServiceTest {

    private static final UUID ADMIN_ID = UUID.randomUUID();
    private static final LocalDate EX_DATE = LocalDate.of(2026, 11, 16);
    private static final LocalDate CLOSED_DAY = LocalDate.of(2026, 11, 14); // 분할 전 마지막 거래일
    private static final SplitRatio ONE_TO_TWO = new SplitRatio(BigDecimal.ONE, BigDecimal.TWO);
    private static final SplitValues BEFORE = values("117", "100.01", "110.00");
    private static final SplitValues APPLIED = values("230", "50.01", "55.00");

    @Mock StockSplitService stockSplitService;
    @Mock AuditLogStore auditLogStore;
    @InjectMocks AdminStockSplitService service;

    private final StockSplit split = split(StockSplitSource.ADMIN, ONE_TO_TWO, StockSplitStatus.DETECTED);
    private final Strategy strategy = TradingFixtures.aStrategy().ticker(StrategyTicker.TQQQ).build();
    private final TradingAccount account = TradingAccount.from(TradingFixtures.anAccount().build());

    private static StockSplit split(StockSplitSource source, SplitRatio ratio, StockSplitStatus status) {
        return new StockSplit(UUID.randomUUID(), StrategyTicker.TQQQ, EX_DATE, ratio, source, null, status);
    }

    private static SplitValues values(String holdings, String avgPrice, String closingPrice) {
        return new SplitValues(new BigDecimal(holdings), new BigDecimal(avgPrice), new BigDecimal(closingPrice));
    }

    private static StockSplitSummary summary(StockSplit split) {
        return new StockSplitSummary(split, Instant.parse("2026-11-13T21:00:00Z"), 2, 0);
    }

    private SplitApplicationView appliedView(SplitConversion computed, String cash, List<LocalDate> closed) {
        SplitApplication application = new SplitApplication(UUID.randomUUID(), strategy.id(), split.id(), UUID.randomUUID(), UUID.randomUUID(),
                cash == null ? null : new BigDecimal(cash), SplitApplicationStatus.APPLIED, BEFORE, APPLIED, ADMIN_ID, Instant.parse("2026-11-16T13:30:00Z"));
        return new SplitApplicationView(split, application, strategy, account, BEFORE, null, computed, APPLIED, null, null, null, closed);
    }

    private static SplitApplyRequest applyRequest(UUID strategyId, String cash, String reason) {
        return new SplitApplyRequest(strategyId, new SplitLedgerValues(BEFORE.holdings(), BEFORE.avgPrice(), BEFORE.closingPrice()), List.of(CLOSED_DAY),
                APPLIED.holdings(), APPLIED.avgPrice(), APPLIED.closingPrice(), cash == null ? null : new BigDecimal(cash), reason);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> audited(AuditAction action, UUID targetId) {
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(auditLogStore).log(eq(ADMIN_ID), eq(action), eq(targetId), payload.capture());
        return payload.getValue();
    }

    @Test
    void 등록하면_종목과_날짜와_비율을_감사에_남긴다() {
        when(stockSplitService.register(ADMIN_ID, new RegisterSplitCommand(StrategyTicker.TQQQ, EX_DATE, ONE_TO_TWO))).thenReturn(split);
        when(stockSplitService.summarize(split)).thenReturn(summary(split));

        StockSplitSummary result = service.register(ADMIN_ID, new StockSplitRegisterRequest(StrategyTicker.TQQQ, EX_DATE, BigDecimal.ONE, BigDecimal.TWO));

        assertThat(result).isEqualTo(summary(split));
        assertThat(audited(AuditAction.STOCK_SPLIT_REGISTER, split.id())).isEqualTo(Map.of("ticker", "TQQQ", "exDate", "2026-11-16",
                "fromQuantity", BigDecimal.ONE, "toQuantity", BigDecimal.TWO));
    }

    @Test
    void 이전과_이후가_같은_비율은_서비스를_부르기_전에_거절한다() {
        assertThatThrownBy(() -> service.register(ADMIN_ID, new StockSplitRegisterRequest(StrategyTicker.TQQQ, EX_DATE, BigDecimal.TWO, new BigDecimal("2.0"))))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("분할 비율은 서로 다른 양수여야 합니다.");
        verifyNoInteractions(stockSplitService, auditLogStore);
    }

    // 확정은 감지한 값을 덮어쓰므로 이전 값도 남긴다 — 비율 미정이면 수량 없이
    @Test
    void 확정하면_이전_값과_새_값을_감사에_남긴다() {
        StockSplit detected = split(StockSplitSource.PRICE_CHECK, null, StockSplitStatus.DISMISSED);
        when(stockSplitService.lock(split.id())).thenReturn(detected);
        when(stockSplitService.confirm(ADMIN_ID, split.id(), new ConfirmSplitCommand(EX_DATE, ONE_TO_TWO))).thenReturn(split);
        when(stockSplitService.summarize(split)).thenReturn(summary(split));

        assertThat(service.confirm(ADMIN_ID, split.id(), new StockSplitConfirmRequest(EX_DATE, BigDecimal.ONE, BigDecimal.TWO))).isEqualTo(summary(split));

        assertThat(audited(AuditAction.STOCK_SPLIT_CONFIRM, split.id()))
                .containsEntry("ticker", "TQQQ").containsEntry("toQuantity", BigDecimal.TWO)
                .containsEntry("before", Map.of("ticker", "TQQQ", "exDate", "2026-11-16", "source", "PRICE_CHECK", "status", "DISMISSED"));
    }

    @Test
    void 해제하면_이전_출처와_상태를_감사에_남긴다() {
        when(stockSplitService.lock(split.id())).thenReturn(split(StockSplitSource.PRICE_CHECK, null, StockSplitStatus.DETECTED));
        when(stockSplitService.dismiss(ADMIN_ID, split.id())).thenReturn(split);
        when(stockSplitService.summarize(split)).thenReturn(summary(split));

        assertThat(service.dismiss(ADMIN_ID, split.id())).isEqualTo(summary(split));

        assertThat(audited(AuditAction.STOCK_SPLIT_DISMISS, split.id())).containsEntry("ticker", "TQQQ").containsEntry("exDate", "2026-11-16")
                .containsEntry("before", Map.of("ticker", "TQQQ", "exDate", "2026-11-16", "source", "PRICE_CHECK", "status", "DETECTED"));
    }

    @Test
    void 반영하면_이전_값과_계산값과_입력값과_사유를_감사에_남긴다() {
        SplitConversion computed = new SplitConversion(new BigDecimal("234"), new BigDecimal("50.01"), new BigDecimal("55.00"), new BigDecimal("0.5"));
        SplitApplicationView view = appliedView(computed, "12.34", List.of(CLOSED_DAY));
        when(stockSplitService.apply(eq(ADMIN_ID), eq(split.id()), any())).thenReturn(view);

        assertThat(service.apply(ADMIN_ID, split.id(), applyRequest(strategy.id(), "12.34", "증권사 수량에 맞춤"))).isSameAs(view);

        verify(stockSplitService).apply(ADMIN_ID, split.id(), new ApplySplitCommand(strategy.id(), BEFORE, List.of(CLOSED_DAY),
                APPLIED.holdings(), APPLIED.avgPrice(), APPLIED.closingPrice(), new BigDecimal("12.34"), "증권사 수량에 맞춤"));
        Map<String, Object> payload = audited(AuditAction.STOCK_SPLIT_APPLY, strategy.id());
        assertThat(payload)
                .containsEntry("splitId", split.id().toString()).containsEntry("ticker", "TQQQ").containsEntry("exDate", "2026-11-16")
                .containsEntry("fromQuantity", BigDecimal.ONE).containsEntry("toQuantity", BigDecimal.TWO)
                .containsEntry("userId", account.userId().toString()).containsEntry("accountId", account.id().toString())
                .containsEntry("before", Map.of("holdings", new BigDecimal("117"), "avgPrice", new BigDecimal("100.01"), "closingPrice", new BigDecimal("110.00")))
                .containsEntry("computed", Map.of("holdings", new BigDecimal("234"), "avgPrice", new BigDecimal("50.01"),
                        "closingPrice", new BigDecimal("55.00"), "fraction", new BigDecimal("0.5")))
                .containsEntry("applied", Map.of("holdings", new BigDecimal("230"), "avgPrice", new BigDecimal("50.01"), "closingPrice", new BigDecimal("55.00")))
                .containsEntry("cashInLieu", new BigDecimal("12.34")).containsEntry("reason", "증권사 수량에 맞춤")
                .containsEntry("closedTradeDates", List.of("2026-11-14"));
        // 계좌 자격증명이 든 도메인 객체를 싣지 않는다
        assertThat(payload).doesNotContainKeys("account", "accountNo");
    }

    @Test
    void 계산값과_사유가_없으면_감사에서_뺀다() {
        when(stockSplitService.apply(any(), any(), any())).thenReturn(appliedView(null, null, List.of()));

        service.apply(ADMIN_ID, split.id(), applyRequest(strategy.id(), null, null));

        assertThat(audited(AuditAction.STOCK_SPLIT_APPLY, strategy.id())).doesNotContainKeys("computed", "reason", "cashInLieu")
                .containsEntry("closedTradeDates", List.of());
    }

    @Test
    void 끝수_대금은_전략을_대상으로_감사에_남긴다() {
        BigDecimal amount = new BigDecimal("12.34");
        SplitApplicationView view = appliedView(null, "12.34", List.of());
        when(stockSplitService.recordCashInLieu(ADMIN_ID, split.id(), strategy.id(), amount)).thenReturn(view);

        assertThat(service.recordCashInLieu(ADMIN_ID, split.id(), strategy.id(), amount)).isSameAs(view);

        assertThat(audited(AuditAction.STOCK_SPLIT_CASH_IN_LIEU, strategy.id()))
                .containsEntry("splitId", split.id().toString()).containsEntry("cashInLieu", amount);
    }

    @Test
    void 조회는_감사에_남기지_않는다() {
        when(stockSplitService.list()).thenReturn(List.of(summary(split)));
        SplitApplicationView view = appliedView(null, null, List.of());
        when(stockSplitService.applications(split.id())).thenReturn(List.of(view));

        assertThat(service.list()).containsExactly(summary(split));
        assertThat(service.applications(split.id())).containsExactly(view);
        verifyNoInteractions(auditLogStore);
    }
}
