package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.support.StubBrokerApiException;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.application.service.support.UnassignedCashCalculator;
import com.kista.tradingcore.trading.application.service.support.UnassignedCashCalculator.SeedHolder;
import com.kista.tradingcore.trading.domain.model.AccountLedger;
import com.kista.tradingcore.trading.domain.model.AccountLedgerTotals;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.anAccount;
import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AccountLedgerTotalsServiceTest {

    AccountPort accountPort = mock(AccountPort.class);
    UnassignedCashCalculator calculator = mock(UnassignedCashCalculator.class);
    MarketDataClient marketData = mock(MarketDataClient.class);
    AccountLedgerTotalsService service = new AccountLedgerTotalsService(accountPort, calculator, marketData);

    UUID accountId = UUID.randomUUID();
    UUID userId = UUID.randomUUID();

    private static SeedHolder holder(UUID accountId, StrategyTicker ticker, String deposit, String holdings) {
        Strategy s = aStrategy().accountId(accountId).ticker(ticker).build();
        return new SeedHolder(s, aCyclePosition()
                .deposit(new BigDecimal(deposit))
                .holdings(new BigDecimal(holdings))
                .build(), null);
    }

    private Account toss() {
        Account account = TradingFixtures.stockAccount(accountId, userId);
        when(accountPort.requireOwnedAccount(accountId, userId)).thenReturn(account);
        return account;
    }

    private void holders(SeedHolder... hs) {
        when(calculator.seedHolders(accountId)).thenReturn(List.of(hs));
    }

    @Test
    void sums_deposit_and_evaluation_of_non_archived_strategies() {
        toss();
        holders(holder(accountId, StrategyTicker.SOXL, "100", "3"), holder(accountId, StrategyTicker.SOXL, "50", "2"),
                holder(accountId, StrategyTicker.TQQQ, "10", "0"));
        when(marketData.latestPrices(any())).thenReturn(Map.of(StrategyTicker.SOXL, new BigDecimal("10")));
        when(calculator.available(any(BrokerAccountRef.class), any(BigDecimal.class))).thenReturn(new BigDecimal("500"));

        AccountLedgerTotals totals = service.get(accountId, userId);

        assertThat(totals.currency()).isEqualTo(Currency.USD);
        assertThat(totals.deposit()).isEqualByComparingTo("160");
        assertThat(totals.evaluation()).isEqualByComparingTo("50"); // (3+2) × 10
        assertThat(totals.unassignedCash()).isEqualByComparingTo("500");
        verify(marketData).latestPrices(eq(List.of(StrategyTicker.SOXL))); // 보유 있는 ticker만, 중복 없이
    }

    @Test
    void evaluation_null_when_priced_ticker_missing() {
        toss();
        holders(holder(accountId, StrategyTicker.SOXL, "100", "3"), holder(accountId, StrategyTicker.TQQQ, "20", "1"));
        when(marketData.latestPrices(any())).thenReturn(Map.of(StrategyTicker.SOXL, new BigDecimal("10"))); // TQQQ 가격 누락

        AccountLedgerTotals totals = service.get(accountId, userId);

        assertThat(totals.evaluation()).isNull(); // 부분합(SOXL만) 금지
        assertThat(totals.deposit()).isEqualByComparingTo("120");
    }

    @Test
    void evaluation_null_when_price_call_fails() {
        toss();
        holders(holder(accountId, StrategyTicker.SOXL, "100", "3"));
        when(marketData.latestPrices(any())).thenThrow(new StubBrokerApiException("시세 장애"));

        assertThat(service.get(accountId, userId).evaluation()).isNull();
    }

    @Test
    void zero_holdings_skips_price_call() {
        toss();
        holders(holder(accountId, StrategyTicker.SOXL, "100", "0"));

        assertThat(service.get(accountId, userId).evaluation()).isEqualByComparingTo("0");
        verifyNoInteractions(marketData);
    }

    @Test
    void unassigned_null_when_balance_lookup_fails() {
        toss();
        holders(holder(accountId, StrategyTicker.SOXL, "100", "0"));
        when(calculator.available(any(BrokerAccountRef.class), any(BigDecimal.class))).thenThrow(new StubBrokerApiException("잔고 장애"));

        AccountLedgerTotals totals = service.get(accountId, userId);
        assertThat(totals.unassignedCash()).isNull();
        assertThat(totals.deposit()).isEqualByComparingTo("100"); // 나머지 필드는 정상
    }

    @Test
    void unassigned_null_for_mock_without_balance_lookup() {
        Account toss = toss();
        holders(holder(accountId, StrategyTicker.SOXL, "100", "0"));
        Account mock = anAccount()
                .id(accountId)
                .userId(userId)
                .nickname("모의")
                .accountNo(toss.accountNo())
                .appKey(toss.appKey())
                .secretKey(toss.secretKey())
                .broker(Broker.MOCK)
                .build();
        when(accountPort.requireOwnedAccount(accountId, userId)).thenReturn(mock);
        assertThat(service.get(accountId, userId).unassignedCash()).isNull();
        verify(calculator, never()).available(any(BrokerAccountRef.class), any(BigDecimal.class));
    }

    @Test
    void rejects_non_owner() {
        when(accountPort.requireOwnedAccount(accountId, userId)).thenThrow(new SecurityException("소유권 불일치"));

        assertThatThrownBy(() -> service.get(accountId, userId)).isInstanceOf(SecurityException.class);
    }

    // ── 여러 계좌 원장 (관리자 계좌 목록) ──

    private static SeedHolder held(Strategy s, String deposit, String holdings, String avgPrice) {
        return new SeedHolder(s, aCyclePosition()
                .deposit(new BigDecimal(deposit))
                .holdings(new BigDecimal(holdings))
                .avgPrice(avgPrice == null ? null : new BigDecimal(avgPrice))
                .build(), null);
    }

    @Test
    void ledgersOf_reads_all_accounts_with_one_price_call() {
        UUID a1 = UUID.randomUUID();
        UUID a2 = UUID.randomUUID();
        Strategy soxl = aStrategy().accountId(a1).ticker(StrategyTicker.SOXL).build();
        Strategy tqqq = aStrategy().accountId(a1).ticker(StrategyTicker.TQQQ).build();
        Strategy archived = aStrategy().accountId(a1).ticker(StrategyTicker.SOXL).status(StrategyStatus.ARCHIVED).build();
        Strategy soxl2 = aStrategy().accountId(a2).ticker(StrategyTicker.SOXL).build();
        when(calculator.withLatest(any())).thenReturn(List.of(
                held(soxl, "100.005", "3", "9.5"), held(tqqq, "20", "0", null),
                held(archived, "7", "0", null), held(soxl2, "50", "2", "11.25")));
        when(marketData.latestPrices(any())).thenReturn(Map.of(StrategyTicker.SOXL, new BigDecimal("10.333")));
        Map<UUID, Currency> currencies = new LinkedHashMap<>();
        currencies.put(a1, Currency.USD);
        currencies.put(a2, Currency.USD);

        Map<UUID, AccountLedger> ledgers = service.ledgersOf(
                Map.of(a1, List.of(soxl, tqqq, archived), a2, List.of(soxl2)), currencies);

        AccountLedger first = ledgers.get(a1);
        assertThat(first.deposit()).isEqualByComparingTo("120.01");       // 100.005 + 20 반올림, 보관 전략 7 제외
        assertThat(first.evaluation()).isEqualByComparingTo("31.00");     // 3 × 10.333 = 30.999 반올림
        assertThat(first.strategies()).containsOnlyKeys(soxl.id(), tqqq.id(), archived.id()); // 전략별은 보관 전략까지
        AccountLedger.StrategyLedger soxlLedger = first.strategies().get(soxl.id());
        assertThat(soxlLedger.holdings()).isEqualByComparingTo("3");
        assertThat(soxlLedger.avgPrice()).isEqualByComparingTo("9.5");   // 평단가는 반올림하지 않는다
        assertThat(soxlLedger.deposit()).isEqualByComparingTo("100.01");
        assertThat(first.strategies().get(tqqq.id()).evaluation()).isEqualByComparingTo("0"); // 보유 0 → 0
        assertThat(first.strategies().get(tqqq.id()).avgPrice()).isNull();
        assertThat(ledgers.get(a2).evaluation()).isEqualByComparingTo("20.67"); // 2 × 10.333
        // 계좌가 여럿이어도 원장 일괄 조회 1번, 보유 종목만 한 번에 시세 조회
        verify(calculator, times(1)).withLatest(any());
        verify(marketData, times(1)).latestPrices(eq(List.of(StrategyTicker.SOXL)));
    }

    @Test
    void ledgersOf_nulls_evaluation_when_price_missing_or_failed() {
        UUID a1 = UUID.randomUUID();
        Strategy soxl = aStrategy().accountId(a1).ticker(StrategyTicker.SOXL).build();
        Strategy tqqq = aStrategy().accountId(a1).ticker(StrategyTicker.TQQQ).build();
        when(calculator.withLatest(any())).thenReturn(List.of(held(soxl, "100", "3", "9"), held(tqqq, "10", "1", "40")));
        when(marketData.latestPrices(any())).thenReturn(Map.of(StrategyTicker.SOXL, new BigDecimal("10"))); // TQQQ 누락

        AccountLedger ledger = service.ledgersOf(Map.of(a1, List.of(soxl, tqqq)), Map.of(a1, Currency.USD)).get(a1);

        assertThat(ledger.evaluation()).isNull(); // 부분합 금지
        assertThat(ledger.strategies().get(soxl.id()).evaluation()).isEqualByComparingTo("30");
        assertThat(ledger.strategies().get(tqqq.id()).evaluation()).isNull();
        assertThat(ledger.deposit()).isEqualByComparingTo("110");

        when(marketData.latestPrices(any())).thenThrow(new StubBrokerApiException("시세 장애"));
        AccountLedger failed = service.ledgersOf(Map.of(a1, List.of(soxl, tqqq)), Map.of(a1, Currency.USD)).get(a1);
        assertThat(failed.evaluation()).isNull();
        assertThat(failed.strategies().get(soxl.id()).evaluation()).isNull();
        assertThat(failed.deposit()).isEqualByComparingTo("110"); // 예수금은 시세와 무관
    }

    @Test
    void ledgersOf_gives_zero_ledger_to_account_without_strategy_and_skips_price_call() {
        UUID empty = UUID.randomUUID();
        when(calculator.withLatest(List.of())).thenReturn(List.of());

        AccountLedger ledger = service.ledgersOf(Map.of(), Map.of(empty, Currency.USD)).get(empty);

        assertThat(ledger.deposit()).isEqualByComparingTo("0");
        assertThat(ledger.evaluation()).isEqualByComparingTo("0");
        assertThat(ledger.strategies()).isEmpty();
        verifyNoInteractions(marketData);
    }
}
