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
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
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

        verify(vrStrategyDetailService).findSummary(any(), any(), any(), any(), isNull(), isNull());
    }

    @Test
    void detail_activeVr_passesFirstCycleStartForNextRampValues() {
        // 진행 중 VR은 다음 롤오버 예정값 계산을 위해 최초 사이클 시작일(램프 시계 기준)을 넘긴다
        Strategy vr = aStrategy().type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        StrategyCycle current = aStrategyCycle()
                .strategyId(vr.id())
                .startAmount(new BigDecimal("1000"))
                .startDate(LocalDate.of(2026, 12, 26))
                .createdAt(Instant.EPOCH)
                .build();
        StrategyCycle first = aStrategyCycle()
                .strategyId(vr.id())
                .startAmount(new BigDecimal("1000"))
                .startDate(LocalDate.of(2026, 12, 12))
                .createdAt(Instant.EPOCH)
                .build();
        CyclePosition opening = aCyclePosition()
                .strategyCycleId(current.id())
                .deposit(new BigDecimal("1000"))
                .holdings(BigDecimal.ZERO)
                .createdAt(Instant.EPOCH)
                .build();
        when(strategyCyclePort.findLatestByStrategyId(vr.id())).thenReturn(Optional.of(current));
        when(strategyCyclePort.findFirstByStrategyId(vr.id())).thenReturn(Optional.of(first));
        when(cyclePositionPort.findFirstOne(current.id())).thenReturn(Optional.of(opening));
        when(cyclePositionPort.findLatestOneByStrategyId(vr.id())).thenReturn(Optional.of(opening));

        assembler().toDetail(vr, Currency.USD);

        verify(vrStrategyDetailService).findSummary(any(), any(), any(), any(),
                eq(LocalDate.of(2026, 12, 26)), eq(LocalDate.of(2026, 12, 12)));
    }

    @Test
    void details_vr_batchesFirstCycleLookup() {
        // 목록 경로는 VR 전략들의 최초 사이클을 배치 1회로 조회한다(N+1 금지)
        Strategy vr = aStrategy().type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        StrategyCycle current = aStrategyCycle()
                .strategyId(vr.id())
                .startAmount(new BigDecimal("1000"))
                .startDate(LocalDate.of(2026, 12, 26))
                .createdAt(Instant.EPOCH)
                .build();
        StrategyCycle first = aStrategyCycle()
                .strategyId(vr.id())
                .startAmount(new BigDecimal("1000"))
                .startDate(LocalDate.of(2026, 12, 12))
                .createdAt(Instant.EPOCH)
                .build();
        CyclePosition opening = aCyclePosition()
                .strategyCycleId(current.id())
                .deposit(new BigDecimal("1000"))
                .holdings(BigDecimal.ZERO)
                .createdAt(Instant.EPOCH)
                .build();
        StrategyVersion version = new StrategyVersion(UUID.randomUUID(), vr.id(), 1, Instant.EPOCH);
        StrategyVrDetail vrDetail = new StrategyVrDetail(version.id(), 2, new BigDecimal("15.00"), 0,
                11, 2, 52, 20, new BigDecimal("0.70"), 2, 26, new BigDecimal("0.50"));
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(current.id(), new BigDecimal("3000"), 11, new BigDecimal("0.70"), 0L);
        when(strategyCyclePort.findLatestByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), current));
        when(strategyCyclePort.findFirstByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), first));
        when(cyclePositionPort.findFirstByCycleIds(List.of(current.id()))).thenReturn(Map.of(current.id(), opening));
        when(strategyVersionPort.findActiveByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), version));
        when(vrStrategyDetailService.findVrDetailsByVersionIds(List.of(version.id()))).thenReturn(Map.of(version.id(), vrDetail));
        when(vrStrategyDetailService.findCycleVrDetailsByCycleIds(List.of(current.id()))).thenReturn(Map.of(current.id(), cycleVr));

        assembler().toDetails(List.of(vr), Map.of(vr.accountId(), Currency.USD));

        verify(strategyCyclePort, never()).findFirstByStrategyId(any());
        verify(vrStrategyDetailService).buildSummary(eq(vrDetail), eq(cycleVr), any(), any(),
                eq(LocalDate.of(2026, 12, 26)), eq(LocalDate.of(2026, 12, 12)));
    }
}
