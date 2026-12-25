package com.kista.tradingcore.trading.application.service;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.trading.domain.creation.VrRampParams;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.trading.domain.model.VrSummary;
import com.kista.tradingcore.trading.application.port.output.StrategyCycleVrPort;
import com.kista.tradingcore.trading.application.port.output.StrategyVrDetailPort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("VrStrategyDetailService 단위 테스트")
class VrStrategyDetailServiceTest {

    @Mock StrategyVrDetailPort strategyVrDetailPort;
    @Mock StrategyCycleVrPort strategyCycleVrPort;
    @Mock MarketCalendarPort marketCalendarPort; // 미스텁이면 모든 날 false → 탐색 실패라 due일 그대로

    // 오늘 — 예정일이 지났는지 판정하는 기준
    static final LocalDate TODAY = LocalDate.of(2026, 6, 13);
    @Spy Clock clock = Clock.fixed(TODAY.atTime(12, 0).atZone(TimeZones.KST).toInstant(), TimeZones.KST);

    @InjectMocks VrStrategyDetailService vrStrategyDetailService;

    @Test
    @DisplayName("saveVersionDetail() recurringAmount null이면 0으로 정규화한다 — 램프 8필드는 호출측 정규화값을 그대로 저장")
    void saveVersionDetail_normalizesNullRecurringAmount() {
        UUID versionId = UUID.randomUUID();
        when(strategyVrDetailPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        StrategyVrDetail result = vrStrategyDetailService.saveVersionDetail(
                versionId, 4, new BigDecimal("15.00"), null,
                new VrRampParams(10, 52, 26, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75")));

        assertThat(result.strategyVersionId()).isEqualTo(versionId);
        assertThat(result.recurringAmount()).isZero();
        assertThat(result.initialGradient()).isEqualTo(10);
        assertThat(result.gMax()).isEqualTo(10);
        assertThat(result.initialPoolLimitRate()).isEqualByComparingTo("0.75");
        assertThat(result.poolLimitFloor()).isEqualByComparingTo("0.75");
        verify(strategyVrDetailPort).save(any(StrategyVrDetail.class));
    }

    @Test
    @DisplayName("saveInitialCycleDetail() 등록 시점(경과 0주) gradient·poolLimitRate 스냅샷 저장 — poolLimit 달러 계산은 더 이상 이 계층에서 하지 않는다")
    void saveInitialCycleDetail_snapshotsGradientAndPoolLimitRateAtZeroWeeks() {
        UUID cycleId = UUID.randomUUID();
        // gGraceWeeks/pGraceWeeks=52 → 경과 0주는 항상 유예기간 이내라 initial* 값이 그대로 스냅샷된다
        StrategyVrDetail vrDetail = new StrategyVrDetail(UUID.randomUUID(), 4, new BigDecimal("15.00"), 100,
                10, 52, 26, 15, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.50"));
        when(strategyCycleVrPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        StrategyCycleVrDetail result = vrStrategyDetailService.saveInitialCycleDetail(
                cycleId, new BigDecimal("3000"), vrDetail);

        assertThat(result.strategyCycleId()).isEqualTo(cycleId);
        assertThat(result.value()).isEqualByComparingTo("3000");
        // gradientAt(0)/poolLimitRateAt(0) == initialGradient/initialPoolLimitRate (gMax=15여도 유예기간 이내라 미적용)
        assertThat(result.gradient()).isEqualTo(10);
        assertThat(result.poolLimitRate()).isEqualByComparingTo("0.75");
    }

    @Test
    @DisplayName("saveInitialCycleDetail() initialValue null이면 V=0으로 정규화한다")
    void saveInitialCycleDetail_nullInitialValue_defaultsToZero() {
        UUID cycleId = UUID.randomUUID();
        StrategyVrDetail vrDetail = new StrategyVrDetail(UUID.randomUUID(), 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        when(strategyCycleVrPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        StrategyCycleVrDetail result = vrStrategyDetailService.saveInitialCycleDetail(
                cycleId, null, vrDetail);

        assertThat(result.value()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("findSummary() 활성 VR 상세와 최신 사이클 상세를 합산 — poolLimit은 개장 USD pool×poolLimitRate 파생값")
    void findSummary_combinesActiveDetailAndCycleDetail() {
        UUID strategyId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        StrategyCycle latestCycle = aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(versionId)
                .startAmount(new BigDecimal("1600"))
                .startDate(LocalDate.now())
                .build();
        CyclePosition openingPosition = aCyclePosition()
                .strategyCycleId(cycleId)
                .deposit(new BigDecimal("1000"))
                .holdings(BigDecimal.valueOf(0))
                .build();
        // 최신 포지션 pool(282.83)은 개장 pool(1000)과 달라야 currentPool이 개장값 재사용이 아님을 검증할 수 있다
        CyclePosition latestPosition = aCyclePosition()
                .strategyCycleId(cycleId)
                .deposit(new BigDecimal("282.83"))
                .closingPrice(new BigDecimal("71.17"))
                .holdings(BigDecimal.valueOf(1))
                .build();
        StrategyVrDetail vrDetail = new StrategyVrDetail(versionId, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        // 총 시작금액 1600과 개장 USD pool 1000은 분리된다. poolLimit은 1000 × 0.50 = 500.00이다.
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                cycleId, new BigDecimal("3000"), 10, new BigDecimal("0.50"), 0L);
        when(strategyVrDetailPort.findActiveByStrategyId(strategyId)).thenReturn(Optional.of(vrDetail));
        when(strategyCycleVrPort.findByCycleId(cycleId)).thenReturn(Optional.of(cycleVr));

        Optional<VrSummary> result = vrStrategyDetailService.findSummary(
                strategyId, Optional.of(latestCycle), Optional.of(openingPosition.deposit()), Optional.of(latestPosition), LocalDate.of(2026, 11, 26), null);

        assertThat(result).isPresent();
        assertThat(result.get().intervalWeeks()).isEqualTo(4);
        assertThat(result.get().poolLimit()).isEqualByComparingTo("500.00");
        assertThat(result.get().poolLimitRate()).isEqualByComparingTo("0.50");
        assertThat(result.get().gradient()).isEqualTo(10);
        // currentPool은 최신 포지션 값(282.83) — 개장값(1000)이 아님
        assertThat(result.get().currentPool()).isEqualByComparingTo("282.83");
        assertThat(result.get().nextRolloverDate()).isEqualTo(LocalDate.of(2026, 12, 24)); // 기준일 + 4주
    }

    @Test
    @DisplayName("findSummary() 최신 포지션이 없으면 currentPool은 null")
    void findSummary_missingLatestPosition_currentPoolIsNull() {
        UUID strategyId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        StrategyCycle latestCycle = aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(versionId)
                .startAmount(new BigDecimal("1600"))
                .startDate(LocalDate.now())
                .build();
        CyclePosition openingPosition = aCyclePosition()
                .strategyCycleId(cycleId)
                .deposit(new BigDecimal("1000"))
                .holdings(BigDecimal.valueOf(0))
                .build();
        StrategyVrDetail vrDetail = new StrategyVrDetail(versionId, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                cycleId, new BigDecimal("3000"), 10, new BigDecimal("0.50"), 0L);
        when(strategyVrDetailPort.findActiveByStrategyId(strategyId)).thenReturn(Optional.of(vrDetail));
        when(strategyCycleVrPort.findByCycleId(cycleId)).thenReturn(Optional.of(cycleVr));

        Optional<VrSummary> result = vrStrategyDetailService.findSummary(
                strategyId, Optional.of(latestCycle), Optional.of(openingPosition.deposit()), Optional.empty(), null, null);

        assertThat(result).isPresent();
        assertThat(result.get().currentPool()).isNull();
    }

    @Test
    @DisplayName("findSummary() 개장 포지션이 없으면 잘못된 저장 상태로 즉시 실패한다")
    void findSummary_missingOpeningPosition_throwsIllegalState() {
        UUID strategyId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        StrategyCycle latestCycle = aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(versionId)
                .startAmount(new BigDecimal("1600"))
                .startDate(LocalDate.now())
                .build();
        StrategyVrDetail vrDetail = new StrategyVrDetail(versionId, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                cycleId, new BigDecimal("600"), 10, new BigDecimal("0.50"), 0L);
        when(strategyVrDetailPort.findActiveByStrategyId(strategyId)).thenReturn(Optional.of(vrDetail));
        when(strategyCycleVrPort.findByCycleId(cycleId)).thenReturn(Optional.of(cycleVr));

        assertThatThrownBy(() -> vrStrategyDetailService.findSummary(
                strategyId, Optional.of(latestCycle), Optional.empty(), Optional.empty(), null, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("VR 시작 포지션이 없습니다");
    }

    @Test
    @DisplayName("buildSummary() openingPool null이면 잘못된 저장 상태로 즉시 실패한다")
    void buildSummary_nullOpeningPool_throwsIllegalState() {
        UUID versionId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        StrategyVrDetail vrDetail = new StrategyVrDetail(versionId, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                cycleId, new BigDecimal("3000"), 10, new BigDecimal("0.50"), 0L);

        assertThatThrownBy(() -> vrStrategyDetailService.buildSummary(vrDetail, vrDetail, cycleVr, null, null, null, null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("VR 시작 포지션이 없습니다");
    }

    @Test
    @DisplayName("buildSummary() 다음 롤오버 예정값 — 최초 사이클 시작일부터 nextRolloverDate까지 경과 주수로 램프 재계산")
    void buildSummary_nextRampValues_computedAtNextRolloverDate() {
        UUID versionId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        // 운영 전략과 같은 설정: interval 2, initialGradient 11, gGrace 2, gStep 52, initialPoolLimitRate 0.70, pGrace 2, pStep 26
        StrategyVrDetail vrDetail = new StrategyVrDetail(versionId, 2, new BigDecimal("15.00"), 0,
                11, 2, 52, 20, new BigDecimal("0.70"), 2, 26, new BigDecimal("0.50"));
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                cycleId, new BigDecimal("3000"), 11, new BigDecimal("0.70"), 0L);
        LocalDate firstStart = LocalDate.of(2026, 12, 12);

        // 최초 사이클이 현재 사이클 — nextRolloverDate 12-26은 경과 2주라 유예 종료 첫 단계
        VrSummary summary = vrStrategyDetailService.buildSummary(
                vrDetail, vrDetail, cycleVr, new BigDecimal("1000"), null, firstStart, firstStart);

        assertThat(summary.nextRolloverDate()).isEqualTo(LocalDate.of(2026, 12, 26));
        assertThat(summary.nextGradient()).isEqualTo(12);
        assertThat(summary.nextPoolLimitRate()).isEqualByComparingTo("0.65");
    }

    @Test
    @DisplayName("buildSummary() 운영 중 주기를 바꿨으면 다음 롤오버 예정일은 사이클 버전 주기, 설정·램프 예정값은 활성 버전")
    void buildSummary_reconfiguredInterval_nextRolloverFromCycleVersion() {
        StrategyVrDetail active = new StrategyVrDetail(UUID.randomUUID(), 4, new BigDecimal("20.00"), 0,
                11, 2, 52, 20, new BigDecimal("0.70"), 2, 26, new BigDecimal("0.50"));
        StrategyVrDetail cycleVersion = new StrategyVrDetail(UUID.randomUUID(), 2, new BigDecimal("15.00"), 0,
                11, 2, 52, 20, new BigDecimal("0.70"), 2, 26, new BigDecimal("0.50"));
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                UUID.randomUUID(), new BigDecimal("3000"), 11, new BigDecimal("0.70"), 0L);
        LocalDate start = LocalDate.of(2026, 12, 12);

        VrSummary summary = vrStrategyDetailService.buildSummary(
                active, cycleVersion, cycleVr, new BigDecimal("1000"), null, start, start);

        assertThat(summary.nextRolloverDate()).isEqualTo(LocalDate.of(2026, 12, 26));
        assertThat(summary.intervalWeeks()).isEqualTo(4);
        assertThat(summary.bandWidth()).isEqualByComparingTo("20.00");
        // 램프 주수는 롤오버와 같이 사이클 버전 주기(2주)로 센다 — 활성 버전 주기(4주)로 세면 한 사이클 앞서 간다
        assertThat(summary.nextGradient()).isEqualTo(active.gradientAt(2));
        assertThat(summary.nextPoolLimitRate()).isEqualByComparingTo(active.poolLimitRateAt(2));
    }

    @Test
    @DisplayName("buildSummary() 다음 롤오버가 없거나, 램프 주수 기록이 없는 사이클인데 최초 시작일도 모르면 예정값은 null")
    void buildSummary_noNextRollover_nextRampValuesNull() {
        StrategyVrDetail vrDetail = new StrategyVrDetail(UUID.randomUUID(), 2, new BigDecimal("15.00"), 0,
                11, 2, 52, 20, new BigDecimal("0.70"), 2, 26, new BigDecimal("0.50"));
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                UUID.randomUUID(), new BigDecimal("3000"), 11, new BigDecimal("0.70"), 0L);
        StrategyCycleVrDetail legacyCycleVr = new StrategyCycleVrDetail(
                UUID.randomUUID(), new BigDecimal("3000"), 11, new BigDecimal("0.70"), null);

        VrSummary ended = vrStrategyDetailService.buildSummary(
                vrDetail, vrDetail, cycleVr, new BigDecimal("1000"), null, null, LocalDate.of(2026, 12, 12));
        VrSummary noFirst = vrStrategyDetailService.buildSummary(
                vrDetail, vrDetail, legacyCycleVr, new BigDecimal("1000"), null, LocalDate.of(2026, 12, 12), null);

        assertThat(ended.nextGradient()).isNull();
        assertThat(ended.nextPoolLimitRate()).isNull();
        assertThat(noFirst.nextRolloverDate()).isEqualTo(LocalDate.of(2026, 12, 26));
        assertThat(noFirst.nextGradient()).isNull();
        assertThat(noFirst.nextPoolLimitRate()).isNull();
    }

    @Test
    @DisplayName("buildSummary() 다음 롤오버 예정일은 due일이 비거래일이면 직전 거래일 — 램프 예정값은 due일 기준 그대로")
    void buildSummary_nextRolloverDate_movesToLastTradingDay() {
        StrategyVrDetail vrDetail = new StrategyVrDetail(UUID.randomUUID(), 2, new BigDecimal("15.00"), 0,
                11, 2, 52, 20, new BigDecimal("0.70"), 2, 26, new BigDecimal("0.50"));
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                UUID.randomUUID(), new BigDecimal("3000"), 11, new BigDecimal("0.70"), 0L);
        LocalDate firstStart = LocalDate.of(2026, 12, 12);
        // due 12-26(KST 토) = 미국 12-25 휴장 → 직전 거래일 12-25(KST 금)
        when(marketCalendarPort.isMarketOpen(any())).thenAnswer(inv -> LocalDate.of(2026, 12, 25).equals(inv.getArgument(0)));

        VrSummary summary = vrStrategyDetailService.buildSummary(
                vrDetail, vrDetail, cycleVr, new BigDecimal("1000"), null, firstStart, firstStart);

        assertThat(summary.nextRolloverDate()).isEqualTo(LocalDate.of(2026, 12, 25));
        assertThat(summary.nextGradient()).isEqualTo(12); // 경과 1주(12-25)가 아니라 due일 2주 기준
        assertThat(summary.nextPoolLimitRate()).isEqualByComparingTo("0.65");
    }

    @Test
    @DisplayName("buildSummary() 당겨진 사이클(06-01 월 시작 → 06-13 토 사이클)의 다음 롤오버 예정 G는 사이클 램프 주수 2 + 주기 2 = 4주 기준")
    void buildSummary_nextGradient_afterEarlyRoll_countsScheduledWeeks() {
        StrategyVrDetail vrDetail = new StrategyVrDetail(UUID.randomUUID(), 2, new BigDecimal("15.00"), 0,
                11, 4, 52, 20, new BigDecimal("0.70"), 4, 0, new BigDecimal("0.50"));
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                UUID.randomUUID(), new BigDecimal("3000"), 11, new BigDecimal("0.70"), 2L);

        VrSummary summary = vrStrategyDetailService.buildSummary(
                vrDetail, vrDetail, cycleVr, new BigDecimal("1000"), null, LocalDate.of(2026, 6, 13), LocalDate.of(2026, 6, 1));

        assertThat(summary.nextRolloverDate()).isEqualTo(LocalDate.of(2026, 6, 27));
        assertThat(summary.nextGradient()).isEqualTo(12); // 최초 시작부터 26일이지만 일정상 4주
    }

    @Test
    @DisplayName("buildSummary() 휴장 앞당김이 4일 쌓인 사이클도 사이클 램프 주수로 세어 예정 G가 일정대로 오른다(일수 반올림이면 한 주 적음)")
    void buildSummary_nextGradient_afterFourDaysOfEarlyRolls_countsScheduledWeeks() {
        // KST 2026-12-22(화) 시작 2주: 1-19→1-16(MLK, 3일), 3-30→3-26(성금요일, 1일 더) — 3-26 시작 사이클은 일정상 14주, 다음 due 04-09
        StrategyVrDetail vrDetail = new StrategyVrDetail(UUID.randomUUID(), 2, new BigDecimal("15.00"), 0,
                10, 16, 52, 20, new BigDecimal("0.70"), 52, 0, new BigDecimal("0.70"));
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                UUID.randomUUID(), new BigDecimal("3000"), 10, new BigDecimal("0.70"), 14L);

        VrSummary summary = vrStrategyDetailService.buildSummary(
                vrDetail, vrDetail, cycleVr, new BigDecimal("1000"), null, LocalDate.of(2027, 3, 26), LocalDate.of(2026, 12, 22));

        assertThat(summary.nextRolloverDate()).isEqualTo(LocalDate.of(2027, 4, 9));
        assertThat(summary.nextGradient()).isEqualTo(11); // 일정상 16주 — 최초 시작부터 108일을 반올림하면 15주라 10에 머문다
    }

    @Test
    @DisplayName("buildSummary() 롤오버일이 여러 번 지난 전략(장기 정지)은 가장 최근에 지난 롤오버일과 그때의 램프 값을 보여 준다 — 재개 뒤 롤오버와 같은 규칙")
    void buildSummary_severalIntervalsOverdue_usesLatestPassedDue() {
        StrategyVrDetail vrDetail = new StrategyVrDetail(UUID.randomUUID(), 2, new BigDecimal("15.00"), 0,
                11, 2, 2, 20, new BigDecimal("0.70"), 52, 26, new BigDecimal("0.50"));
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                UUID.randomUUID(), new BigDecimal("3000"), 11, new BigDecimal("0.70"), 0L);
        LocalDate start = TODAY.minusWeeks(7); // 2주 주기 3번 지남 — 다음은 1주 뒤

        VrSummary summary = vrStrategyDetailService.buildSummary(
                vrDetail, vrDetail, cycleVr, new BigDecimal("1000"), null, start, start);

        assertThat(summary.nextRolloverDate()).isEqualTo(start.plusWeeks(6));
        assertThat(summary.nextGradient()).isEqualTo(vrDetail.gradientAt(6));
    }
}
