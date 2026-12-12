package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.domain.model.Strategy; import com.kista.tradingcore.trading.domain.model.*;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import com.kista.tradingcore.trading.application.port.output.*;
import com.kista.tradingcore.trading.domain.creation.*;
import com.kista.tradingcore.matching.domain.strategy.*;
import com.kista.tradingcore.support.TradingFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.domain.model.StrategyCycleSeedType;

// CyclePositionPersistor 단위 테스트:
// - VR holdings=0 → markEnded 미호출 + rollIfDue 호출
// - INFINITE holdings=0 기존 동작 무회귀
// - VR 포지션 저장 후 rollIfDue 항상 호출
@ExtendWith(MockitoExtension.class)
@DisplayName("CyclePositionPersistor 단위 테스트")
class CyclePositionPersistorTest {

    @Mock CyclePositionPort cyclePositionPort;
    @Mock CyclePositionInfiniteDetailPort cyclePositionInfiniteDetailPort;
    @Mock StrategyInfiniteDetailPort strategyInfiniteDetailPort;
    @Mock StrategyCyclePort strategyCyclePort;
    @Mock CycleRotationService cycleRotationService;
    @Mock VrCycleRolloverService vrCycleRolloverService;
    @Mock TradingBatchRunPort batchRunPort;

    CyclePositionPersistor persistor;

    static final UUID ACCOUNT_ID = UUID.randomUUID();
    static final UUID USER_ID = UUID.randomUUID();
    static final UUID STRATEGY_ID = UUID.randomUUID();
    static final UUID CYCLE_ID = UUID.randomUUID();
    static final UUID VERSION_ID = UUID.randomUUID();
    static final LocalDate TODAY = LocalDate.of(2026, 6, 29);
    static final BigDecimal PRICE = new BigDecimal("50.00");

    static final TradingAccount ACCOUNT = TradingFixtures.tradingAccount(ACCOUNT_ID, USER_ID);

    static final TradingUserProfile USER = TradingFixtures.tradingUserProfile(USER_ID);

    private StrategyCycle cycle(UUID strategyId) {
        return aStrategyCycle()
                .id(CYCLE_ID)
                .strategyId(strategyId)
                .strategyVersionId(VERSION_ID)
                .startAmount(new BigDecimal("1000.00"))
                .startDate(TODAY.minusWeeks(4))
                .createdAt(Instant.now())
                .build();
    }

    private Strategy vrStrategy() {
        return aStrategy()
                .id(STRATEGY_ID)
                .accountId(ACCOUNT_ID)
                .type(StrategyType.VR)
                .ticker(StrategyTicker.TQQQ)
                .cycleSeedType(StrategyCycleSeedType.MAINTAIN)
                .build();
    }

    private Strategy infiniteStrategy() {
        return aStrategy().id(STRATEGY_ID).accountId(ACCOUNT_ID).cycleSeedType(StrategyCycleSeedType.MAINTAIN).build();
    }

    @BeforeEach
    void setUp() {
        // CycleOrderStrategies 실제 객체 조립 — VrCycleOrderStrategy(capability: endsCycleOnLiquidation=false)
        VrStrategy vrStrategy = mock(VrStrategy.class);
        VrCycleOrderStrategy vrOrderStrategy = new VrCycleOrderStrategy(vrStrategy);
        InfiniteStrategy infStrategy = mock(InfiniteStrategy.class);
        ReverseInfiniteStrategy reverseStrategy = mock(ReverseInfiniteStrategy.class);
        InfiniteCycleOrderStrategy infiniteOrderStrategy = new InfiniteCycleOrderStrategy(infStrategy, reverseStrategy);
        CycleOrderStrategies cycleOrderStrategies = new CycleOrderStrategies(
                List.of(vrOrderStrategy, infiniteOrderStrategy));

        persistor = new CyclePositionPersistor(
                cyclePositionPort, cyclePositionInfiniteDetailPort, strategyInfiniteDetailPort,
                strategyCyclePort, cycleRotationService,
                cycleOrderStrategies, vrCycleRolloverService, batchRunPort,
                org.springframework.transaction.support.TransactionOperations.withoutTransaction());
    }

    // --- VR 전략 테스트 ---

