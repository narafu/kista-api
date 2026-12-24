package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.DcaExecutionStore;
import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.tradingcore.trading.application.port.output.*;
import com.kista.tradingcore.trading.application.service.kind.StrategyKinds;
import com.kista.tradingcore.trading.application.service.kind.dca.DcaKind;
import com.kista.tradingcore.trading.application.service.kind.infinite.InfiniteKind;
import com.kista.tradingcore.trading.application.service.kind.privacy.PrivacyKind;
import com.kista.tradingcore.trading.application.service.kind.vr.VrKind;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.CyclePositionInfiniteDetail;
import com.kista.tradingcore.trading.domain.model.KindDetail;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyAction;
import com.kista.tradingcore.trading.domain.model.StrategyActionJudgment;
import com.kista.tradingcore.trading.domain.model.StrategyDetail;
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;
import com.kista.tradingcore.trading.domain.model.StrategyInfiniteDetail;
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
    @Mock StrategyCycleStore strategyCycleStore;
    @Mock CyclePositionPort cyclePositionPort;
    @Mock CyclePositionInfiniteDetailPort cyclePositionInfiniteDetailPort;
    @Mock StrategyDcaDetailPort dcaDetailPort;
    @Mock DcaExecutionStore dcaExecutionStore;
    @Mock DcaSummaryAssembler dcaSummaryAssembler;
    @Mock StrategyVrDetailPort strategyVrDetailPort;
    @Mock com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort marketCalendarPort; // 미적재(empty) → KST 04:30 경계로 거래일 판정

    private final Strategy strategy = aStrategy().type(StrategyType.DCA).ticker(StrategyTicker.UPRO).build();

    private StrategyDetailAssembler assembler() {
        return new StrategyDetailAssembler(strategyVersionPort, strategyCycleStore, cyclePositionPort, new StrategyKinds(List.of(
                new InfiniteKind(cyclePositionPort, cyclePositionInfiniteDetailPort, strategyInfiniteDetailPort, null, null, marketCalendarPort),
                new VrKind(strategyCycleStore, strategyVrDetailPort, null, cyclePositionPort,
                        marketCalendarPort, vrStrategyDetailService),
                new PrivacyKind(),
                new DcaKind(dcaDetailPort, dcaExecutionStore, dcaSummaryAssembler, FixedClockTestConfig.FIXED))));
    }

    // VR 활성 버전·버전 상세·사이클 상세 스텁 — 셋이 있어야 요약(buildSummary)을 만든다
    private void stubVrDetails(Strategy vr, StrategyCycle cycle) {
        StrategyVersion version = new StrategyVersion(UUID.randomUUID(), vr.id(), 1, Instant.EPOCH);
        when(strategyVersionPort.findActiveByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), version));
        when(strategyVrDetailPort.findByStrategyVersionIds(any())).thenReturn(Map.of(version.id(), new StrategyVrDetail(
                version.id(), 2, new BigDecimal("15.00"), 0, 11, 2, 52, 20, new BigDecimal("0.70"), 2, 26, new BigDecimal("0.50"))));
        when(strategyCycleStore.findVrDetails(List.of(cycle.id()))).thenReturn(Map.of(cycle.id(),
                new StrategyCycleVrDetail(cycle.id(), new BigDecimal("3000"), 11, new BigDecimal("0.70"), 0L)));
    }

    @Test
    void detail_withoutPosition_keepsNullDeposits() {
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
        when(strategyCycleStore.findLatestByStrategyIds(List.of(strategy.id()))).thenReturn(Map.of(strategy.id(), cycle));
        when(cyclePositionPort.findLatestByCycleIds(List.of(cycle.id()))).thenReturn(Map.of(cycle.id(),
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
        when(strategyCycleStore.findLatestByStrategyIds(List.of(strategy.id()))).thenReturn(Map.of(strategy.id(), cycle));
        when(cyclePositionPort.findLatestByCycleIds(List.of(cycle.id()))).thenReturn(Map.of(cycle.id(),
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
        when(strategyCycleStore.findLatestByStrategyIds(List.of(archivedVr.id()))).thenReturn(Map.of(archivedVr.id(), cycle));
        when(cyclePositionPort.findFirstByCycleIds(List.of(cycle.id()))).thenReturn(Map.of(cycle.id(), opening));
        when(cyclePositionPort.findLatestByCycleIds(List.of(cycle.id()))).thenReturn(Map.of(cycle.id(), opening));

        stubVrDetails(archivedVr, cycle);

        assembler().toDetail(archivedVr, Currency.USD);

        verify(vrStrategyDetailService).buildSummary(any(), any(), any(), any(), any(), isNull(), any());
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
        when(strategyCycleStore.findLatestByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), current));
        when(strategyCycleStore.findFirstByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), first));
        when(cyclePositionPort.findFirstByCycleIds(List.of(current.id()))).thenReturn(Map.of(current.id(), opening));
        when(cyclePositionPort.findLatestByCycleIds(List.of(current.id()))).thenReturn(Map.of(current.id(), opening));

        stubVrDetails(vr, current);

        assembler().toDetail(vr, Currency.USD);

        verify(vrStrategyDetailService).buildSummary(any(), any(), any(), any(), any(),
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
        when(strategyCycleStore.findLatestByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), current));
        when(strategyCycleStore.findFirstByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), first));
        when(cyclePositionPort.findFirstByCycleIds(List.of(current.id()))).thenReturn(Map.of(current.id(), opening));
        when(strategyVersionPort.findActiveByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), version));
        when(strategyVrDetailPort.findByStrategyVersionIds(any())).thenReturn(Map.of(version.id(), vrDetail));
        when(strategyCycleStore.findVrDetails(List.of(current.id()))).thenReturn(Map.of(current.id(), cycleVr));

        assembler().toDetails(List.of(vr), Map.of(vr.accountId(), Currency.USD));

        verify(strategyCycleStore, never()).findFirstByStrategyId(any());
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
        when(strategyCycleStore.findLatestByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), current));
        when(cyclePositionPort.findFirstByCycleIds(List.of(current.id()))).thenReturn(Map.of(current.id(), opening));
        when(cyclePositionPort.findLatestByCycleIds(List.of(current.id()))).thenReturn(Map.of(current.id(), opening));
        when(strategyCycleStore.findCapitalEvents(List.of(current.id()))).thenReturn(List.of(
                cashEvent(current.id(), openingRowId, CycleCapitalEvent.Kind.INJECT, "500.00")));

        stubVrDetails(vr, current);

        StrategyDetail detail = assembler().toDetail(vr, Currency.USD);

        assertThat(detail.initialDeposit()).isEqualByComparingTo("1000.00");
        verify(vrStrategyDetailService).buildSummary(any(), any(), any(), eq(new BigDecimal("1000.00")), eq(new BigDecimal("1500")), any(), any());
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
        when(strategyCycleStore.findLatestByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), current));
        when(cyclePositionPort.findFirstByCycleIds(List.of(current.id()))).thenReturn(Map.of(current.id(), opening));
        when(strategyCycleStore.findCapitalEvents(List.of(current.id()))).thenReturn(List.of(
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
        when(strategyCycleStore.findLatestByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), first));
        when(cyclePositionPort.findFirstByCycleIds(List.of(first.id()))).thenReturn(Map.of(first.id(), opening));
        when(cyclePositionPort.findLatestByCycleIds(List.of(first.id()))).thenReturn(Map.of(first.id(), opening));
        when(strategyCycleStore.findCapitalEvents(List.of(first.id()))).thenReturn(List.of(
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
        when(strategyCycleStore.findLatestByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), first));
        when(strategyCycleStore.findFirstByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), first));
        when(cyclePositionPort.findFirstByCycleIds(List.of(first.id()))).thenReturn(Map.of(first.id(), opening));
        when(cyclePositionPort.findLatestByCycleIds(List.of(first.id()))).thenReturn(Map.of(first.id(), opening));
        when(strategyCycleStore.findCapitalEvents(List.of(first.id()))).thenReturn(List.of(
                cashEventAtKst(first.id(), openingRowId, "2000.00", java.time.LocalDateTime.of(2026, 12, 26, 10, 0)),
                cashEventAtKst(first.id(), openingRowId, "1000.00", java.time.LocalDateTime.of(2026, 12, 28, 20, 0))));
        when(marketCalendarPort.findSession(any())).thenReturn(Optional.empty()); // 12-26~12-28 KST는 세션 없음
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
        when(strategyCycleStore.findLatestByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), first));
        when(cyclePositionPort.findFirstByCycleIds(List.of(first.id()))).thenReturn(Map.of(first.id(), opening));
        when(cyclePositionPort.findLatestByCycleIds(List.of(first.id()))).thenReturn(Map.of(first.id(), opening));
        when(strategyCycleStore.findCapitalEvents(List.of(first.id()))).thenReturn(List.of(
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
        when(strategyCycleStore.findLatestByStrategyIds(vrs.stream().map(Strategy::id).toList())).thenReturn(cycles);
        when(cyclePositionPort.findFirstByCycleIds(cycleIds)).thenReturn(openings);
        when(strategyCycleStore.findCapitalEvents(cycleIds)).thenReturn(events);
        when(marketCalendarPort.findSession(start)).thenReturn(Optional.empty()); // 휴장 취급 → 04:30 경계

        List<StrategyDetail> details = assembler().toDetails(vrs,
                Map.of(vrs.get(0).accountId(), Currency.USD, vrs.get(1).accountId(), Currency.USD));

        assertThat(details).allSatisfy(d -> assertThat(d.initialDeposit()).isEqualByComparingTo("15000.00"));
        verify(marketCalendarPort, times(1)).findSession(start);
        verify(marketCalendarPort, times(1)).findSession(any());
    }

    @Test
    void detail_infinite_readsActiveVersionDivisionAndReverseMode() {
        Strategy infinite = aStrategy().build();
        StrategyCycle cycle = aStrategyCycle().strategyId(infinite.id()).startAmount(new BigDecimal("1000"))
                .startDate(LocalDate.of(2026, 11, 2)).createdAt(Instant.EPOCH).build();
        UUID versionId = UUID.randomUUID();
        when(strategyCycleStore.findLatestByStrategyIds(List.of(infinite.id()))).thenReturn(Map.of(infinite.id(), cycle));
        when(cyclePositionPort.findLatestByCycleIds(List.of(cycle.id()))).thenReturn(Map.of(cycle.id(), aCyclePosition()
                .strategyCycleId(cycle.id()).deposit(new BigDecimal("600")).avgPrice(new BigDecimal("20.00"))
                .holdings(new BigDecimal("20")).createdAt(Instant.EPOCH).build()));
        when(strategyVersionPort.findActiveByStrategyIds(List.of(infinite.id())))
                .thenReturn(Map.of(infinite.id(), new StrategyVersion(versionId, infinite.id(), 2, Instant.EPOCH)));
        when(strategyInfiniteDetailPort.findByStrategyVersionIds(List.of(versionId)))
                .thenReturn(Map.of(versionId, new StrategyInfiniteDetail(versionId, 40)));
        when(cyclePositionInfiniteDetailPort.findLatestByCycleIds(List.of(cycle.id())))
                .thenReturn(Map.of(cycle.id(), new CyclePositionInfiniteDetail(UUID.randomUUID(), true)));

        StrategyDetail detail = assembler().toDetail(infinite, Currency.USD);

        // 회차 = 매입 400 ÷ (총자산 1,000 ÷ 40분할) = 16
        assertThat(detail.kind()).isEqualTo(new KindDetail.Infinite(40, true, 16.0));
        assertThat(detail.initialDeposit()).isEqualByComparingTo("1000.00");
    }

    @Test
    void details_mixedKinds_keepRequestOrderAndLoadEachKindOnce() {
        Strategy privacy = aStrategy().type(StrategyType.PRIVACY).build();
        Strategy vr = aStrategy().type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        Strategy infinite = aStrategy().build();
        Strategy infinite2 = aStrategy().build();
        List<Strategy> strategies = List.of(infinite, privacy, vr, infinite2);

        List<StrategyDetail> details = assembler().toDetails(strategies,
                strategies.stream().collect(java.util.stream.Collectors.toMap(Strategy::accountId, s -> Currency.USD, (a, b) -> a)));

        assertThat(details).extracting(StrategyDetail::strategy).containsExactlyElementsOf(strategies);
        assertThat(details).extracting(StrategyDetail::kind).containsExactly(
                new KindDetail.Infinite(20, false, null), new KindDetail.None(), new KindDetail.Vr(null, null), new KindDetail.Infinite(20, false, null));
        verify(strategyInfiniteDetailPort, times(1)).findByStrategyVersionIds(any());
        verify(strategyVrDetailPort, times(1)).findByStrategyVersionIds(any());
    }
}
