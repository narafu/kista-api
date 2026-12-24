package com.kista.tradingcore.trading.application.service.support;

import java.time.LocalDate;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.broker.application.port.output.MarginPort;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class UnassignedCashCalculatorTest {

    StrategyStore strategyStore = mock(StrategyStore.class);
    StrategyCycleStore strategyCycleStore = mock(StrategyCycleStore.class);
    CyclePositionStore cyclePositionStore = mock(CyclePositionStore.class);
    MarginPort marginPort = mock(MarginPort.class);
    UnassignedCashCalculator calc = new UnassignedCashCalculator(strategyStore, strategyCycleStore, cyclePositionStore, marginPort);

    // 일괄 조회 포트가 돌려줄 최신 사이클·원장 — 요청한 id만 골라 돌려준다
    final Map<UUID, StrategyCycle> latestCycles = new HashMap<>();
    final Map<UUID, CyclePosition> latestPositions = new HashMap<>();

    @BeforeEach
    void stubBatchPorts() {
        when(strategyCycleStore.findLatestByStrategyIds(any())).thenAnswer(inv -> pick(latestCycles, inv.getArgument(0)));
        when(cyclePositionStore.findLatestByCycleIds(any())).thenAnswer(inv -> pick(latestPositions, inv.getArgument(0)));
    }

    private static <V> Map<UUID, V> pick(Map<UUID, V> source, Collection<UUID> ids) {
        return ids.stream().filter(source::containsKey).collect(Collectors.toMap(Function.identity(), source::get));
    }

    private static Strategy strategy(UUID accountId, StrategyType type) {
        return aStrategy().accountId(accountId).type(type).build();
    }

    private void ledger(Strategy s, String deposit, String holdings) {
        StrategyCycle cycle = aStrategyCycle().strategyId(s.id()).build();
        latestCycles.put(s.id(), cycle);
        latestPositions.put(cycle.id(), aCyclePosition().strategyCycleId(cycle.id())
                .deposit(new BigDecimal(deposit)).holdings(new BigDecimal(holdings)).build());
    }

    private void deposit(Strategy s, String usd) {
        ledger(s, usd, "0");
    }

    @Test
    void subtracts_every_seed_occupying_strategy_including_dca() {
        UUID accountId = UUID.randomUUID();
        Strategy inf = strategy(accountId, StrategyType.INFINITE);
        Strategy dca = strategy(accountId, StrategyType.DCA);
        deposit(inf, "1200");
        deposit(dca, "999"); // DCA도 원장 예수금이 자기 몫이라 함께 뺀다
        when(strategyStore.findByAccountId(accountId)).thenReturn(List.of(inf, dca));
        when(marginPort.getUsdBuyableAmount(any())).thenReturn(new BigDecimal("5000"));

        var ref = TradingFixtures.tradingAccount(accountId, UUID.randomUUID()).brokerRef();
        assertThat(calc.available(accountId, ref, null)).isEqualByComparingTo("2801"); // 5000 − 1200 − 999
    }

    @Test
    void available_ignores_archived_deposit() {
        UUID accountId = UUID.randomUUID();
        Strategy inf = strategy(accountId, StrategyType.INFINITE);
        Strategy archived = aStrategy()
                .accountId(accountId)
                .status(StrategyStatus.ARCHIVED)
                .ticker(StrategyTicker.TQQQ)
                .build();
        deposit(inf, "1200");
        deposit(archived, "999"); // 보관 전략의 잔여 예수금은 시드를 점유하지 않는다
        when(strategyStore.findByAccountId(accountId)).thenReturn(List.of(inf, archived));
        when(marginPort.getUsdBuyableAmount(any())).thenReturn(new BigDecimal("5000"));

        var ref = TradingFixtures.tradingAccount(accountId, UUID.randomUUID()).brokerRef();
        assertThat(calc.available(accountId, ref, null)).isEqualByComparingTo("3800"); // 5000 − 1200
    }

    @Test
    void available_keeps_excluded_strategy_deposit() {
        UUID accountId = UUID.randomUUID();
        Strategy self = strategy(accountId, StrategyType.PRIVACY);
        Strategy other = strategy(accountId, StrategyType.INFINITE);
        deposit(self, "1200");
        deposit(other, "999");
        when(strategyStore.findByAccountId(accountId)).thenReturn(List.of(self, other));
        when(marginPort.getUsdBuyableAmount(any())).thenReturn(new BigDecimal("5000"));

        var ref = TradingFixtures.tradingAccount(accountId, UUID.randomUUID()).brokerRef();
        // 시드 수정 대상 자신의 원장은 그 시드로 다시 쓸 수 있어 빼지 않는다
        assertThat(calc.available(accountId, ref, self.id())).isEqualByComparingTo("4001"); // 5000 − 999
    }

    @Test
    void seedHolders_excludes_archived_and_zero_fills_missing_ledger() {
        UUID accountId = UUID.randomUUID();
        Strategy active = strategy(accountId, StrategyType.INFINITE);
        Strategy paused = aStrategy()
                .accountId(accountId)
                .status(StrategyStatus.PAUSED)
                .ticker(StrategyTicker.TQQQ)
                .build();
        Strategy archived = aStrategy()
                .accountId(accountId)
                .status(StrategyStatus.ARCHIVED)
                .ticker(StrategyTicker.TQQQ)
                .build();
        ledger(active, "100", "2");
        latestCycles.put(paused.id(), aStrategyCycle().strategyId(paused.id()).build()); // 사이클은 있으나 원장 없음
        when(strategyStore.findByAccountId(accountId)).thenReturn(List.of(active, paused, archived));

        var holders = calc.seedHolders(accountId);
        assertThat(holders).hasSize(2);
        assertThat(UnassignedCashCalculator.reserved(holders)).isEqualByComparingTo("100");
        var noLedger = holders.get(1);
        assertThat(noLedger.deposit()).isEqualByComparingTo("0");
        assertThat(noLedger.holdings()).isEqualByComparingTo("0");
        assertThat(holders.get(0).holdings()).isEqualByComparingTo("2");
    }

    @Test
    void seedHolders_reads_ledgers_in_fixed_number_of_queries() {
        UUID accountId = UUID.randomUUID();
        Strategy a = strategy(accountId, StrategyType.INFINITE);
        Strategy b = strategy(accountId, StrategyType.DCA);
        Strategy noCycle = strategy(accountId, StrategyType.PRIVACY); // 사이클 없음 → 원장 없음
        ledger(a, "10", "1");
        ledger(b, "20", "0");
        when(strategyStore.findByAccountId(accountId)).thenReturn(List.of(a, b, noCycle));

        var holders = calc.seedHolders(accountId);

        assertThat(holders).extracting(UnassignedCashCalculator.SeedHolder::deposit)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("10"), new BigDecimal("20"), BigDecimal.ZERO);
        // 전략 수와 무관하게 최신 사이클·최신 원장을 한 번씩만 읽는다 — 전략별 단건 조회 없음
        verify(strategyCycleStore, times(1)).findLatestByStrategyIds(any());
        verify(cyclePositionStore, times(1)).findLatestByCycleIds(any());
        verify(cyclePositionStore, never()).findLatestOneByStrategyId(any());
    }

    @Test
    void withLatest_of_no_strategy_skips_queries() {
        assertThat(calc.withLatest(List.of())).isEmpty();
        verifyNoInteractions(strategyCycleStore, cyclePositionStore);
    }

    @Test
    void applies_to_every_broker_except_mock() {
        assertThat(UnassignedCashCalculator.applies(Broker.TOSS)).isTrue();
        assertThat(UnassignedCashCalculator.applies(Broker.MOCK)).isFalse();
    }

    // 끝난 사이클은 재개 때 쓸 다음 시드만 점유한다 — 재투자 비율 밖 수익은 미배정 현금
    @Test
    void reserved_endedCycle_countsOnlyNextSeed() {
        Strategy half = aStrategy().cycleRestart(new CycleRestartPolicy(false, 50)).build();
        StrategyCycle ended = aStrategyCycle().strategyId(half.id()).startAmount(new BigDecimal("1000"))
                .endAmount(new BigDecimal("1400")).endDate(LocalDate.of(2026, 10, 1)).build();
        var holder = new UnassignedCashCalculator.SeedHolder(half, aCyclePosition().deposit(new BigDecimal("1400")).build(), ended);

        assertThat(UnassignedCashCalculator.reserved(List.of(holder))).isEqualByComparingTo("1200");
    }
}
