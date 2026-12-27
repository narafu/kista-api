package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.trading.application.event.PreOpenShortageWarningEvent;
import com.kista.tradingcore.trading.application.event.PreOpenShortageWarningEvent.Line;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.model.AccountCashCheckPreview;
import com.kista.tradingcore.trading.domain.model.AccountHoldingsCheckPreview;
import com.kista.tradingcore.trading.domain.model.LedgerCheckPreview;
import com.kista.tradingcore.trading.domain.model.NextOrdersPreview;
import com.kista.tradingcore.trading.domain.model.OrderPreviewWarning.Code;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.anAccount;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("PreOpenShortageWarningService — 개장 전 부족 경고")
class PreOpenShortageWarningServiceTest {

    static final LocalDate TRADE_DATE = LocalDate.of(2026, 12, 15);
    static final UUID USER_ID = UUID.randomUUID();
    static final List<UUID> ACTIVE_USERS = List.of(USER_ID);

    @Mock StrategyStore strategyStore;
    @Mock TradingUserProfilePort userProfilePort;
    @Mock TradingPreviewService previewService;
    @Mock ApplicationEventPublisher eventPublisher;
    @InjectMocks PreOpenShortageWarningService service;

    private static TradingPreviewService.OwnerPreviews owned(Account account, Map<UUID, NextOrdersPreview> previews) {
        return new TradingPreviewService.OwnerPreviews(TradingAccount.from(account), previews);
    }

    private static PlannedOrder buy(StrategyTicker ticker) {
        return PlannedOrder.of(TRADE_DATE, ticker, OrderType.LOC, OrderDirection.BUY, 2, new BigDecimal("50"));
    }

    private static PlannedOrder sell(StrategyTicker ticker) {
        return PlannedOrder.of(TRADE_DATE, ticker, OrderType.LOC, OrderDirection.SELL, 5, new BigDecimal("60"));
    }

    private static NextOrdersPreview preview(LocalDate date, List<PlannedOrder> orders, LedgerCheckPreview ledger,
                                             AccountCashCheckPreview cash, AccountHoldingsCheckPreview holdings) {
        return new NextOrdersPreview(date, null, orders, null, List.of(), BigDecimal.ZERO, ledger, 0, cash, holdings, false);
    }

    private static final AccountCashCheckPreview CASH_SHORT =
            new AccountCashCheckPreview(new BigDecimal("100"), new BigDecimal("250"), BigDecimal.ZERO, false);
    private static final AccountHoldingsCheckPreview HOLDINGS_SHORT =
            new AccountHoldingsCheckPreview(new BigDecimal("3"), new BigDecimal("5"), false);
    private static final LedgerCheckPreview LEDGER_SHORT =
            new LedgerCheckPreview(new BigDecimal("40"), new BigDecimal("100"), false, false, 1, 0);

