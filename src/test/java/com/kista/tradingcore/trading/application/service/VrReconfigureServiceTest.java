package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.calendar.domain.model.DstInfo;
import static com.kista.shared.support.FixedClockTestConfig.FIXED;
import static com.kista.tradingcore.support.StrategyCommands.*;
import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.kista.tradingcore.trading.domain.creation.VrRampInput;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.trading.domain.model.CancelResult;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.trading.application.event.NewCycleStartedEvent;
import com.kista.tradingcore.trading.application.event.StrategyCapitalChangedEvent;
import com.kista.tradingcore.trading.domain.model.ReconfigureVrCommand;
import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import com.kista.tradingcore.trading.domain.model.StrategyValidation;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.application.port.output.StrategyCyclePort;
import com.kista.tradingcore.trading.application.port.output.StrategyCycleVrPort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.application.port.output.StrategyVrDetailPort;
import com.kista.tradingcore.broker.application.port.output.BrokerPricePort;
import com.kista.tradingcore.support.TradingFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;

// VrReconfigureService 단위 테스트 — 파라미터 수정(시작 후 새 버전만·시작 전 in-place)/램프 시계·검증/소유권 분기 검증
// package-private VrReconfigureService와 같은 패키지에 위치 (application.service.trading)
@ExtendWith(MockitoExtension.class)
@DisplayName("VrReconfigureService 단위 테스트")
class VrReconfigureServiceTest {

    @Mock StrategyPort strategyPort;
    @Mock AccountPort accountPort;
    @Mock StrategyCyclePort strategyCyclePort;
    @Mock StrategyVrDetailPort strategyVrDetailPort;
    @Mock StrategyCycleVrPort strategyCycleVrPort;
    @Mock CyclePositionPort cyclePositionPort;
    @Mock CycleSnapshotCreator cycleSnapshotCreator;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock MarketCalendarPort marketCalendarPort;

    VrReconfigureService service;

    private final UUID strategyId = UUID.randomUUID();
    private final UUID requesterId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final UUID strategyVersionId = UUID.randomUUID();
    private final UUID cycleId = UUID.randomUUID();

    private Account account;
    private Strategy vrStrategy;
    private StrategyCycle currentCycle;
    private StrategyVrDetail currentDetail;
    private StrategyCycleVrDetail currentCycleVr;
    private CyclePosition latestPosition;
    private LocalDate today;

