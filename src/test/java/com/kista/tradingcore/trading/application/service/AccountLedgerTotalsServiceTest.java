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
import com.kista.tradingcore.trading.domain.model.AccountLedgerTotals;
import com.kista.tradingcore.trading.domain.model.Strategy;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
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
                .build());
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
}