    @Test
    @DisplayName("계좌 예수금 부족은 전략마다 붙어도 계좌 줄 하나로, 보유 수량·원장 부족은 전략 줄로 모아 계좌당 1건 발행한다")
    void warn_groupsLinesPerAccount() {
        Account account = anAccount().userId(USER_ID).nickname("내계좌").build();
        Strategy vr = aStrategy().accountId(account.id()).type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        Strategy inf = aStrategy().accountId(account.id()).type(StrategyType.INFINITE).ticker(StrategyTicker.SOXL).build();
        when(userProfilePort.findActiveUserIds()).thenReturn(ACTIVE_USERS);
        when(strategyStore.findAllActive(ACTIVE_USERS)).thenReturn(List.of(vr, inf));
        when(previewService.previewBatchForOwner(account.id())).thenReturn(owned(account, Map.of(
                vr.id(), preview(TRADE_DATE, List.of(buy(StrategyTicker.TQQQ), sell(StrategyTicker.TQQQ)), null, CASH_SHORT, HOLDINGS_SHORT),
                inf.id(), preview(TRADE_DATE, List.of(buy(StrategyTicker.SOXL)), null, CASH_SHORT, null))));

        int warned = service.warn(TRADE_DATE);

        assertThat(warned).isEqualTo(1);
        ArgumentCaptor<PreOpenShortageWarningEvent> captor = ArgumentCaptor.forClass(PreOpenShortageWarningEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        PreOpenShortageWarningEvent event = captor.getValue();
        assertThat(event.userId()).isEqualTo(USER_ID);
        assertThat(event.accountNickname()).isEqualTo("내계좌");
        assertThat(event.tradeDate()).isEqualTo(TRADE_DATE);
        assertThat(event.lines()).extracting(Line::code).containsExactly(Code.ACCOUNT_CASH_SHORTFALL, Code.HOLDINGS_SHORTFALL);
        assertThat(event.lines().get(0).accountWide()).isTrue();
        assertThat(event.lines().get(1).ticker()).isEqualTo(StrategyTicker.TQQQ);
        assertThat(event.lines().get(1).strategyType()).isEqualTo(StrategyType.VR);
    }

    @Test
    @DisplayName("부족이 없는 계좌는 알리지 않는다")
    void warn_noShortage_publishesNothing() {
        Account account = anAccount().userId(USER_ID).build();
        Strategy vr = aStrategy().accountId(account.id()).type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        when(userProfilePort.findActiveUserIds()).thenReturn(ACTIVE_USERS);
        when(strategyStore.findAllActive(ACTIVE_USERS)).thenReturn(List.of(vr));
        AccountCashCheckPreview enough = new AccountCashCheckPreview(new BigDecimal("500"), new BigDecimal("100"), BigDecimal.ZERO, true);
        when(previewService.previewBatchForOwner(account.id())).thenReturn(owned(account, Map.of(
                vr.id(), preview(TRADE_DATE, List.of(buy(StrategyTicker.TQQQ)), null, enough, null))));

        assertThat(service.warn(TRADE_DATE)).isZero();
        verify(eventPublisher, never()).publishEvent(any());
    }

    @Test
    @DisplayName("원장 부족이면 원장 줄만 — 원장 거절 BUY는 나가지 않아 계좌 예수금 경고를 덧붙이지 않는다")
    void shortageLines_ledgerRejected_skipsCashLine() {
        Strategy vr = aStrategy().type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        Map<UUID, NextOrdersPreview> previews = Map.of(
                vr.id(), preview(TRADE_DATE, List.of(buy(StrategyTicker.TQQQ)), LEDGER_SHORT, CASH_SHORT, null));

        List<Line> lines = PreOpenShortageWarningService.shortageLines(List.of(vr), previews, TRADE_DATE);

        assertThat(lines).extracting(Line::code).containsExactly(Code.LEDGER_SHORTFALL);
        assertThat(lines.get(0).ticker()).isEqualTo(StrategyTicker.TQQQ);
    }

    @Test
    @DisplayName("미리보기가 다른 거래일(휴장 뒤 개장일)을 계산했거나 미리보기가 없는 전략은 건너뛴다")
    void shortageLines_otherTradeDateOrMissing_skipped() {
        Strategy vr = aStrategy().type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        Strategy missing = aStrategy().type(StrategyType.INFINITE).ticker(StrategyTicker.SOXL).build();
        Map<UUID, NextOrdersPreview> previews = Map.of(
                vr.id(), preview(TRADE_DATE.plusDays(1), List.of(buy(StrategyTicker.TQQQ)), null, CASH_SHORT, null));

        assertThat(PreOpenShortageWarningService.shortageLines(List.of(vr, missing), previews, TRADE_DATE)).isEmpty();
    }

    @Test
    @DisplayName("한 계좌 미리보기가 실패해도 다음 계좌는 점검한다")
    void warn_oneAccountFails_continues() {
        UUID otherUser = UUID.randomUUID();
        Account broken = anAccount().userId(USER_ID).build();
        Account ok = anAccount().userId(otherUser).nickname("둘째").build();
        Strategy s1 = aStrategy().accountId(broken.id()).ticker(StrategyTicker.SOXL).build();
        Strategy s2 = aStrategy().accountId(ok.id()).type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        when(userProfilePort.findActiveUserIds()).thenReturn(ACTIVE_USERS);
        when(strategyStore.findAllActive(ACTIVE_USERS)).thenReturn(List.of(s1, s2));
        when(previewService.previewBatchForOwner(broken.id())).thenThrow(new IllegalStateException("db"));
        when(previewService.previewBatchForOwner(ok.id())).thenReturn(owned(ok, Map.of(
                s2.id(), preview(TRADE_DATE, List.of(buy(StrategyTicker.TQQQ)), null, CASH_SHORT, null))));

        assertThat(service.warn(TRADE_DATE)).isEqualTo(1);
        verify(eventPublisher).publishEvent(any(PreOpenShortageWarningEvent.class));
        verifyNoMoreInteractions(eventPublisher);
    }

    @Test
    @DisplayName("분할 반영 대기 전략은 계좌 단위 점검값이 붙어도 부족 경고를 만들지 않는다")
    void 분할_대기_전략은_부족_경고를_만들지_않는다() {
        Strategy strategy = aStrategy().build();
        NextOrdersPreview pending = new NextOrdersPreview(TRADE_DATE, null, List.of(), NextOrdersPreview.SkipReason.SPLIT_PENDING,
                List.of(), BigDecimal.ZERO, null, 0, CASH_SHORT, HOLDINGS_SHORT, false);

        assertThat(PreOpenShortageWarningService.shortageLines(List.of(strategy), Map.of(strategy.id(), pending), TRADE_DATE)).isEmpty();
    }
}