    @BeforeEach
    void setUp() {
        service = new VrReconfigureService(strategyPort, accountPort, strategyCyclePort, strategyVrDetailPort, strategyCycleVrPort,
                cyclePositionPort, cycleSnapshotCreator, eventPublisher, marketCalendarPort, FIXED);
        account = TradingFixtures.stockAccount(accountId, requesterId);
        vrStrategy = aStrategy()
                .id(strategyId)
                .accountId(accountId)
                .type(StrategyType.VR)
                .ticker(StrategyTicker.TQQQ)
                .build();
        currentCycle = aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(strategyVersionId)
                .startAmount(BigDecimal.valueOf(1000))
                .startDate(LocalDate.now(FIXED).minusWeeks(4))
                .build();
        // 기본 램프: initialGradient=10/gMax=15/gGraceWeeks=gStepWeeks=52,26 / initialPoolLimitRate=0.75/floor=0.50
        currentDetail = new StrategyVrDetail(strategyVersionId, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 15, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.50"));
        currentCycleVr = new StrategyCycleVrDetail(cycleId, new BigDecimal("1000.00"), 10, new BigDecimal("0.75"), 0L);
        latestPosition = aCyclePosition()
                .strategyCycleId(cycleId)
                .deposit(new BigDecimal("500.00"))
                .closingPrice(new BigDecimal("95.00"))
                .avgPrice(new BigDecimal("50.00"))
                .holdings(BigDecimal.valueOf(10))
                .build();
        // 서비스 내부와 동일한 SSOT 호출 — DstInfo.nextTradeDate(고정 시각)를 테스트에서도 그대로 재사용
        today = com.kista.tradingcore.calendar.domain.model.DstInfo.nextTradeDate(ZonedDateTime.now(FIXED));
    }

    // reconfigure()가 검증을 통과해 cycleSnapshotCreator.issueVrVersion(시작 후)까지 도달하는 공통 스텁 체인.
    // 일부 테스트(램프 검증 실패)는 이 체인 중 뒷부분(findFirstByStrategyId 이후) 스텁이 실제로는 호출되지 않으므로 lenient 처리.
    private void stubHappyPathChain(LocalDate firstStartDate) {
        lenient().when(strategyPort.findByIdOrThrow(strategyId)).thenReturn(vrStrategy);
        lenient().when(accountPort.requireOwnedAccount(accountId, requesterId)).thenReturn(account);
        lenient().when(strategyCyclePort.requireLatestByStrategyId(strategyId)).thenReturn(currentCycle);
        lenient().when(strategyVrDetailPort.findActiveByStrategyId(strategyId)).thenReturn(Optional.of(currentDetail));
        lenient().when(strategyCycleVrPort.findByCycleId(cycleId)).thenReturn(Optional.of(currentCycleVr));
        lenient().when(cyclePositionPort.findLatestOneByStrategyId(strategyId)).thenReturn(Optional.of(latestPosition));
        StrategyCycle firstCycle = aStrategyCycle()
                .strategyId(strategyId)
                .strategyVersionId(strategyVersionId)
                .startAmount(BigDecimal.valueOf(500))
                .startDate(firstStartDate)
                .build();
        lenient().when(strategyCyclePort.findFirstByStrategyId(strategyId)).thenReturn(Optional.of(firstCycle));
    }

    private void stubHappyPathChain() {
        stubHappyPathChain(today.minusWeeks(10));
    }

    // cycleSnapshotCreator.issueVrVersion(...) 호출 인자 전체를 캡처해 검증하기 위한 홀더
    private record CapturedCall(
            UUID strategyId, UUID currentCycleId,
            Integer intervalWeeks, BigDecimal bandWidth, Integer recurringAmount,
            Integer initialGradient, Integer gGraceWeeks, Integer gStepWeeks, Integer gMax,
            BigDecimal initialPoolLimitRate, Integer pGraceWeeks, Integer pStepWeeks, BigDecimal poolLimitFloor,
            BigDecimal value, Long weeks) {
    }

    private CapturedCall captureReconfigureCall() {
        ArgumentCaptor<CycleSnapshotCreator.VrReconfiguration> captor =
                ArgumentCaptor.forClass(CycleSnapshotCreator.VrReconfiguration.class);
        verify(cycleSnapshotCreator).issueVrVersion(captor.capture());
        CycleSnapshotCreator.VrReconfiguration r = captor.getValue();
        var ramp = r.ramp();
        return new CapturedCall(
                r.strategyId(), r.currentCycleId(),
                r.intervalWeeks(), r.bandWidth(), r.recurringAmount(),
                ramp.initialGradient(), ramp.gGraceWeeks(), ramp.gStepWeeks(), ramp.gMax(),
                ramp.initialPoolLimitRate(), ramp.pGraceWeeks(), ramp.pStepWeeks(), ramp.poolLimitFloor(),
                r.value(), r.weeks());
    }

    @Test
    void reconfigure_rejects_archived_strategy() {
        when(strategyPort.findByIdOrThrow(strategyId)).thenReturn(aStrategy()
                .id(strategyId)
                .accountId(accountId)
                .type(StrategyType.VR)
                .status(StrategyStatus.ARCHIVED)
                .ticker(StrategyTicker.TQQQ)
                .build());
        when(accountPort.requireOwnedAccount(accountId, requesterId)).thenReturn(account);

        assertThatThrownBy(() -> service.reconfigure(strategyId, requesterId, reconfigureVr().bandWidth("20.00").build()))
                .isInstanceOf(IllegalStateException.class).hasMessage("종료된 전략은 변경할 수 없습니다.");

    }

    // --- 1) 순수 파라미터 수정 (투자금 추가 없음) ---

    @Test
    @DisplayName("순수 파라미터 수정: bandWidth만 변경 → V 이월, holdings/deposit 불변, 나머지 램프값 상속")
    void reconfigure_pureParamChange_carriesOverBalanceAndValue() {
        stubHappyPathChain();
        ReconfigureVrCommand cmd = reconfigureVr().bandWidth("20.00").build();

        service.reconfigure(strategyId, requesterId, cmd);

        CapturedCall captured = captureReconfigureCall();
        assertThat(captured.bandWidth()).isEqualByComparingTo("20.00");
        // 나머지 램프 파라미터는 미지정이므로 현재 활성 버전 값 그대로 상속
        assertThat(captured.intervalWeeks()).isEqualTo(currentDetail.intervalWeeks());
        assertThat(captured.recurringAmount()).isEqualTo(currentDetail.recurringAmount());
        assertThat(captured.initialGradient()).isEqualTo(currentDetail.initialGradient());
        assertThat(captured.gGraceWeeks()).isEqualTo(currentDetail.gGraceWeeks());
        assertThat(captured.gStepWeeks()).isEqualTo(currentDetail.gStepWeeks());
        assertThat(captured.gMax()).isEqualTo(currentDetail.gMax());
        assertThat(captured.initialPoolLimitRate()).isEqualByComparingTo(currentDetail.initialPoolLimitRate());
        assertThat(captured.pGraceWeeks()).isEqualTo(currentDetail.pGraceWeeks());
        assertThat(captured.pStepWeeks()).isEqualTo(currentDetail.pStepWeeks());
        assertThat(captured.poolLimitFloor()).isEqualByComparingTo(currentDetail.poolLimitFloor());
        // 시작 후 재설정은 새 버전만 — 현재 사이클 V를 그대로 넘기고(시작 전 경로용), 사이클 종료·새 사이클·주문 취소·새 사이클 알림 없음
        assertThat(captured.value()).isEqualByComparingTo(currentCycleVr.value());
        verify(cycleSnapshotCreator, never()).reconfigureVrCycleBeforeStart(any(CycleSnapshotCreator.VrReconfiguration.class));
        verify(strategyCyclePort, never()).markEnded(any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any(NewCycleStartedEvent.class));

        verify(eventPublisher).publishEvent(new StrategyCapitalChangedEvent(requesterId));
    }

    // --- 4) 비-VR 전략 ---

    @Test
    @DisplayName("비-VR 전략 재설정 시도 → IllegalArgumentException")
    void reconfigure_nonVrStrategy_throwsIllegalArgumentException() {
        Strategy infiniteStrategy = aStrategy().id(strategyId).accountId(accountId).build();
        when(strategyPort.findByIdOrThrow(strategyId)).thenReturn(infiniteStrategy);
        when(accountPort.requireOwnedAccount(accountId, requesterId)).thenReturn(account);

        assertThatThrownBy(() -> service.reconfigure(strategyId, requesterId, reconfigureVr().build()))
                .isInstanceOf(IllegalArgumentException.class);

    }

    // --- 5) 소유권 불일치 ---

    @Test
    @DisplayName("소유권 불일치 → SecurityException 그대로 전파")
    void reconfigure_ownershipMismatch_propagatesSecurityException() {
        when(strategyPort.findByIdOrThrow(strategyId)).thenReturn(vrStrategy);
        when(accountPort.requireOwnedAccount(accountId, requesterId))
                .thenThrow(new SecurityException("계좌에 대한 접근 권한이 없습니다"));

        assertThatThrownBy(() -> service.reconfigure(strategyId, requesterId, reconfigureVr().build()))
                .isInstanceOf(SecurityException.class);

    }

    // --- 6) 램프 시계 유지 확인 ---

    @Test
    @DisplayName("시작 후 재설정은 새 버전만 발급하고 램프 주수를 넘기지 않는다 — 램프 시계는 다음 롤오버가 사이클 ramp_weeks로 센다")
    void reconfigure_afterStart_passesNoRampWeeks() {
        stubHappyPathChain(today.minusWeeks(60));
        // 램프값을 새로 지정해도 사이클 램프 시계와 무관하게 새 버전에만 반영된다
        ReconfigureVrCommand cmd = reconfigureVr().vrRamp(new VrRampInput(12, null, null, null, null, null, null, null)).build();

        service.reconfigure(strategyId, requesterId, cmd);

        CapturedCall captured = captureReconfigureCall();
        assertThat(captured.weeks()).isNull();
        assertThat(captured.initialGradient()).isEqualTo(12);
        // 최초 사이클 조회는 시작 판정(최초 사이클이면 첫 개장 시각까지 시작 전)에 한 번 — 레거시 램프 폴백에는 쓰지 않는다
        verify(strategyCyclePort, times(1)).findFirstByStrategyId(strategyId);
    }

    // --- 6-a) 사이클 행 잠금 — 투자금 추가·인출과 직렬화 ---

    @Test
    @DisplayName("사이클 행을 잠근 뒤에 V와 활성 버전을 읽는다")
    void reconfigure_locksCycleBeforeReading() {
        stubHappyPathChain();
        when(strategyCyclePort.findLatestByStrategyId(strategyId)).thenReturn(Optional.of(currentCycle));

        service.reconfigure(strategyId, requesterId, reconfigureVr().bandWidth("20.00").build());

        InOrder order = inOrder(strategyCyclePort, strategyVrDetailPort, strategyCycleVrPort, cycleSnapshotCreator);
        order.verify(strategyCyclePort).lockForUpdate(cycleId);
        order.verify(strategyVrDetailPort).findActiveByStrategyId(strategyId);
        order.verify(strategyCycleVrPort).findByCycleId(cycleId);
        order.verify(cycleSnapshotCreator).issueVrVersion(any(CycleSnapshotCreator.VrReconfiguration.class));
    }

    @Test
    @DisplayName("잠금을 기다리는 동안 새 사이클이 열렸으면 저장하지 않고 거절한다")
    void reconfigure_rejectsWhenCycleChangedWhileWaitingForLock() {
        stubHappyPathChain();
        StrategyCycle closedCycle = aStrategyCycle().id(UUID.randomUUID()).strategyId(strategyId).strategyVersionId(strategyVersionId).build();
        when(strategyCyclePort.findLatestByStrategyId(strategyId)).thenReturn(Optional.of(closedCycle));

        assertThatThrownBy(() -> service.reconfigure(strategyId, requesterId, reconfigureVr().bandWidth("20.00").build()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("다시 시도");

        verifyNoInteractions(cycleSnapshotCreator, eventPublisher);
    }

    // --- 6-b) 시작 전 재설정 — 첫 사이클 in-place 갱신 ---

    @Test
    @DisplayName("시작예정일이 미래면 reconfigureVrCycleBeforeStart 호출 — weeks=0, 새 사이클 알림 없음, 캐시 무효화 이벤트는 발행")
    void reconfigure_beforeStart_updatesInPlace() {
        stubHappyPathChain(LocalDate.now(FIXED).plusDays(5)); // 최초 사이클도 미래 시작 → 경과 주수 음수, 0으로 보정
        currentCycle = aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(strategyVersionId)
                .startAmount(BigDecimal.valueOf(1000))
                .startDate(LocalDate.now(FIXED).plusDays(5))
                .build();
        when(strategyCyclePort.requireLatestByStrategyId(strategyId)).thenReturn(currentCycle);

        service.reconfigure(strategyId, requesterId, reconfigureVr().bandWidth("20.00").build());

        ArgumentCaptor<CycleSnapshotCreator.VrReconfiguration> captor =
                ArgumentCaptor.forClass(CycleSnapshotCreator.VrReconfiguration.class);
        verify(cycleSnapshotCreator).reconfigureVrCycleBeforeStart(captor.capture());
        verify(cycleSnapshotCreator, never()).issueVrVersion(any(CycleSnapshotCreator.VrReconfiguration.class));
        assertThat(captor.getValue().weeks()).isZero(); // 최초 사이클도 미래 시작 → 음수 보정 0
        verify(eventPublisher).publishEvent(new StrategyCapitalChangedEvent(requesterId));
        verify(eventPublisher, never()).publishEvent(any(NewCycleStartedEvent.class));
    }

    @Test
    @DisplayName("시작 전 경로는 현재 사이클에 보관된 램프 weeks를 그대로 쓴다 — 당일 사이클이 최초가 아니면 리셋하지 않는다")
    void reconfigure_beforeStart_keepsRampClockFromFirstCycle() {
        currentCycleVr = new StrategyCycleVrDetail(cycleId, new BigDecimal("1000.00"), 10, new BigDecimal("0.75"), 10L);
        stubHappyPathChain(today.minusWeeks(10));
        currentCycle = aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(strategyVersionId)
                .startAmount(BigDecimal.valueOf(1000))
                .startDate(today)
                .build(); // startDate == nextTradeDate → 시작 전
        when(strategyCyclePort.requireLatestByStrategyId(strategyId)).thenReturn(currentCycle);

        service.reconfigure(strategyId, requesterId, reconfigureVr().bandWidth("20.00").build());

        ArgumentCaptor<CycleSnapshotCreator.VrReconfiguration> captor =
                ArgumentCaptor.forClass(CycleSnapshotCreator.VrReconfiguration.class);
        verify(cycleSnapshotCreator).reconfigureVrCycleBeforeStart(captor.capture());
        assertThat(captor.getValue().weeks()).isEqualTo(10L);
    }

    // 조기 마감 03:00의 주문 경계 전후 — 02:29는 시작 전, 02:30은 시작 후
    @Test
    @DisplayName("조기 마감 경계: 02:29는 시작 전 경로, 02:30은 시작 후 경로")
    void reconfigure_boundaryAtStartDate_switchesPathAround0430Kst() {
        stubHappyPathChain();
        LocalDate startDate = LocalDate.of(2026, 1, 6); // 화요일
        currentCycle = aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(strategyVersionId)
                .startAmount(BigDecimal.valueOf(1000))
                .startDate(startDate)
                .build();
        when(strategyCyclePort.requireLatestByStrategyId(strategyId)).thenReturn(currentCycle);
        var close = startDate.atTime(3, 0).atZone(TimeZones.KST).toInstant();
        when(marketCalendarPort.findSession(startDate)).thenReturn(Optional.of(new MarketSessionTimes(close.minusSeconds(12600), close)));

        for (boolean before : new boolean[]{true, false}) {
            Clock clock = Clock.fixed(
                    startDate.atTime(2, before ? 29 : 30).atZone(TimeZones.KST).toInstant(), TimeZones.KST);
            VrReconfigureService boundaryService = new VrReconfigureService(strategyPort, accountPort, strategyCyclePort,
                    strategyVrDetailPort, strategyCycleVrPort, cyclePositionPort, cycleSnapshotCreator,
                    eventPublisher, marketCalendarPort, clock);

            boundaryService.reconfigure(strategyId, requesterId, reconfigureVr().bandWidth("20.00").build());

            if (before) {
                verify(cycleSnapshotCreator).reconfigureVrCycleBeforeStart(any(CycleSnapshotCreator.VrReconfiguration.class));
                verify(cycleSnapshotCreator, never()).issueVrVersion(any(CycleSnapshotCreator.VrReconfiguration.class));
            } else {
                verify(cycleSnapshotCreator).issueVrVersion(any(CycleSnapshotCreator.VrReconfiguration.class));
            }
        }
    }

    // 최초 사이클은 첫 매매 거래일 세션의 개장 시각까지 시작 전 — 금 12-25 시작, 12-26(미국 성탄 휴장)·주말을 지나 첫 개장은 월 12-28 23:30 KST
    @Test
    @DisplayName("최초 사이클: 휴장·주말을 지나 첫 개장 전이면 시작 전 경로, 첫 개장 뒤면 시작 후 경로")
    void reconfigure_firstCycleBeforeFirstOpenAcrossHoliday_staysBeforeStart() {
        stubHappyPathChain();
        LocalDate startDate = LocalDate.of(2026, 12, 25);
        currentCycle = aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(strategyVersionId)
                .startAmount(BigDecimal.valueOf(1000))
                .startDate(startDate)
                .build();
        when(strategyCyclePort.requireLatestByStrategyId(strategyId)).thenReturn(currentCycle);
        when(strategyCyclePort.findFirstByStrategyId(strategyId)).thenReturn(Optional.of(currentCycle));
        lenient().when(marketCalendarPort.findSession(any())).thenReturn(Optional.empty()); // 12-26·12-28 KST는 세션 없음
        lenient().when(marketCalendarPort.findSession(LocalDate.of(2026, 12, 29))).thenReturn(Optional.of(new MarketSessionTimes(
                Instant.parse("2026-12-28T14:30:00Z"), Instant.parse("2026-12-28T21:00:00Z"))));

        for (boolean before : new boolean[]{true, false}) {
            Instant now = before ? Instant.parse("2026-12-26T01:00:00Z")  // 토 10:00 KST — 옛 규칙은 시작 후
                    : Instant.parse("2026-12-28T14:31:00Z");             // 월 23:31 KST — 첫 개장 뒤
            VrReconfigureService service = new VrReconfigureService(strategyPort, accountPort, strategyCyclePort,
                    strategyVrDetailPort, strategyCycleVrPort, cyclePositionPort, cycleSnapshotCreator,
                    eventPublisher, marketCalendarPort, Clock.fixed(now, TimeZones.KST));

            service.reconfigure(strategyId, requesterId, reconfigureVr().bandWidth("20.00").build());

            if (before) {
                verify(cycleSnapshotCreator).reconfigureVrCycleBeforeStart(any(CycleSnapshotCreator.VrReconfiguration.class));
                verify(cycleSnapshotCreator, never()).issueVrVersion(any(CycleSnapshotCreator.VrReconfiguration.class));
            } else {
                verify(cycleSnapshotCreator).issueVrVersion(any(CycleSnapshotCreator.VrReconfiguration.class));
            }
        }
    }

    // --- 7) 램프 검증 실패 ---

    @Test
    @DisplayName("gMax < initialGradient → IllegalArgumentException, cycleSnapshotCreator 미호출")
    void reconfigure_invalidRamp_gMaxLessThanInitialGradient_throws() {
        stubHappyPathChain();
        ReconfigureVrCommand cmd = reconfigureVr().vrRamp(new VrRampInput(20, null, null, 15, null, null, null, null)).build();

        assertThatThrownBy(() -> service.reconfigure(strategyId, requesterId, cmd))
                .isInstanceOf(IllegalArgumentException.class);

        verify(cycleSnapshotCreator, never()).issueVrVersion(any(CycleSnapshotCreator.VrReconfiguration.class));
    }

    @Test
    @DisplayName("poolLimitFloor > initialPoolLimitRate → IllegalArgumentException, cycleSnapshotCreator 미호출")
    void reconfigure_invalidRamp_poolLimitFloorGreaterThanInitial_throws() {
        stubHappyPathChain();
        ReconfigureVrCommand cmd = reconfigureVr().vrRamp(new VrRampInput(null, null, null, null, new BigDecimal("0.60"), null, null, new BigDecimal("0.70"))).build();

        assertThatThrownBy(() -> service.reconfigure(strategyId, requesterId, cmd))
                .isInstanceOf(IllegalArgumentException.class);

        verify(cycleSnapshotCreator, never()).issueVrVersion(any(CycleSnapshotCreator.VrReconfiguration.class));
    }

    @Test
    @DisplayName("pStepWeeks=0 — poolLimitRate 램프 비활성화, poolLimitFloor=0도 하한 검증 없이 통과")
    void reconfigure_pStepWeeksZero_disablesRampAndSkipsFloorValidation() {
        stubHappyPathChain();
        ReconfigureVrCommand cmd = reconfigureVr().vrRamp(new VrRampInput(null, null, null, null, null, 0, 0, BigDecimal.ZERO)).build();

        service.reconfigure(strategyId, requesterId, cmd);

        CapturedCall captured = captureReconfigureCall();
        assertThat(captured.pStepWeeks()).isEqualTo(0);
        assertThat(captured.pGraceWeeks()).isEqualTo(0);
        assertThat(captured.poolLimitFloor()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("gStepWeeks=0 — gradient 램프 비활성화, gGraceWeeks=0·gMax=0을 검증 없이 통과")
    void reconfigure_gStepWeeksZero_disablesRampAndSkipsMaxValidation() {
        stubHappyPathChain();
        ReconfigureVrCommand cmd = reconfigureVr().vrRamp(new VrRampInput(null, 0, 0, 0, null, null, null, null)).build();

        service.reconfigure(strategyId, requesterId, cmd);

        CapturedCall captured = captureReconfigureCall();
        assertThat(captured.gStepWeeks()).isEqualTo(0);
        assertThat(captured.gGraceWeeks()).isEqualTo(0);
        assertThat(captured.gMax()).isEqualTo(0);
    }

    @Test
    @DisplayName("pStepWeeks=0이어도 poolLimitFloor > initialPoolLimitRate이면 IllegalArgumentException (DB CHECK 위반으로 새는 것 방지)")
    void reconfigure_pStepWeeksZero_poolLimitFloorExceedsInitial_stillThrows() {
        stubHappyPathChain();
        // currentDetail.initialPoolLimitRate() == 0.75 (상속) — poolLimitFloor=0.90은 이를 초과
        ReconfigureVrCommand cmd = reconfigureVr().vrRamp(new VrRampInput(null, null, null, null, null, 0, 0, new BigDecimal("0.90"))).build();

        assertThatThrownBy(() -> service.reconfigure(strategyId, requesterId, cmd))
                .isInstanceOf(IllegalArgumentException.class);

        verify(cycleSnapshotCreator, never()).issueVrVersion(any(CycleSnapshotCreator.VrReconfiguration.class));
    }

    // --- 검증 전용(validate) — reconfigure와 대칭, 주문 취소·저장·이벤트 없음 ---

    @Test
    @DisplayName("검증: 램프 위반(gMax < initialGradient)은 reconfigure와 같은 문장을 gMax에 귀속한다")
    void validate_rampInvalid_symmetric() {
        stubHappyPathChain();
        ReconfigureVrCommand cmd = reconfigureVr().vrRamp(new VrRampInput(30, null, null, 20, null, null, null, null)).build();
        Throwable thrown = catchThrowable(() -> service.reconfigure(strategyId, requesterId, cmd));
        assertThat(thrown).isInstanceOf(IllegalArgumentException.class);

        StrategyValidation validation = service.validate(strategyId, requesterId, cmd);

        assertThat(validation.fieldErrors()).containsExactly(new StrategyValidation.FieldError("gMax", thrown.getMessage()));
    }

    @Test
    @DisplayName("검증: 통과 입력은 상속 반영 램프 실효값을 주고 주문 취소·저장·이벤트가 없다")
    void validate_valid_returnsInheritedRampWithoutWrites() {
        stubHappyPathChain();

        StrategyValidation validation = service.validate(strategyId, requesterId, reconfigureVr().bandWidth("20.00").build());

        assertThat(validation.fieldErrors()).isEmpty();
        assertThat(validation.derived().bandWidth()).isEqualByComparingTo("20.00");
        assertThat(validation.derived().intervalWeeks()).isEqualTo(currentDetail.intervalWeeks());
        assertThat(validation.derived().ramp().gMax()).isEqualTo(currentDetail.gMax());
        assertThat(validation.derived().requiredWithdrawalAssets()).isNull(); // 거치식
        verifyNoInteractions(cycleSnapshotCreator, eventPublisher);
    }

    // --- 9) 연속 재설정·인출식 최소자산 ---

    @Test
    @DisplayName("상속 기준은 활성(최신) 버전 — 롤오버 전 두 번째 재설정이 앞선 변경값을 이어받는다")
    void reconfigure_inheritsFromActiveVersion_notCycleVersion() {
        stubHappyPathChain();
        StrategyVrDetail pending = new StrategyVrDetail(UUID.randomUUID(), 2, new BigDecimal("20.00"), 50,
                10, 52, 26, 15, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.50"));
        when(strategyVrDetailPort.findActiveByStrategyId(strategyId)).thenReturn(Optional.of(pending));

        service.reconfigure(strategyId, requesterId, reconfigureVr().recurringAmount(100).build());

        CapturedCall captured = captureReconfigureCall();
        assertThat(captured.bandWidth()).isEqualByComparingTo("20.00"); // 앞선 재설정값
        assertThat(captured.intervalWeeks()).isEqualTo(2);
        assertThat(captured.recurringAmount()).isEqualTo(100);
        verify(strategyVrDetailPort, never()).findByStrategyVersionId(any());
    }

    @Test
    @DisplayName("인출식으로 바꿀 때 현재 V + 예수금이 최소자산보다 작으면 거절")
    void reconfigure_toWithdrawalPlan_belowRequiredAssets_rejected() {
        stubHappyPathChain();
        // 필요 자산 = 100 × 100 × 4 / 4 = 10,000 > V 1,000 + 예수금 500

        assertThatThrownBy(() -> service.reconfigure(strategyId, requesterId, reconfigureVr().recurringAmount(-100).build()))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(cycleSnapshotCreator);
    }
}
