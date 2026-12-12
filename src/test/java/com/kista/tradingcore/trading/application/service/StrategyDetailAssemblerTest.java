package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.tradingcore.trading.application.port.output.*;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyAction;
import com.kista.tradingcore.trading.domain.model.StrategyActionJudgment;
import com.kista.tradingcore.trading.domain.model.StrategyDetail;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;

import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class StrategyDetailAssemblerTest {

    @Mock StrategyVersionPort strategyVersionPort;
    @Mock StrategyInfiniteDetailPort strategyInfiniteDetailPort;
    @Mock VrStrategyDetailService vrStrategyDetailService;
    @Mock StrategyCyclePort strategyCyclePort;
    @Mock CyclePositionPort cyclePositionPort;
    @Mock CyclePositionInfiniteDetailPort cyclePositionInfiniteDetailPort;
    @Mock StrategyDcaDetailPort dcaDetailPort;
    @Mock DcaExecutionPort dcaExecutionPort;
    @Mock DcaSummaryAssembler dcaSummaryAssembler;

    private final Strategy strategy = aStrategy().type(StrategyType.DCA).ticker(StrategyTicker.UPRO).build();

    private StrategyDetailAssembler assembler() {
        return new StrategyDetailAssembler(strategyVersionPort, strategyInfiniteDetailPort, vrStrategyDetailService,
                strategyCyclePort, cyclePositionPort, cyclePositionInfiniteDetailPort, dcaDetailPort, dcaExecutionPort,
                dcaSummaryAssembler, FixedClockTestConfig.FIXED);
    }

    @Test
    void detail_withoutPosition_keepsNullDeposits() {
        when(strategyCyclePort.findLatestByStrategyId(strategy.id())).thenReturn(Optional.empty());
        when(cyclePositionPort.findLatestOneByStrategyId(strategy.id())).thenReturn(Optional.empty());

        StrategyDetail detail = assembler().toDetail(strategy, Currency.USD);

        assertThat(detail.initialDeposit()).isNull();
        assertThat(detail.ledgerDeposit()).isNull();
        assertThat(detail.avgPrice()).isNull();
    }

    @Test
    void detail_avgPriceComesFromSameLatestPositionAsHoldings() {
        // 평단가는 currentHoldings와 같은 최신 포지션 행에서 읽는다 — 반올림하지 않은 원장 값
        StrategyCycle cycle = aStrategyCycle()
                .strategyId(strategy.id())
                .startAmount(new BigDecimal("1000"))
                .startDate(LocalDate.of(2026, 11, 2))
                .createdAt(Instant.EPOCH)
                .build();
        when(strategyCyclePort.findLatestByStrategyId(strategy.id())).thenReturn(Optional.of(cycle));
        when(cyclePositionPort.findLatestOneByStrategyId(strategy.id())).thenReturn(Optional.of(
                aCyclePosition()
                        .strategyCycleId(cycle.id())
                        .deposit(new BigDecimal("500"))
                        .avgPrice(new BigDecimal("25.1234"))
                        .holdings(new BigDecimal("3"))
                        .createdAt(Instant.EPOCH)
                        .build()));

        StrategyDetail detail = assembler().toDetail(strategy, Currency.USD);

        assertThat(detail.currentHoldings()).isEqualTo(3);
        assertThat(detail.avgPrice()).isEqualTo(new BigDecimal("25.1234"));
    }

    @Test
    void detail_ledgerDepositIsFlooredAndJudgedOnFlooredValue() {
        // 진행 중 사이클 + 장부 예수금 0.009 — 반올림이면 0.01로 보여 인출 가능처럼 보이지만 실제 인출 가능한 센트는 없다
        StrategyCycle cycle = aStrategyCycle()
                .strategyId(strategy.id())
                .startAmount(new BigDecimal("1000"))
                .startDate(LocalDate.of(2026, 11, 2))
                .createdAt(Instant.EPOCH)
                .build();
        when(strategyCyclePort.findLatestByStrategyId(strategy.id())).thenReturn(Optional.of(cycle));
        when(cyclePositionPort.findLatestOneByStrategyId(strategy.id())).thenReturn(Optional.of(
                aCyclePosition()
                        .strategyCycleId(cycle.id())
                        .deposit(new BigDecimal("0.009"))
                        .holdings(BigDecimal.ZERO)
                        .createdAt(Instant.EPOCH)
                        .build()));

        StrategyDetail detail = assembler().toDetail(strategy, Currency.USD);

        assertThat(detail.ledgerDeposit()).isEqualTo(new BigDecimal("0.00")); // 내림, isEqualTo는 scale까지 비교
        assertThat(StrategyActionJudgment.of(detail).blocked())
                .contains(new StrategyActionJudgment.Blocked(StrategyAction.WITHDRAW_CAPITAL, StrategyAction.BlockReason.NO_WITHDRAWABLE_BALANCE));
    }

    @Test
    void detail_archivedVr_passesNoRolloverBase() {
        // 보관 VR은 롤오버가 다시 오지 않으므로 nextRolloverDate 기준일을 넘기지 않는다(지난 예정일 노출 방지)
        Strategy archivedVr = aStrategy()
                .type(StrategyType.VR)
                .status(StrategyStatus.ARCHIVED)
                .ticker(StrategyTicker.TQQQ)
                .build();
        StrategyCycle cycle = aStrategyCycle()
                .strategyId(archivedVr.id())
                .startAmount(new BigDecimal("1000"))
                .startDate(LocalDate.of(2026, 11, 2))
                .createdAt(Instant.EPOCH)
                .build();
        CyclePosition opening = aCyclePosition()
                .strategyCycleId(cycle.id())
                .deposit(new BigDecimal("1000"))
                .holdings(BigDecimal.ZERO)
                .createdAt(Instant.EPOCH)
                .build();
        when(strategyCyclePort.findLatestByStrategyId(archivedVr.id())).thenReturn(Optional.of(cycle));
        when(cyclePositionPort.findFirstOne(cycle.id())).thenReturn(Optional.of(opening));
        when(cyclePositionPort.findLatestOneByStrategyId(archivedVr.id())).thenReturn(Optional.of(opening));

        assembler().toDetail(archivedVr, Currency.USD);

        verify(vrStrategyDetailService).findSummary(any(), any(), any(), any(), isNull());
    }
}
