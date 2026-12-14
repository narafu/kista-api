package com.kista.tradingcore.trading.application.service;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.shared.support.FixedClockTestConfig.FIXED;
import com.kista.tradingcore.trading.domain.creation.VrRampParams;

import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCyclePort;
import com.kista.tradingcore.trading.application.port.output.StrategyCycleVrPort;
import com.kista.tradingcore.trading.application.port.output.StrategyVersionPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CycleSnapshotCreatorTest {

    @Mock StrategyCyclePort strategyCyclePort;
    @Mock CyclePositionPort cyclePositionPort;
    @Mock StrategyCycleVrPort strategyCycleVrPort;
    @Mock StrategyVersionPort strategyVersionPort;
    @Mock VrStrategyDetailService vrStrategyDetailService;

    @Test
    void createVrCycleAndSnapshot_usesTotalOpeningAssetsForCycleStartAmount() {
        UUID strategyId = UUID.randomUUID();
        UUID strategyVersionId = UUID.randomUUID();
        StrategyCycle savedCycle = StrategyCycle.start(strategyId, strategyVersionId, new BigDecimal("1600.00"), new BigDecimal("1600.00"), LocalDate.of(2026, 1, 6));
        AccountBalance postBalance = new AccountBalance(5, new BigDecimal("100.00"), new BigDecimal("1000.00"));

        when(strategyCyclePort.save(any(StrategyCycle.class))).thenReturn(savedCycle);

        CycleSnapshotCreator creator = new CycleSnapshotCreator(
                strategyCyclePort, cyclePositionPort, strategyCycleVrPort, strategyVersionPort, vrStrategyDetailService, FIXED);
        creator.createVrCycleAndSnapshot(new CycleSnapshotCreator.VrCycleStart(strategyId, strategyVersionId, postBalance,
                new BigDecimal("120.00"), new BigDecimal("900.00"), 10, new BigDecimal("0.50"), 4L, LocalDate.now(FIXED)));

        ArgumentCaptor<StrategyCycle> cycleCaptor = ArgumentCaptor.forClass(StrategyCycle.class);
        ArgumentCaptor<CyclePosition> positionCaptor = ArgumentCaptor.forClass(CyclePosition.class);
        verify(strategyCyclePort).save(cycleCaptor.capture());
        verify(cyclePositionPort).save(positionCaptor.capture());

        assertThat(cycleCaptor.getValue().startAmount()).isEqualByComparingTo("1600.00");
        assertThat(cycleCaptor.getValue().startAmount().scale()).isEqualTo(2);
        assertThat(cycleCaptor.getValue().openAmount()).isEqualByComparingTo(cycleCaptor.getValue().startAmount()); // 개장 평가 = 종가 평가 시작 금액
        assertThat(positionCaptor.getValue().deposit()).isEqualByComparingTo("1000.00");
        assertThat(positionCaptor.getValue().holdings()).isEqualTo(new BigDecimal("5"));
    }

    @Test
    void createVrCycleAndSnapshot_roundsFractionalCentStartAmountHalfUp() {
        UUID strategyId = UUID.randomUUID();
        UUID strategyVersionId = UUID.randomUUID();
        StrategyCycle savedCycle = StrategyCycle.start(strategyId, strategyVersionId, new BigDecimal("1600.01"), new BigDecimal("1600.01"), LocalDate.of(2026, 1, 6));
        AccountBalance postBalance = new AccountBalance(1, new BigDecimal("100.00"), new BigDecimal("1000.00"));

        when(strategyCyclePort.save(any(StrategyCycle.class))).thenReturn(savedCycle);

        CycleSnapshotCreator creator = new CycleSnapshotCreator(
                strategyCyclePort, cyclePositionPort, strategyCycleVrPort, strategyVersionPort, vrStrategyDetailService, FIXED);
        creator.createVrCycleAndSnapshot(new CycleSnapshotCreator.VrCycleStart(strategyId, strategyVersionId, postBalance,
                new BigDecimal("600.005"), new BigDecimal("900.00"), 10, new BigDecimal("0.50"), 4L, LocalDate.now(FIXED)));

        ArgumentCaptor<StrategyCycle> cycleCaptor = ArgumentCaptor.forClass(StrategyCycle.class);
        verify(strategyCyclePort).save(cycleCaptor.capture());

        assertThat(cycleCaptor.getValue().startAmount()).isEqualByComparingTo("1600.01");
        assertThat(cycleCaptor.getValue().startAmount().scale()).isEqualTo(2);
    }

    @Test
    void createCycleAndSnapshot_opensCycleWithOpenAmountEqualToSeed() {
        UUID strategyId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        when(strategyCyclePort.save(any(StrategyCycle.class))).thenAnswer(i -> i.getArgument(0));

        CycleSnapshotCreator creator = new CycleSnapshotCreator(
                strategyCyclePort, cyclePositionPort, strategyCycleVrPort, strategyVersionPort, vrStrategyDetailService, FIXED);
        creator.createCycleAndSnapshot(strategyId, versionId, new BigDecimal("1000.00"), new BigDecimal("50.00"));

        ArgumentCaptor<StrategyCycle> cycleCaptor = ArgumentCaptor.forClass(StrategyCycle.class);
        verify(strategyCyclePort).save(cycleCaptor.capture());
        assertThat(cycleCaptor.getValue().startAmount()).isEqualByComparingTo("1000.00");
        assertThat(cycleCaptor.getValue().openAmount()).isEqualByComparingTo("1000.00");
    }

    @Test
    void issueVrVersion_onlyIssuesNewVersion_keepsCurrentCycle() {
        UUID strategyId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        UUID newVersionId = UUID.randomUUID();
        VrRampParams ramp = new VrRampParams(10, 52, 26, 10, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        when(strategyVersionPort.nextVersionNo(strategyId)).thenReturn(3);
        when(strategyVersionPort.save(any())).thenReturn(new StrategyVersion(newVersionId, strategyId, 3, null));

        CycleSnapshotCreator creator = new CycleSnapshotCreator(
                strategyCyclePort, cyclePositionPort, strategyCycleVrPort, strategyVersionPort, vrStrategyDetailService, FIXED);
        creator.issueVrVersion(new CycleSnapshotCreator.VrReconfiguration(
                strategyId, cycleId, 4, new BigDecimal("15.00"), 0, ramp, new BigDecimal("1000.00"), null));

        // 새 버전과 VR 버전 상세만 저장 — 현재 사이클·잔고·사이클 VR 상세는 그대로(다음 롤오버부터 새 버전 적용)
        verify(vrStrategyDetailService).saveVersionDetail(newVersionId, 4, new BigDecimal("15.00"), 0, ramp);
        verify(strategyCyclePort, never()).markEnded(any(), any(), any());
        verify(strategyCyclePort, never()).save(any());
        verify(strategyCyclePort, never()).updateStrategyVersion(any(), any());
        verify(strategyCycleVrPort, never()).save(any());
        verify(cyclePositionPort, never()).updateBalance(any(), any());
    }

    @Test
    void reconfigureVrCycleBeforeStart_swapsVersionAndResnapshotsCycleVr_withoutTouchingBalance() {
        UUID strategyId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        UUID newVersionId = UUID.randomUUID();
        StrategyVrDetail newDetail = new StrategyVrDetail(
                newVersionId, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        VrRampParams ramp = new VrRampParams(10, 52, 26, 10, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        when(strategyVersionPort.nextVersionNo(strategyId)).thenReturn(2);
        when(strategyVersionPort.save(any())).thenReturn(new StrategyVersion(newVersionId, strategyId, 2, null));
        when(vrStrategyDetailService.saveVersionDetail(newVersionId, 4, new BigDecimal("15.00"), 0, ramp))
                .thenReturn(newDetail);

        CycleSnapshotCreator creator = new CycleSnapshotCreator(
                strategyCyclePort, cyclePositionPort, strategyCycleVrPort, strategyVersionPort, vrStrategyDetailService, FIXED);
        creator.reconfigureVrCycleBeforeStart(new CycleSnapshotCreator.VrReconfiguration(
                strategyId, cycleId, 4, new BigDecimal("15.00"), 0, ramp, new BigDecimal("1000.00"), 0L));

        verify(strategyCyclePort, never()).markEnded(any(), any(), any());
        verify(strategyCyclePort, never()).save(any());
        verify(strategyCyclePort).updateStrategyVersion(cycleId, newVersionId);
        verify(strategyCyclePort, never()).updateStartAmount(any(), any());
        verify(cyclePositionPort, never()).updateBalance(any(), any());
        ArgumentCaptor<StrategyCycleVrDetail> vr = ArgumentCaptor.forClass(StrategyCycleVrDetail.class);
        verify(strategyCycleVrPort).save(vr.capture());
        assertThat(vr.getValue().strategyCycleId()).isEqualTo(cycleId);
        assertThat(vr.getValue().value()).isEqualByComparingTo("1000.00");
        assertThat(vr.getValue().gradient()).isEqualTo(newDetail.gradientAt(0));
        assertThat(vr.getValue().poolLimitRate()).isEqualByComparingTo(newDetail.poolLimitRateAt(0));
        // 다음 버전 번호로 새 버전을 저장한다 — 최대 version_no가 현재 버전이 된다
        InOrder order = inOrder(strategyVersionPort);
        order.verify(strategyVersionPort).nextVersionNo(strategyId);
        order.verify(strategyVersionPort).save(any());
    }
}
