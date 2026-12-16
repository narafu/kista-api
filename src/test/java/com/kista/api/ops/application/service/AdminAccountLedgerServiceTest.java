package com.kista.api.ops.application.service;

import com.kista.api.ops.domain.model.AccountSummaryResponse;
import com.kista.api.ops.domain.model.AdminAccountLedgers;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.application.service.AccountLedgerTotalsService;
import com.kista.tradingcore.trading.domain.model.AccountLedger;
import com.kista.tradingcore.trading.domain.model.Strategy;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AdminAccountLedgerServiceTest {

    StrategyPort strategyPort = mock(StrategyPort.class);
    AccountLedgerTotalsService ledgerTotals = mock(AccountLedgerTotalsService.class);
    AdminAccountLedgerService service = new AdminAccountLedgerService(strategyPort, ledgerTotals);

    private static AccountSummaryResponse account(Broker broker) {
        return new AccountSummaryResponse(UUID.randomUUID(), UUID.randomUUID(), "계좌", null, broker, Instant.EPOCH);
    }

    @Test
    void loads_strategies_and_ledgers_of_page_in_one_batch() {
        AccountSummaryResponse meritz = account(Broker.MERITZ);
        AccountSummaryResponse empty = account(Broker.TOSS);
        Strategy strategy = aStrategy().accountId(meritz.id()).build();
        Map<UUID, List<Strategy>> strategies = Map.of(meritz.id(), List.of(strategy));
        when(strategyPort.findByAccountIds(Set.of(meritz.id(), empty.id()))).thenReturn(strategies);
        AccountLedger ledger = new AccountLedger(Currency.USD, new BigDecimal("10.00"), BigDecimal.ZERO, Map.of());
        when(ledgerTotals.ledgersOf(strategies, Map.of(meritz.id(), Currency.USD, empty.id(), Currency.USD)))
                .thenReturn(Map.of(meritz.id(), ledger));

        AdminAccountLedgers loaded = service.load(List.of(meritz, empty));

        assertThat(loaded.strategiesOf(meritz.id())).singleElement()
                .satisfies(s -> assertThat(s.id()).isEqualTo(strategy.id()));
        assertThat(loaded.strategiesOf(empty.id())).isEmpty();
        assertThat(loaded.ledgers()).containsEntry(meritz.id(), ledger);
    }

    @Test
    void empty_page_reads_nothing() {
        AdminAccountLedgers loaded = service.load(List.of());

        assertThat(loaded.strategies()).isEmpty();
        assertThat(loaded.ledgers()).isEmpty();
        verifyNoInteractions(strategyPort, ledgerTotals);
    }
}
