package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.tradingcore.trading.application.port.output.*;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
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
import static org.mockito.Mockito.times;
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
    @Mock CycleCapitalEventPort cycleCapitalEventPort;
    @Mock com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort marketCalendarPort; // 미적재(empty) → KST 04:30 경계로 거래일 판정

    private final Strategy strategy = aStrategy().type(StrategyType.DCA).ticker(StrategyTicker.UPRO).build();

    private StrategyDetailAssembler assembler() {
        return new StrategyDetailAssembler(strategyVersionPort, strategyInfiniteDetailPort, vrStrategyDetailService,
                strategyCyclePort, cyclePositionPort, cyclePositionInfiniteDetailPort, dcaDetailPort, dcaExecutionPort,
                dcaSummaryAssembler, cycleCapitalEventPort, marketCalendarPort, FixedClockTestConfig.FIXED);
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
        when(vrStrategyDetailService.findVrDetailsByVersionIds(any())).thenReturn(Map.of(version.id(), vrDetail));
        when(vrStrategyDetailService.findCycleVrDetailsByCycleIds(List.of(current.id()))).thenReturn(Map.of(current.id(), cycleVr));

        assembler().toDetails(List.of(vr), Map.of(vr.accountId(), Currency.USD));

        verify(strategyCyclePort, never()).findFirstByStrategyId(any());
        verify(vrStrategyDetailService).buildSummary(eq(vrDetail), eq(vrDetail), eq(cycleVr), any(), any(),
                eq(LocalDate.of(2026, 12, 26)), eq(LocalDate.of(2026, 12, 12)));
    }

    // ===== VR 개장 pool — 개장 행에 in-place로 들어간 현금 조정은 다음 롤오버부터(주문 계산과 같은 규칙) =====
    private static CycleCapitalEvent cashEvent(UUID cycleId, UUID rowId, CycleCapitalEvent.Kind kind, String deposit) {
        return new CycleCapitalEvent(UUID.randomUUID(), cycleId, rowId, kind, new BigDecimal(deposit), BigDecimal.ZERO,
                new BigDecimal(deposit), Instant.parse("2026-12-13T03:00:00Z")); // KST 12-13 12:00 → 거래일 12-14 = 12-12 시작 사이클은 시작 후
    }

    @Test
    void detail_vr_openingPoolExcludesCashAdjustedOnOpeningRow() {
        Strategy vr = aStrategy().type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        StrategyCycle current = aStrategyCycle().strategyId(vr.id()).startAmount(new BigDecimal("1500"))
                .startDate(LocalDate.of(2026, 12, 12)).createdAt(Instant.EPOCH).build();
        UUID openingRowId = UUID.randomUUID();
        // 롤오버 당일 개장 1,000에 500을 추가해 유일한 행이 1,500
        CyclePosition opening = aCyclePosition().id(openingRowId).strategyCycleId(current.id())
                .deposit(new BigDecimal("1500")).holdings(BigDecimal.ZERO).createdAt(Instant.EPOCH).build();
        when(strategyCyclePort.findLatestByStrategyId(vr.id())).thenReturn(Optional.of(current));
        when(cyclePositionPort.findFirstOne(current.id())).thenReturn(Optional.of(opening));
        when(cyclePositionPort.findLatestOneByStrategyId(vr.id())).thenReturn(Optional.of(opening));
        when(cycleCapitalEventPort.findByCycleIds(List.of(current.id()))).thenReturn(List.of(
                cashEvent(current.id(), openingRowId, CycleCapitalEvent.Kind.INJECT, "500.00")));

        StrategyDetail detail = assembler().toDetail(vr, Currency.USD);

        assertThat(detail.initialDeposit()).isEqualByComparingTo("1000.00");
        verify(vrStrategyDetailService).findSummary(any(), any(), eq(Optional.of(new BigDecimal("1000.00"))), any(), any(), any());
    }

    @Test
    void details_vr_openingPoolExcludesCashAdjustedOnOpeningRow() {
        Strategy vr = aStrategy().type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        StrategyCycle current = aStrategyCycle().strategyId(vr.id()).startAmount(new BigDecimal("800"))
                .startDate(LocalDate.of(2026, 12, 12)).createdAt(Instant.EPOCH).build();
        UUID openingRowId = UUID.randomUUID();
        // 롤오버 당일 개장 1,000에서 200을 인출해 유일한 행이 800, RESET(시작 전 재설정)은 개장 원장이라 되돌리지 않는다
        CyclePosition opening = aCyclePosition().id(openingRowId).strategyCycleId(current.id())
                .deposit(new BigDecimal("800")).holdings(BigDecimal.ZERO).createdAt(Instant.EPOCH).build();
        when(strategyCyclePort.findLatestByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), current));
        when(cyclePositionPort.findFirstByCycleIds(List.of(current.id()))).thenReturn(Map.of(current.id(), opening));
        when(cycleCapitalEventPort.findByCycleIds(List.of(current.id()))).thenReturn(List.of(
                cashEvent(current.id(), openingRowId, CycleCapitalEvent.Kind.WITHDRAW, "-200.00"),
                cashEvent(current.id(), openingRowId, CycleCapitalEvent.Kind.RESET, "100.00")));

        List<StrategyDetail> details = assembler().toDetails(List.of(vr), Map.of(vr.accountId(), Currency.USD));

        assertThat(details.get(0).initialDeposit()).isEqualByComparingTo("1000.00");
    }

    @Test
    void detail_vr_openingPoolKeepsCashAddedBeforeStart() {
        Strategy vr = aStrategy().type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        StrategyCycle first = aStrategyCycle().strategyId(vr.id()).startAmount(new BigDecimal("15000"))
                .startDate(LocalDate.of(2026, 12, 14)).createdAt(Instant.EPOCH).build();
        UUID openingRowId = UUID.randomUUID();
        // 1만으로 등록한 뒤 첫 거래 전(12-14 시작 예정) 5천을 추가해 유일한 행이 15,000
        CyclePosition opening = aCyclePosition().id(openingRowId).strategyCycleId(first.id())
                .deposit(new BigDecimal("15000")).holdings(BigDecimal.ZERO).createdAt(Instant.EPOCH).build();
        when(strategyCyclePort.findLatestByStrategyId(vr.id())).thenReturn(Optional.of(first));
        when(cyclePositionPort.findFirstOne(first.id())).thenReturn(Optional.of(opening));
        when(cyclePositionPort.findLatestOneByStrategyId(vr.id())).thenReturn(Optional.of(opening));
        when(cycleCapitalEventPort.findByCycleIds(List.of(first.id()))).thenReturn(List.of(
                cashEvent(first.id(), openingRowId, CycleCapitalEvent.Kind.INJECT, "5000.00"))); // KST 12-13 → 거래일 12-14 = 시작 전

        StrategyDetail detail = assembler().toDetail(vr, Currency.USD);

        assertThat(detail.initialDeposit()).isEqualByComparingTo("15000.00");
    }

    private static CycleCapitalEvent cashEventAtKst(UUID cycleId, UUID rowId, String deposit, java.time.LocalDateTime kst) {
        return new CycleCapitalEvent(UUID.randomUUID(), cycleId, rowId, CycleCapitalEvent.Kind.INJECT, new BigDecimal(deposit),
                BigDecimal.ZERO, new BigDecimal(deposit), kst.atZone(com.kista.shared.platform.time.TimeZones.KST).toInstant());
    }

    @Test
    void detail_vr_firstCycleKeepsCashAddedOverHolidayWeekendBeforeFirstOpen() {
        // 금 12-25 시작 → 첫 매매는 12-29 거래일(개장 월 12-28 23:30 KST). 토·월 저녁 입금은 첫 매매 전이라 첫 사이클 pool에 남는다
        Strategy vr = aStrategy().type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        StrategyCycle first = aStrategyCycle().strategyId(vr.id()).startAmount(new BigDecimal("10000"))
                .startDate(LocalDate.of(2026, 12, 25)).createdAt(Instant.EPOCH).build();
        UUID openingRowId = UUID.randomUUID();
        CyclePosition opening = aCyclePosition().id(openingRowId).strategyCycleId(first.id())
                .deposit(new BigDecimal("13000")).holdings(BigDecimal.ZERO).createdAt(Instant.EPOCH).build();
        when(strategyCyclePort.findLatestByStrategyId(vr.id())).thenReturn(Optional.of(first));
        when(strategyCyclePort.findFirstByStrategyId(vr.id())).thenReturn(Optional.of(first));
        when(cyclePositionPort.findFirstOne(first.id())).thenReturn(Optional.of(opening));
        when(cyclePositionPort.findLatestOneByStrategyId(vr.id())).thenReturn(Optional.of(opening));
        when(cycleCapitalEventPort.findByCycleIds(List.of(first.id()))).thenReturn(List.of(
                cashEventAtKst(first.id(), openingRowId, "2000.00", java.time.LocalDateTime.of(2026, 12, 26, 10, 0)),
                cashEventAtKst(first.id(), openingRowId, "1000.00", java.time.LocalDateTime.of(2026, 12, 28, 20, 0))));
        when(marketCalendarPort.isMarketOpen(any())).thenAnswer(inv -> inv.getArgument(0).equals(LocalDate.of(2026, 12, 29)));
        when(marketCalendarPort.findSession(LocalDate.of(2026, 12, 29))).thenReturn(Optional.of(
                new com.kista.tradingcore.calendar.domain.model.MarketSessionTimes(
                        Instant.parse("2026-12-28T14:30:00Z"), Instant.parse("2026-12-28T21:00:00Z"))));

        StrategyDetail detail = assembler().toDetail(vr, Currency.USD);

        assertThat(detail.initialDeposit()).isEqualByComparingTo("13000.00");
    }

    @Test
    void detail_vr_startDayCashEventDoesNotFailWhenMarketSessionRowIsMissing() {
        // 시작일 당일 조정을 분류할 세션 행이 없어도(연도 미적재·검증 실패) 상세를 막지 않고 04:30 KST 경계로 본다
        Strategy vr = aStrategy().type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        LocalDate start = LocalDate.of(2027, 1, 4);
        StrategyCycle first = aStrategyCycle().strategyId(vr.id()).startAmount(new BigDecimal("15000"))
                .startDate(start).createdAt(Instant.EPOCH).build();
        UUID openingRowId = UUID.randomUUID();
        CyclePosition opening = aCyclePosition().id(openingRowId).strategyCycleId(first.id())
                .deposit(new BigDecimal("15000")).holdings(BigDecimal.ZERO).createdAt(Instant.EPOCH).build();
        when(strategyCyclePort.findLatestByStrategyId(vr.id())).thenReturn(Optional.of(first));
        when(cyclePositionPort.findFirstOne(first.id())).thenReturn(Optional.of(opening));
        when(cyclePositionPort.findLatestOneByStrategyId(vr.id())).thenReturn(Optional.of(opening));
        when(cycleCapitalEventPort.findByCycleIds(List.of(first.id()))).thenReturn(List.of(
                cashEventAtKst(first.id(), openingRowId, "5000.00", start.atTime(3, 0)))); // 04:30 전 → 거래일 = 시작일 = 시작 전
        when(marketCalendarPort.findSession(start)).thenThrow(new IllegalStateException("시장 세션 미적재: " + start));

        StrategyDetail detail = assembler().toDetail(vr, Currency.USD);

        assertThat(detail.initialDeposit()).isEqualByComparingTo("15000.00");
    }

    @Test
    void details_vr_readsMarketSessionOncePerStartDayNotPerCashEvent() {
        // 목록은 조정 건마다 세션을 읽지 않는다 — 시작일과 다른 날 조정은 조회 없이, 시작일 조정은 날짜당 한 번
        LocalDate start = LocalDate.of(2026, 12, 14);
        List<Strategy> vrs = List.of(
                aStrategy().type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build(),
                aStrategy().type(StrategyType.VR).ticker(StrategyTicker.SOXL).build());
        Map<UUID, StrategyCycle> cycles = new java.util.LinkedHashMap<>();
        Map<UUID, CyclePosition> openings = new java.util.LinkedHashMap<>();
        List<CycleCapitalEvent> events = new java.util.ArrayList<>();
        for (Strategy vr : vrs) {
            StrategyCycle cycle = aStrategyCycle().strategyId(vr.id()).startAmount(new BigDecimal("15000"))
                    .startDate(start).createdAt(Instant.EPOCH).build();
            UUID rowId = UUID.randomUUID();
            cycles.put(vr.id(), cycle);
            openings.put(cycle.id(), aCyclePosition().id(rowId).strategyCycleId(cycle.id())
                    .deposit(new BigDecimal("16000")).holdings(BigDecimal.ZERO).createdAt(Instant.EPOCH).build());
            events.add(cashEventAtKst(cycle.id(), rowId, "5000.00", start.atTime(3, 0)));               // 시작일, 경계 전 → 시작 전
            events.add(cashEventAtKst(cycle.id(), rowId, "1000.00", start.plusDays(2).atTime(12, 0)));  // 시작 후
            events.add(cashEventAtKst(cycle.id(), rowId, "-500.00", start.minusDays(3).atTime(12, 0))); // 시작 전
        }
        List<UUID> cycleIds = cycles.values().stream().map(StrategyCycle::id).toList();
        when(strategyCyclePort.findLatestByStrategyIds(vrs.stream().map(Strategy::id).toList())).thenReturn(cycles);
        when(cyclePositionPort.findFirstByCycleIds(cycleIds)).thenReturn(openings);
        when(cycleCapitalEventPort.findByCycleIds(cycleIds)).thenReturn(events);
        when(marketCalendarPort.findSession(start)).thenReturn(Optional.empty()); // 휴장 취급 → 04:30 경계

        List<StrategyDetail> details = assembler().toDetails(vrs,
                Map.of(vrs.get(0).accountId(), Currency.USD, vrs.get(1).accountId(), Currency.USD));

        assertThat(details).allSatisfy(d -> assertThat(d.initialDeposit()).isEqualByComparingTo("15000.00"));
        verify(marketCalendarPort, times(1)).findSession(start);
        verify(marketCalendarPort, times(1)).findSession(any());
    }
}