    @Test
    @DisplayName("VR holdings=0 — markEnded 미호출, rollIfDue 호출")
    void vr_holdingsZero_noCycleEnd_rollIfDueCalled() {
        Strategy strategy = vrStrategy();
        StrategyCycle cycle = cycle(strategy.id());
        // 이전 포지션: holdings=5 (prevHadHoldings=true)
        CyclePosition prevPos = aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("1000.00"))
                .closingPrice(PRICE)
                .avgPrice(new BigDecimal("45.00"))
                .holdings(BigDecimal.valueOf(5))
                .createdAt(Instant.now())
                .build();
        when(cyclePositionPort.findLatestByCycleId(CYCLE_ID, 1)).thenReturn(List.of(prevPos));
        // 포지션 저장 stub
        CyclePosition savedPos = aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("1050.00"))
                .closingPrice(PRICE)
                .holdings(BigDecimal.valueOf(0))
                .createdAt(Instant.now())
                .build();
        when(cyclePositionPort.save(any())).thenReturn(savedPos);

        AccountBalance balance = new AccountBalance(0, null, new BigDecimal("1050.00"));
        BatchContext batchCtx = new BatchContext(strategy, cycle, ACCOUNT, USER);

        persistor.saveCyclePosition(TODAY, balance, batchCtx, PRICE, null);

        // VR은 holdings=0에도 사이클 종료 발동 안 됨
        verify(strategyCyclePort, never()).markEnded(any(), any(), any());
        verify(cycleRotationService, never()).rotate(any(), any(), any(), any(), any(), any());
        // rollIfDue는 항상 호출됨
        verify(vrCycleRolloverService).rollIfDue(batchCtx, balance, PRICE, TODAY);
    }

    @Test
    @DisplayName("VR holdings>0 — rollIfDue 호출, markEnded 미호출")
    void vr_holdingsPositive_rollIfDueCalled_noMarkEnded() {
        Strategy strategy = vrStrategy();
        StrategyCycle cycle = cycle(strategy.id());
        CyclePosition savedPos = aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("1000.00"))
                .closingPrice(PRICE)
                .avgPrice(new BigDecimal("45.00"))
                .holdings(BigDecimal.valueOf(10))
                .createdAt(Instant.now())
                .build();
        when(cyclePositionPort.findLatestByCycleId(CYCLE_ID, 1)).thenReturn(List.of(savedPos));
        when(cyclePositionPort.save(any())).thenReturn(savedPos);

        AccountBalance balance = new AccountBalance(10, new BigDecimal("45.00"), new BigDecimal("1000.00"));
        BatchContext batchCtx = new BatchContext(strategy, cycle, ACCOUNT, USER);

        persistor.saveCyclePosition(TODAY, balance, batchCtx, PRICE, null);

        verify(strategyCyclePort, never()).markEnded(any(), any(), any());
        verify(vrCycleRolloverService).rollIfDue(batchCtx, balance, PRICE, TODAY);
    }

    @Test
    @DisplayName("포지션 저장 직후 전략 키로 리포트 완료 마커 기록")
    void saveCyclePosition_marksStrategyReportedAfterPositionSaved() {
        Strategy strategy = vrStrategy();
        StrategyCycle cycle = cycle(strategy.id());
        CyclePosition savedPos = aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("1000.00"))
                .closingPrice(PRICE)
                .avgPrice(new BigDecimal("45.00"))
                .holdings(BigDecimal.valueOf(10))
                .createdAt(Instant.now())
                .build();
        when(cyclePositionPort.findLatestByCycleId(CYCLE_ID, 1)).thenReturn(List.of(savedPos));
        when(cyclePositionPort.save(any())).thenReturn(savedPos);
        AccountBalance balance = new AccountBalance(10, new BigDecimal("45.00"), new BigDecimal("1000.00"));
        BatchContext batchCtx = new BatchContext(strategy, cycle, ACCOUNT, USER);

        persistor.saveCyclePosition(TODAY, balance, batchCtx, PRICE, null);

        InOrder inOrder = inOrder(cyclePositionPort, batchRunPort);
        inOrder.verify(cyclePositionPort).save(any());
        inOrder.verify(batchRunPort).markReported(TODAY, STRATEGY_ID);
    }

    // --- INFINITE 전략 무회귀 테스트 ---

    @Test
    @DisplayName("INFINITE holdings=0 + prevHadHoldings=true — markEnded + rotate 호출 (기존 동작 무회귀)")
    void infinite_holdingsZero_prevHadHoldings_marksEndedAndRotates() {
        Strategy strategy = infiniteStrategy();
        StrategyCycle cycle = cycle(strategy.id());
        // 이전 포지션: holdings=5
        CyclePosition prevPos = aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("1000.00"))
                .closingPrice(PRICE)
                .avgPrice(new BigDecimal("45.00"))
                .holdings(BigDecimal.valueOf(5))
                .createdAt(Instant.now())
                .build();
        when(cyclePositionPort.findLatestByCycleId(CYCLE_ID, 1)).thenReturn(List.of(prevPos));
        // INFINITE 리버스모드 — empty 반환으로 기본값 사용
        when(cyclePositionInfiniteDetailPort.findLatestByCycleId(CYCLE_ID, 1)).thenReturn(List.of());
        when(strategyInfiniteDetailPort.findByStrategyVersionId(VERSION_ID))
                .thenReturn(java.util.Optional.empty());

        CyclePosition savedPos = aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("1050.00"))
                .closingPrice(PRICE)
                .holdings(BigDecimal.valueOf(0))
                .createdAt(Instant.now())
                .build();
        when(cyclePositionPort.save(any())).thenReturn(savedPos);

        AccountBalance balance = new AccountBalance(0, null, new BigDecimal("1050.00"));
        BatchContext batchCtx = new BatchContext(strategy, cycle, ACCOUNT, USER);

        persistor.saveCyclePosition(TODAY, balance, batchCtx, PRICE, null);

        // INFINITE: markEnded + rotate 호출
        verify(strategyCyclePort).markEnded(CYCLE_ID, balance.deposit(), TODAY);
        verify(cycleRotationService).rotate(strategy, cycle, ACCOUNT, USER, PRICE, null);
        // INFINITE가 아닌 VR이 아니므로 vrCycleRolloverService 미호출
        verifyNoInteractions(vrCycleRolloverService);
    }

    @Test
    @DisplayName("INFINITE holdings=0 + prevHadHoldings=false (0회차 매수 실패) — markEnded 미호출")
    void infinite_holdingsZero_noPrevHoldings_noMarkEnded() {
        Strategy strategy = infiniteStrategy();
        StrategyCycle cycle = cycle(strategy.id());
        // 이전 포지션 없음 (첫 실행 실패)
        when(cyclePositionPort.findLatestByCycleId(CYCLE_ID, 1)).thenReturn(List.of());
        when(cyclePositionInfiniteDetailPort.findLatestByCycleId(CYCLE_ID, 1)).thenReturn(List.of());
        when(strategyInfiniteDetailPort.findByStrategyVersionId(VERSION_ID))
                .thenReturn(java.util.Optional.empty());

        CyclePosition savedPos = aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("1000.00"))
                .closingPrice(PRICE)
                .holdings(BigDecimal.valueOf(0))
                .createdAt(Instant.now())
                .build();
        when(cyclePositionPort.save(any())).thenReturn(savedPos);

        AccountBalance balance = new AccountBalance(0, null, new BigDecimal("1000.00"));
        BatchContext batchCtx = new BatchContext(strategy, cycle, ACCOUNT, USER);

        persistor.saveCyclePosition(TODAY, balance, batchCtx, PRICE, null);

        verify(strategyCyclePort, never()).markEnded(any(), any(), any());
        verify(cycleRotationService, never()).rotate(any(), any(), any(), any(), any(), any());
        verifyNoInteractions(vrCycleRolloverService);
    }

    @Test
    @DisplayName("PAUSED INFINITE 청산 — markEnded만 기록, rotate·완료 이벤트 건너뜀")
    void paused_infinite_liquidation_marksEndedOnly() {
        Strategy strategy = infiniteStrategy().withStatus(StrategyStatus.PAUSED);
        StrategyCycle cycle = cycle(strategy.id());
        CyclePosition prevPos = aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("1000.00"))
                .closingPrice(PRICE)
                .avgPrice(new BigDecimal("45.00"))
                .holdings(BigDecimal.valueOf(5))
                .createdAt(Instant.now())
                .build();
        when(cyclePositionPort.findLatestByCycleId(CYCLE_ID, 1)).thenReturn(List.of(prevPos));
        when(cyclePositionInfiniteDetailPort.findLatestByCycleId(CYCLE_ID, 1)).thenReturn(List.of());
        when(strategyInfiniteDetailPort.findByStrategyVersionId(VERSION_ID)).thenReturn(java.util.Optional.empty());
        when(cyclePositionPort.save(any())).thenReturn(aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("1050.00"))
                .closingPrice(PRICE)
                .holdings(BigDecimal.valueOf(0))
                .createdAt(Instant.now())
                .build());
        AccountBalance balance = new AccountBalance(0, null, new BigDecimal("1050.00"));

        persistor.saveCyclePosition(TODAY, balance, new BatchContext(strategy, cycle, ACCOUNT, USER), PRICE, null);

        verify(cyclePositionPort).save(any());
        verify(batchRunPort).markReported(TODAY, STRATEGY_ID);
        verify(strategyCyclePort).markEnded(CYCLE_ID, balance.deposit(), TODAY);
        verify(cycleRotationService, never()).rotate(any(), any(), any(), any(), any(), any());
    }

    @Test
    @DisplayName("PAUSED VR — 포지션은 저장하되 rollIfDue 건너뜀")
    void paused_vr_skipsRollover() {
        Strategy strategy = vrStrategy().withStatus(StrategyStatus.PAUSED);
        StrategyCycle cycle = cycle(strategy.id());
        when(cyclePositionPort.findLatestByCycleId(CYCLE_ID, 1)).thenReturn(List.of());
        when(cyclePositionPort.save(any())).thenReturn(aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("1000.00"))
                .closingPrice(PRICE)
                .avgPrice(new BigDecimal("45.00"))
                .holdings(BigDecimal.valueOf(10))
                .createdAt(Instant.now())
                .build());
        AccountBalance balance = new AccountBalance(10, new BigDecimal("45.00"), new BigDecimal("1000.00"));

        persistor.saveCyclePosition(TODAY, balance, new BatchContext(strategy, cycle, ACCOUNT, USER), PRICE, null);

        verify(cyclePositionPort).save(any());
        verifyNoInteractions(vrCycleRolloverService);
    }
}
