package com.kista.tradingcore.trading.application.service;
import static com.kista.shared.support.FixedClockTestConfig.FIXED;
import static com.kista.tradingcore.support.StrategyCommands.*;
import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.anAccount;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import com.kista.tradingcore.trading.application.service.kind.StrategyKinds;
import com.kista.tradingcore.trading.application.service.kind.dca.DcaKind;
import com.kista.tradingcore.trading.application.service.kind.infinite.InfiniteKind;
import com.kista.tradingcore.trading.application.service.kind.privacy.PrivacyKind;
import com.kista.tradingcore.trading.application.service.kind.vr.VrKind;
import com.kista.tradingcore.privacy.domain.model.PrivacyCurrentBase;
import com.kista.tradingcore.support.StubBrokerApiException;

import com.kista.tradingcore.trading.application.service.support.UnassignedCashCalculator;
import com.kista.tradingcore.trading.application.service.support.StrategyHistoryQueryService;

import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.trading.domain.model.*;
import com.kista.tradingcore.matching.domain.model.*;
import com.kista.tradingcore.trading.application.event.StrategyCapitalChangedEvent;
import com.kista.tradingcore.trading.application.port.output.StrategyCreationPolicyPort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.application.port.output.*;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.application.port.output.MarginPort;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.tradingcore.support.TradingFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.InfiniteCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.PrivacyCycleOrderStrategy;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import com.kista.shared.kernel.StrategyDefaults;
import com.kista.shared.kernel.DcaSkipReason;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;

@ExtendWith(MockitoExtension.class)
@DisplayName("StrategyService 단위 테스트")
class StrategyServiceTest {

    @Mock StrategyPort strategyPort;
    @Mock StrategyVersionPort strategyVersionPort;
    @Mock StrategyInfiniteDetailPort strategyInfiniteDetailPort;
    @Mock StrategyVrDetailPort strategyVrDetailPort;       // VR 버전 상세 포트
    @Mock StrategyCycleVrPort strategyCycleVrPort;         // VR 사이클 상세 포트
    @Mock VrStrategyDetailService vrStrategyDetailService;      // trading 서비스 — buildSummary/findSummary는 포뮬러를 담고 있어 테스트에서 재구현하지 않고 직접 모킹
    @Mock StrategyCyclePort strategyCyclePort;
    @Mock CyclePositionPort cyclePositionPort;
    @Mock CyclePositionInfiniteDetailPort cyclePositionInfiniteDetailPort;
    @Mock AccountPort accountPort;
    @Mock TradingUserProfilePort tradingUserProfilePort;
    @Mock MarginPort marginPort;
    @Mock MarketDataClient marketData;                      // 전일종가 — 시드 수정의 최소 시드·미리보기
    @Mock StrategyCreationPolicyPort strategyCreationPolicyPort; // 신규 전략 생성 설정 조회
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock OrderPort orderPort;                                   // 전략별 주문 내역 조회
    @Mock PrivacyTradePort privacyTradePort; // 시드 미리보기 PRIVACY 기준표
    @Mock StrategyDcaDetailPort dcaDetailPort;                   // DCA 버전 설정 포트
    @Mock DcaExecutionPort dcaExecutionPort;                     // DCA 회차 이력 포트
    @Mock MarketCalendarPort marketCalendarPort;                 // DCA 다음 실행일 계산용 캘린더
    @Mock CycleCapitalEventPort cycleCapitalEventPort;           // 투자금 추가·인출 이력 존재 확인
    @Mock TradingBatchRunPort batchRunPort;                      // 보관 전 당일 마감 반영 여부
    @Mock OrderCancelService orderCancelService;                 // 일시중지·삭제 전 미체결 주문 정리

    private StrategyService strategyService;

    private static final UUID STRATEGY_ID = UUID.randomUUID();
    private static final UUID ACCOUNT_ID  = UUID.randomUUID();
    private static final UUID USER_ID     = UUID.randomUUID();
    private static final UUID STRATEGY_VERSION_ID = UUID.randomUUID();

    // ACTIVE 상태 전략 픽스처
    private static final Strategy ACTIVE_STRATEGY = aStrategy().id(STRATEGY_ID).accountId(ACCOUNT_ID).build();

    // PAUSED 상태 전략 픽스처
    private static final Strategy PAUSED_STRATEGY = aStrategy()
            .id(STRATEGY_ID)
            .accountId(ACCOUNT_ID)
            .status(StrategyStatus.PAUSED)
            .build();

    // ARCHIVED 상태 전략 픽스처
    private static final Strategy ARCHIVED_STRATEGY = aStrategy()
            .id(STRATEGY_ID)
            .accountId(ACCOUNT_ID)
            .status(StrategyStatus.ARCHIVED)
            .build();

    private static final UUID CYCLE_ID = UUID.randomUUID();

    // 현재 사이클 픽스처 (시작금액 1000)
    private static final StrategyCycle CYCLE = aStrategyCycle()
            .id(CYCLE_ID)
            .strategyId(STRATEGY_ID)
            .strategyVersionId(STRATEGY_VERSION_ID)
            .startAmount(new BigDecimal("1000"))
            .startDate(LocalDate.now(FIXED))
            .build();

    private final AccountBudgetLock budgetLock = new AccountBudgetLock(); // 시드 수정·배치 공용 계좌 락

    @BeforeEach
    void setUp() {
        lenient().when(strategyPort.archiveIfPaused(any())).thenReturn(true); // 보관 확정 기본 성공
        lenient().when(strategyPort.updateCycleRestartUnlessArchived(any(), any())).thenReturn(true); // 정책 조건부 갱신 기본 성공
        lenient().when(strategyPort.updateStatusUnlessArchived(any(), any())).thenReturn(true); // 조건부 상태 갱신 기본 성공(보관 경합 테스트에서 재스텁)
        DcaSummaryAssembler dcaSummaryAssembler = new DcaSummaryAssembler(marketCalendarPort);
        StrategyDetailAssembler detailAssembler = new StrategyDetailAssembler(
                strategyVersionPort, strategyInfiniteDetailPort, vrStrategyDetailService, strategyCyclePort,
                cyclePositionPort, cyclePositionInfiniteDetailPort, dcaDetailPort, dcaExecutionPort, dcaSummaryAssembler,
                mock(CycleCapitalEventPort.class),
                mock(com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort.class), FIXED);
        InfiniteMinSeedGuard minSeedGuard = new InfiniteMinSeedGuard(marketData,
                new CycleOrderStrategies(List.of(
                        new InfiniteCycleOrderStrategy(null, null))),
                strategyInfiniteDetailPort);
        var historyStrategies = new CycleOrderStrategies(List.of(
                new InfiniteCycleOrderStrategy(null, null),
                new PrivacyCycleOrderStrategy(null)));
        StrategyHistoryQueryService strategyHistoryQueryService = new StrategyHistoryQueryService(
                accountPort, strategyPort, cyclePositionPort, orderPort, historyStrategies,
                privacyTradePort, marketData,
                new UnassignedCashCalculator(strategyPort, strategyCyclePort, cyclePositionPort, marginPort), FIXED);
        StrategyKinds kinds = new StrategyKinds(List.of(
                new InfiniteKind(cyclePositionPort, cyclePositionInfiniteDetailPort, strategyInfiniteDetailPort,
                        orderPort, marketData, marketCalendarPort),
                new VrKind(strategyCycleVrPort, strategyVrDetailPort, orderPort, cyclePositionPort,
                        cycleCapitalEventPort, marketCalendarPort, strategyCyclePort, vrStrategyDetailService),
                new PrivacyKind(),
                new DcaKind(dcaDetailPort)));
        StrategyCreationService creationService = new StrategyCreationService(
                strategyPort,
                accountPort,
                tradingUserProfilePort,
                marketData,
                strategyCreationPolicyPort,
                kinds,
                new StrategyCreationPersister(strategyPort, strategyVersionPort, strategyCyclePort, cyclePositionPort, kinds),
                minSeedGuard,
                detailAssembler, strategyHistoryQueryService, marketCalendarPort, FIXED);
        strategyService = new StrategyService(
                strategyPort,
                strategyVersionPort,
                strategyCyclePort,
                cyclePositionPort,
                accountPort,
                creationService,
                detailAssembler,
                strategyHistoryQueryService,
                new CycleSnapshotCreator(
                        strategyCyclePort, cyclePositionPort, strategyCycleVrPort, strategyVersionPort, vrStrategyDetailService, FIXED),
                orderCancelService,
                eventPublisher,
                new StrategyStateWriter(strategyPort),
                orderPort, batchRunPort, minSeedGuard,
                new StrategyUpdateWriter(strategyPort, accountPort, strategyCyclePort, cyclePositionPort, cycleCapitalEventPort,
                        detailAssembler, eventPublisher, FIXED, batchRunPort, orderPort, marketCalendarPort,
                        new StrategyLedgerBudget(cyclePositionPort, orderPort, batchRunPort, null)),
                budgetLock,
                FIXED);
        lenient().when(orderCancelService.cancelOpenOrders(any(), any())).thenReturn(new CancelResult(0, 0));
        lenient().when(strategyCreationPolicyPort.find(StrategyType.INFINITE))
                .thenReturn(Optional.of(TradingFixtures.creationSettings(StrategyType.INFINITE)));
        lenient().when(strategyVersionPort.findActiveByStrategyId(any()))
                .thenAnswer(invocation -> Optional.of(new StrategyVersion(
                        STRATEGY_VERSION_ID, invocation.getArgument(0), 1, null)));
        lenient().when(strategyVersionPort.save(any()))
                .thenAnswer(invocation -> {
                    StrategyVersion version = invocation.getArgument(0);
                    return new StrategyVersion(
                            version.id() != null ? version.id() : STRATEGY_VERSION_ID,
                            version.strategyId(),
                            version.versionNo(),
                            version.createdAt());
                });
        lenient().when(strategyInfiniteDetailPort.findByStrategyVersionId(any()))
                .thenAnswer(invocation -> Optional.of(new StrategyInfiniteDetail(invocation.getArgument(0), 20)));
        // 등록 응답은 조회 경로(toDetail)로 조립된다 — 직전에 저장된 값을 조회 포트가 그대로 돌려주도록 맞춘다
        lenient().when(strategyCyclePort.findLatestByStrategyId(any()))
                .thenAnswer(invocation -> lastSaved(strategyCyclePort, StrategyCycle.class));
        lenient().when(cyclePositionPort.findLatestOneByStrategyId(any()))
                .thenAnswer(invocation -> lastSaved(cyclePositionPort, CyclePosition.class));
        lenient().when(cyclePositionPort.findFirstOne(any()))
                .thenAnswer(invocation -> lastSaved(cyclePositionPort, CyclePosition.class));
        lenient().when(strategyInfiniteDetailPort.findActiveByStrategyId(any()))
                .thenAnswer(invocation -> lastSaved(strategyInfiniteDetailPort, StrategyInfiniteDetail.class));
        // 순수 위임인 두 조회만 하위 포트 mock으로 잇는다 — buildSummary·findSummary(공식)는 테스트가 직접 stub한다
        lenient().when(vrStrategyDetailService.findVrDetailsByVersionIds(any()))
                .thenAnswer(invocation -> strategyVrDetailPort.findByStrategyVersionIds(invocation.getArgument(0)));
        lenient().when(vrStrategyDetailService.findCycleVrDetailsByCycleIds(any()))
                .thenAnswer(invocation -> strategyCycleVrPort.findByCycleIds(invocation.getArgument(0)));
    }

    // mock의 save(...)에 마지막으로 넘어간 type 인자 — 조회 포트 스텁이 "방금 저장된 값"을 돌려주는 용도
    private static <T> Optional<T> lastSaved(Object mock, Class<T> type) {
        return mockingDetails(mock).getInvocations().stream()
                .filter(i -> i.getMethod().getName().equals("save") && i.getArguments().length == 1 && type.isInstance(i.getArgument(0)))
                .reduce((first, second) -> second).map(i -> type.cast(i.getArgument(0)));
    }

    // 단건 조회는 findSummary, 목록 조회는 buildSummary로 조립하므로 함께 stub한다
    private void stubVrSummary(VrSummary summary) {
        lenient().when(vrStrategyDetailService.buildSummary(any(), any(), any(), any(), any(), any(), any())).thenReturn(summary);
        lenient().when(vrStrategyDetailService.findSummary(any(), any(), any(), any(), any(), any())).thenReturn(Optional.of(summary));
    }

    private Account ownerAccount() {
        return TradingFixtures.stockAccount(ACCOUNT_ID, USER_ID);
    }

    private TradingUserProfile activeUserProfile() {
        return TradingFixtures.tradingUserProfile(USER_ID);
    }

    @Test
    @DisplayName("pause() 호출 시 전략 상태가 PAUSED로 저장된다")
    void pause_saves_strategy_as_paused() {
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());

        strategyService.pause(STRATEGY_ID, USER_ID);

        verify(strategyPort).updateStatusUnlessArchived(STRATEGY_ID, StrategyStatus.PAUSED);
    }

    @Test
    @DisplayName("pause() 호출 시 PAUSED 기록 후 미체결 주문을 정리하고, 취소 실패가 있어도 일시중지는 유지된다")
    void pause_cancels_open_orders_and_pauses_even_when_cancel_fails() {
        Account account = ownerAccount();
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(account);
        when(orderCancelService.cancelOpenOrders(STRATEGY_ID, account)).thenReturn(new CancelResult(1, 1));

        strategyService.pause(STRATEGY_ID, USER_ID);

        // PAUSED를 먼저 기록해 이후 배치가 새 주문을 만들지 않게 한 뒤 취소한다
        var inOrder = inOrder(strategyPort, orderCancelService);
        inOrder.verify(strategyPort).updateStatusUnlessArchived(STRATEGY_ID, StrategyStatus.PAUSED);
        inOrder.verify(orderCancelService).cancelOpenOrders(STRATEGY_ID, account);
    }

    @Test
    @DisplayName("pause() 호출 시 이미 일시중지된 전략이면 주문을 건드리지 않고 409 StrategyStatusConflictException")
    void pause_already_paused_does_not_cancel_orders() {
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(PAUSED_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());

        assertThatThrownBy(() -> strategyService.pause(STRATEGY_ID, USER_ID))
                .isExactlyInstanceOf(StrategyStatusConflictException.class);

        verify(orderCancelService, never()).cancelOpenOrders(any(), any());
    }

    @Test
    @DisplayName("delete() 호출 시 PAUSED 기록·미체결 주문 정리 후 전략(루트)을 소프트 삭제한다")
    void delete_cancels_open_orders_then_soft_deletes() {
        Account account = ownerAccount();
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(account);

        strategyService.delete(STRATEGY_ID, USER_ID);

        var inOrder = inOrder(orderCancelService, strategyPort);
        inOrder.verify(strategyPort).updateStatusUnlessArchived(STRATEGY_ID, StrategyStatus.PAUSED);
        inOrder.verify(orderCancelService).cancelOpenOrders(STRATEGY_ID, account);
        inOrder.verify(strategyPort).delete(STRATEGY_ID);
        verify(eventPublisher).publishEvent(new StrategyCapitalChangedEvent(USER_ID)); // stats 캐시 무효화
    }

    @Test
    @DisplayName("delete() 호출 시 실패가 자격증명 오류뿐이면 삭제를 진행한다(재시도해도 풀리지 않음)")
    void delete_proceeds_when_only_credential_failures() {
        Account account = ownerAccount();
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(account);
        when(orderCancelService.cancelOpenOrders(STRATEGY_ID, account)).thenReturn(new CancelResult(0, 1, 1));

        strategyService.delete(STRATEGY_ID, USER_ID);

        verify(strategyPort).delete(STRATEGY_ID);
    }

    @Test
    @DisplayName("delete() 호출 시 증권사 취소에 실패한 주문이 있으면 삭제하지 않고 PAUSED로 남긴다")
    void delete_aborts_when_order_cancel_fails() {
        Account account = ownerAccount();
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(account);
        when(orderCancelService.cancelOpenOrders(STRATEGY_ID, account)).thenReturn(new CancelResult(0, 1));

        assertThatThrownBy(() -> strategyService.delete(STRATEGY_ID, USER_ID))
                .isInstanceOf(IllegalStateException.class);

        verify(strategyPort).updateStatusUnlessArchived(STRATEGY_ID, StrategyStatus.PAUSED);
        verify(strategyPort, never()).delete(any());
    }

    @Test
    void pause_keeps_archived_status() {
        when(strategyPort.updateStatusUnlessArchived(STRATEGY_ID, StrategyStatus.PAUSED)).thenReturn(false);

        assertThat(new StrategyStateWriter(strategyPort).pause(STRATEGY_ID)).isFalse();

        verify(strategyPort, never()).save(any());
    }

    private static final String ARCHIVED_MESSAGE = "종료된 전략은 변경할 수 없습니다.";

    @Test
    void pause_rejects_archived_strategy() {
        stubArchivable(ARCHIVED_STRATEGY);

        assertThatThrownBy(() -> strategyService.pause(STRATEGY_ID, USER_ID))
                .isInstanceOf(IllegalStateException.class).hasMessage(ARCHIVED_MESSAGE);

        verify(orderCancelService, never()).cancelOpenOrders(any(), any());
        verify(strategyPort, never()).save(any());
    }

    @Test
    void resume_rejects_archived_strategy() {
        stubArchivable(ARCHIVED_STRATEGY);

        assertThatThrownBy(() -> strategyService.resume(STRATEGY_ID, USER_ID))
                .isInstanceOf(IllegalStateException.class).hasMessage(ARCHIVED_MESSAGE);

        verify(strategyPort, never()).save(any());
    }

    @Test
    void update_rejects_archived_strategy() {
        stubArchivable(ARCHIVED_STRATEGY);

        assertThatThrownBy(() -> strategyService.update(STRATEGY_ID, USER_ID,
                new UpdateStrategyCommand(null, new BigDecimal("3000"))))
                .isInstanceOf(IllegalStateException.class).hasMessage(ARCHIVED_MESSAGE);

        verify(strategyPort, never()).save(any());
    }

    // --- 목록 보관 전략 제외 ---

    private void stubListing(Strategy active, Strategy archived) {
        Account account = ownerAccount();
        lenient().when(accountPort.findByUserId(USER_ID)).thenReturn(List.of(account));
        lenient().when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(account);
        lenient().when(strategyPort.findByAccountIds(List.of(ACCOUNT_ID))).thenReturn(Map.of(ACCOUNT_ID, List.of(active, archived)));
        lenient().when(strategyPort.findByAccountId(ACCOUNT_ID)).thenReturn(List.of(active, archived));
        lenient().when(strategyCyclePort.findLatestByStrategyIds(any())).thenReturn(Map.of());
    }

    private static Strategy archivedWithNewId() {
        return aStrategy().accountId(ACCOUNT_ID).status(StrategyStatus.ARCHIVED).ticker(StrategyTicker.TQQQ).build();
    }

    @Test
    void listByUserId_excludes_archived_by_default() {
        stubListing(ACTIVE_STRATEGY, archivedWithNewId());

        assertThat(strategyService.listByUserId(USER_ID, false)).extracting(d -> d.strategy().id())
                .containsExactly(STRATEGY_ID);
    }

    @Test
    void listByUserId_includes_archived_when_requested() {
        stubListing(ACTIVE_STRATEGY, archivedWithNewId());

        assertThat(strategyService.listByUserId(USER_ID, true)).hasSize(2);
    }

    @Test
    void listByAccountId_excludes_archived() {
        stubListing(ACTIVE_STRATEGY, archivedWithNewId());

        assertThat(strategyService.listByAccountId(ACCOUNT_ID, USER_ID)).extracting(d -> d.strategy().id())
                .containsExactly(STRATEGY_ID);
    }

    private void stubArchivable(Strategy strategy) {
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(strategy);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
    }

    private static CyclePosition positionWithHoldings(int holdings) {
        return aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("500"))
                .closingPrice(new BigDecimal("110"))
                .avgPrice(new BigDecimal("100"))
                .holdings(BigDecimal.valueOf(holdings))
                .build();
    }

    private static Order todayOrder(String externalOrderId, String leg) {
        return anOrder()
                .accountId(ACCOUNT_ID)
                .strategyCycleId(CYCLE_ID)
                .tradeDate(LocalDate.now(FIXED))
                .orderLeg(leg)
                .quantity(BigDecimal.ONE)
                .price(BigDecimal.TEN)
                .status(OrderStatus.PLACED)
                .externalOrderId(externalOrderId)
                .build();
    }

    @Test
    void archive_saves_strategy_as_archived() {
        stubArchivable(ACTIVE_STRATEGY);
        when(cyclePositionPort.findLatestOneByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(positionWithHoldings(0)));

        strategyService.archive(STRATEGY_ID, USER_ID);

        // pause 기록 → 미체결 정리 → archive 기록 순서
        var inOrder = inOrder(strategyPort, orderCancelService);
        inOrder.verify(strategyPort).updateStatusUnlessArchived(STRATEGY_ID, StrategyStatus.PAUSED);
        inOrder.verify(orderCancelService).cancelOpenOrders(eq(STRATEGY_ID), any());
        inOrder.verify(strategyPort).archiveIfPaused(STRATEGY_ID);
    }

    @Test
    void archive_rejects_when_status_changed_concurrently() {
        // 최종 기록 직전 재개 등으로 PAUSED가 아니면 조건부 갱신 0건 — ARCHIVED로 덮어쓰지 않고 거부
        stubArchivable(ACTIVE_STRATEGY);
        when(cyclePositionPort.findLatestOneByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(positionWithHoldings(0)));
        when(strategyPort.archiveIfPaused(STRATEGY_ID)).thenReturn(false);

        assertThatThrownBy(() -> strategyService.archive(STRATEGY_ID, USER_ID))
                .isInstanceOf(IllegalStateException.class).hasMessage("전략 상태가 바뀌어 종료하지 못했습니다. 다시 시도하시기 바랍니다.");
    }

    @Test
    void archive_rejects_when_holdings_nonzero() {
        stubArchivable(ACTIVE_STRATEGY);
        when(cyclePositionPort.findLatestOneByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(positionWithHoldings(3)));

        assertThatThrownBy(() -> strategyService.archive(STRATEGY_ID, USER_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("보유 수량을 모두 매도한 뒤 종료할 수 있습니다.");

        verify(orderCancelService, never()).cancelOpenOrders(any(), any());
    }

    @Test
    void archive_allows_when_no_position() {
        stubArchivable(ACTIVE_STRATEGY);
        when(cyclePositionPort.findLatestOneByStrategyId(STRATEGY_ID)).thenReturn(Optional.empty());

        strategyService.archive(STRATEGY_ID, USER_ID);

        verify(strategyPort).archiveIfPaused(STRATEGY_ID);
    }

    @Test
    void archive_rejects_when_today_orders_not_reported() {
        stubArchivable(PAUSED_STRATEGY);
        when(cyclePositionPort.findLatestOneByStrategyId(STRATEGY_ID)).thenReturn(Optional.empty());
        when(orderPort.findByStrategyId(STRATEGY_ID, LocalDate.now(FIXED), LocalDate.now(FIXED)))
                .thenReturn(List.of(todayOrder("ODNO1", "LOC_BUY")));
        when(batchRunPort.isReported(LocalDate.now(FIXED), STRATEGY_ID)).thenReturn(false);

        assertThatThrownBy(() -> strategyService.archive(STRATEGY_ID, USER_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("오늘 접수된 주문이 마감 반영된 뒤 종료할 수 있습니다.");

        verify(strategyPort, never()).save(any());
    }

    @Test
    void archive_rejects_when_next_trade_date_orders_not_reported() {
        LocalDate nextDate = LocalDate.of(2026, 1, 7);
        stubArchivable(PAUSED_STRATEGY);
        when(cyclePositionPort.findLatestOneByStrategyId(STRATEGY_ID)).thenReturn(Optional.empty());
        lenient().when(orderPort.findByStrategyId(STRATEGY_ID, LocalDate.now(FIXED), LocalDate.now(FIXED))).thenReturn(List.of()); // 오늘 날짜 주문 없음
        when(orderPort.findByStrategyId(STRATEGY_ID, nextDate, nextDate)).thenReturn(List.of(todayOrder("ODNO1", "LOC_BUY")));
        when(batchRunPort.isReported(nextDate, STRATEGY_ID)).thenReturn(false);

        assertThatThrownBy(() -> strategyService.archive(STRATEGY_ID, USER_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("오늘 접수된 주문이 마감 반영된 뒤 종료할 수 있습니다.");

        verify(strategyPort, never()).save(any());
    }

    @Test
    void archive_recheck_after_cancel_catches_order_placed_in_between() {
        LocalDate nextDate = LocalDate.of(2026, 1, 7);
        stubArchivable(PAUSED_STRATEGY);
        when(cyclePositionPort.findLatestOneByStrategyId(STRATEGY_ID)).thenReturn(Optional.empty());
        // 첫 점검(보관 전)엔 없고 취소 뒤 재점검에서 접수 주문이 보인다
        lenient().when(orderPort.findByStrategyId(STRATEGY_ID, LocalDate.now(FIXED), LocalDate.now(FIXED))).thenReturn(List.of()); // 오늘 날짜 주문 없음
        when(orderPort.findByStrategyId(STRATEGY_ID, nextDate, nextDate))
                .thenReturn(List.of()).thenReturn(List.of(todayOrder("ODNO1", "LOC_BUY")));
        when(batchRunPort.isReported(nextDate, STRATEGY_ID)).thenReturn(false);

        assertThatThrownBy(() -> strategyService.archive(STRATEGY_ID, USER_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("오늘 접수된 주문이 마감 반영된 뒤 종료할 수 있습니다.");

        verify(strategyPort, never()).archiveIfPaused(any());
    }

    @Test
    void archive_allows_when_today_orders_already_reported() {
        stubArchivable(PAUSED_STRATEGY);
        when(cyclePositionPort.findLatestOneByStrategyId(STRATEGY_ID)).thenReturn(Optional.empty());
        when(orderPort.findByStrategyId(STRATEGY_ID, LocalDate.now(FIXED), LocalDate.now(FIXED)))
                .thenReturn(List.of(todayOrder("ODNO1", "LOC_BUY")));
        when(batchRunPort.isReported(LocalDate.now(FIXED), STRATEGY_ID)).thenReturn(true);

        strategyService.archive(STRATEGY_ID, USER_ID);

        verify(strategyPort).archiveIfPaused(STRATEGY_ID);
    }

    @Test
    void archive_rejects_already_archived() {
        stubArchivable(ARCHIVED_STRATEGY);

        assertThatThrownBy(() -> strategyService.archive(STRATEGY_ID, USER_ID))
                .isExactlyInstanceOf(StrategyStatusConflictException.class)
                .hasMessage("이미 종료된 전략입니다.");
    }

    @Test
    void archive_aborts_when_cancel_fails() {
        Account account = ownerAccount();
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(account);
        when(cyclePositionPort.findLatestOneByStrategyId(STRATEGY_ID)).thenReturn(Optional.empty());
        when(orderCancelService.cancelOpenOrders(STRATEGY_ID, account)).thenReturn(new CancelResult(0, 1));

        assertThatThrownBy(() -> strategyService.archive(STRATEGY_ID, USER_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("증권사 주문 취소에 실패한 주문이 있어 종료할 수 없습니다. 잠시 후 다시 시도하시기 바랍니다.");

        verify(strategyPort, never()).archiveIfPaused(any());
    }

    @Test
    void archive_from_paused_succeeds() {
        stubArchivable(PAUSED_STRATEGY);
        when(cyclePositionPort.findLatestOneByStrategyId(STRATEGY_ID)).thenReturn(Optional.empty());

        strategyService.archive(STRATEGY_ID, USER_ID);

        verify(strategyPort).archiveIfPaused(STRATEGY_ID);
    }

    @Test
    void delete_archived_strategy_soft_deletes() {
        stubArchivable(ARCHIVED_STRATEGY);
        when(strategyPort.updateStatusUnlessArchived(STRATEGY_ID, StrategyStatus.PAUSED)).thenReturn(false); // 보관 행은 갱신 0건 — 삭제는 그래도 진행

        strategyService.delete(STRATEGY_ID, USER_ID);

        // ARCHIVED는 PAUSED로 되돌려 저장하지 않고 취소·소프트 삭제만 진행한다
        verify(strategyPort, never()).save(any());
        verify(orderCancelService).cancelOpenOrders(eq(STRATEGY_ID), any());
        verify(strategyPort).delete(STRATEGY_ID);
    }

    @Test
    @DisplayName("resume() 호출 시 전략 상태가 ACTIVE로 저장된다")
    void resume_saves_strategy_as_active() {
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(PAUSED_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());

        strategyService.resume(STRATEGY_ID, USER_ID);

        verify(strategyPort).updateStatusUnlessArchived(STRATEGY_ID, StrategyStatus.ACTIVE);
    }

    @Test
    @DisplayName("resume() 호출 시 이미 활성화된 전략이면 상태를 쓰지 않고 409 StrategyStatusConflictException")
    void resume_rejects_already_active() {
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());

        assertThatThrownBy(() -> strategyService.resume(STRATEGY_ID, USER_ID))
                .isExactlyInstanceOf(StrategyStatusConflictException.class)
                .hasMessage("이미 활성화된 전략입니다.");

        verify(strategyPort, never()).updateStatusUnlessArchived(any(), any());
    }

    @Test
    void resume_rejects_when_archived_concurrently() {
        // 읽은 뒤 보관이 커밋된 경합 — 조건부 갱신이 0건이면 거부(ARCHIVED 덮어쓰기 방지)
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(PAUSED_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyPort.updateStatusUnlessArchived(STRATEGY_ID, StrategyStatus.ACTIVE)).thenReturn(false);

        assertThatThrownBy(() -> strategyService.resume(STRATEGY_ID, USER_ID))
                .isInstanceOf(IllegalStateException.class).hasMessage(ARCHIVED_MESSAGE);
    }

    @Test
    void pause_rejects_when_archived_concurrently() {
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyPort.updateStatusUnlessArchived(STRATEGY_ID, StrategyStatus.PAUSED)).thenReturn(false);

        assertThatThrownBy(() -> strategyService.pause(STRATEGY_ID, USER_ID))
                .isInstanceOf(IllegalStateException.class).hasMessage(ARCHIVED_MESSAGE);

        verify(orderCancelService, never()).cancelOpenOrders(any(), any());
    }

    @Test
    @DisplayName("resume() 호출 시 최신 사이클이 종료됐으면(endDate 존재) endAmount를 시드로 새 사이클을 재오픈한다")
    void resume_reopens_ended_cycle_with_end_amount_as_seed() {
        StrategyCycle endedCycle = aStrategyCycle()
                .id(CYCLE_ID)
                .strategyId(STRATEGY_ID)
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("1000"))
                .endAmount(new BigDecimal("874.50"))
                .startDate(LocalDate.now(FIXED).minusDays(5))
                .endDate(LocalDate.now(FIXED))
                .build();
        CyclePosition lastPosition = CyclePosition.tradeSnapshot(CYCLE_ID,
                new AccountBalance(0, null, new BigDecimal("874.50")), new BigDecimal("103.20"));

        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(PAUSED_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyCyclePort.findLatestByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(endedCycle));
        when(cyclePositionPort.findLatestOneByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(lastPosition));
        when(strategyCyclePort.save(any(StrategyCycle.class)))
                .thenAnswer(invocation -> {
                    StrategyCycle c = invocation.getArgument(0);
                    return aStrategyCycle()
                            .strategyId(c.strategyId())
                            .strategyVersionId(c.strategyVersionId())
                            .startAmount(c.startAmount())
                            .endAmount(c.endAmount())
                            .startDate(c.startDate())
                            .endDate(c.endDate())
                            .build();
                });

        strategyService.resume(STRATEGY_ID, USER_ID);

        ArgumentCaptor<StrategyCycle> cycleCaptor = ArgumentCaptor.forClass(StrategyCycle.class);
        verify(strategyCyclePort).save(cycleCaptor.capture());
        assertThat(cycleCaptor.getValue().startAmount()).isEqualByComparingTo("874.50");
        verify(cyclePositionPort).save(argThat(p ->
                p.deposit().compareTo(new BigDecimal("874.50")) == 0 && p.holdings().signum() == 0));
        verify(strategyPort).updateStatusUnlessArchived(STRATEGY_ID, StrategyStatus.ACTIVE);
        verify(eventPublisher).publishEvent(new StrategyCapitalChangedEvent(USER_ID)); // 새 사이클 생성 → stats 캐시 무효화
    }

    @ParameterizedTest
    @CsvSource({
            "true, 0, 1200, 1000",      // 재투자 0% 수익 후 — 시작 시드로 복귀
            "true, 0, 874.50, 874.50",  // 손실 후 — 남은 원장
            "true, 50, 1200, 1100",     // 재투자 50% — 수익 200의 절반
            "true, 50, 874.50, 874.50", // 손실은 비율과 무관하게 전부 반영
            "true, 100, 1200, 1200",
            "false, 100, 1200, 1200",   // 자동 시작 꺼짐(재개는 사용자 요청) — 비율 100
            "false, 0, 1200, 1000"      // 자동 시작 꺼짐이어도 재개 시드는 비율을 따른다
    })
    @DisplayName("resume() — 종료 사이클 재오픈 시드는 재투자 비율을 따른다(시작 시드 + 수익 × 비율, 손실은 종료 원장)")
    void resume_reopen_seed_follows_reinvest_percent(boolean autoStart, int reinvestPercent, String endAmount, String expectedSeed) {
        stubEndedCycleResume(endAmount, "60.00");
        when(strategyPort.findByIdOrThrow(STRATEGY_ID))
                .thenReturn(PAUSED_STRATEGY.withCycleRestart(new CycleRestartPolicy(autoStart, reinvestPercent)));
        when(strategyCyclePort.save(any(StrategyCycle.class))).thenAnswer(i -> i.getArgument(0));

        strategyService.resume(STRATEGY_ID, USER_ID);

        ArgumentCaptor<StrategyCycle> cycleCaptor = ArgumentCaptor.forClass(StrategyCycle.class);
        verify(strategyCyclePort).save(cycleCaptor.capture());
        assertThat(cycleCaptor.getValue().startAmount()).isEqualByComparingTo(expectedSeed);
    }

    @Test
    @DisplayName("resume() — 재투자 0%인데 인출로 시작 금액이 0이 된 종료 사이클은 종료 원장 전액으로 재오픈한다")
    void resume_maintain_zeroStartAmount_reopensWithWholeLedger() {
        stubEndedCycleResume("0.00", "1200", "60.00");
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(PAUSED_STRATEGY.withCycleRestart(TradingFixtures.REINVEST_NONE));
        when(strategyCyclePort.save(any(StrategyCycle.class))).thenAnswer(i -> i.getArgument(0));

        strategyService.resume(STRATEGY_ID, USER_ID);

        ArgumentCaptor<StrategyCycle> cycleCaptor = ArgumentCaptor.forClass(StrategyCycle.class);
        verify(strategyCyclePort).save(cycleCaptor.capture());
        assertThat(cycleCaptor.getValue().startAmount()).isEqualByComparingTo("1200");
    }

    @Test
    @DisplayName("resume() — 재투자 0%는 1주 미만 판정도 재오픈 시드(min) 기준이다")
    void resume_maintain_rejects_when_reopen_seed_below_one_share() {
        stubEndedCycleResume("1200", "1100.00"); // 시작 시드 1000 < 1주 1100 ≤ 종료 원장 1200
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(PAUSED_STRATEGY.withCycleRestart(TradingFixtures.REINVEST_NONE));

        assertThatThrownBy(() -> strategyService.resume(STRATEGY_ID, USER_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageStartingWith("남은 원장($1,000.00)이 1주 가격($1,100.00)보다 작아");
        verify(strategyCyclePort, never()).save(any());
        verify(strategyPort, never()).save(any());
    }

    private void stubEndedCycleResume(String endAmount, String closingPrice) {
        stubEndedCycleResume("1000", endAmount, closingPrice);
    }

    private void stubEndedCycleResume(String startAmount, String endAmount, String closingPrice) {
        StrategyCycle endedCycle = aStrategyCycle()
                .id(CYCLE_ID)
                .strategyId(STRATEGY_ID)
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal(startAmount))
                .endAmount(new BigDecimal(endAmount))
                .startDate(LocalDate.now(FIXED).minusDays(5))
                .endDate(LocalDate.now(FIXED))
                .build();
        CyclePosition lastPosition = CyclePosition.tradeSnapshot(CYCLE_ID,
                new AccountBalance(0, null, new BigDecimal(endAmount)),
                closingPrice == null ? null : new BigDecimal(closingPrice));
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(PAUSED_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyCyclePort.findLatestByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(endedCycle));
        when(cyclePositionPort.findLatestOneByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(lastPosition));
    }

    @Test
    @DisplayName("resume() — 종료 사이클 최종 금액이 1주 가격 미만이면 재개를 거부한다")
    void resume_rejects_when_end_amount_below_one_share() {
        stubEndedCycleResume("12.34", "60.00");

        assertThatThrownBy(() -> strategyService.resume(STRATEGY_ID, USER_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("남은 원장($12.34)이 1주 가격($60.00)보다 작아 재개할 수 없습니다. 전략을 삭제한 뒤 충분한 투자금으로 다시 등록해야 합니다.");
        verify(strategyCyclePort, never()).save(any());
        verify(cyclePositionPort, never()).save(any());
        verify(strategyPort, never()).save(any());
    }

    @Test
    @DisplayName("resume() — 종가 정보가 없으면 기존대로 재오픈하고 ACTIVE로 저장한다")
    void resume_reopens_when_closing_price_missing() {
        stubEndedCycleResume("12.34", null);
        when(strategyCyclePort.save(any(StrategyCycle.class))).thenAnswer(i -> i.getArgument(0));

        strategyService.resume(STRATEGY_ID, USER_ID);

        verify(strategyCyclePort).save(any(StrategyCycle.class));
        verify(strategyPort).updateStatusUnlessArchived(STRATEGY_ID, StrategyStatus.ACTIVE);
    }

    @Test
    @DisplayName("resume() 호출 시 최신 사이클이 아직 진행 중이면(endDate 없음) 사이클을 재오픈하지 않는다")
    void resume_does_not_reopen_cycle_when_still_open() {
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(PAUSED_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyCyclePort.findLatestByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(CYCLE)); // endDate=null

        strategyService.resume(STRATEGY_ID, USER_ID);

        verify(strategyCyclePort, never()).save(any());
        verify(cyclePositionPort, never()).save(any());
        verify(strategyPort).updateStatusUnlessArchived(STRATEGY_ID, StrategyStatus.ACTIVE);
    }

    @Test
    @DisplayName("pause() 호출 시 소유자가 아니면 SecurityException이 발생한다 (→ 403)")
    void pause_by_non_owner_throws_security_exception() {
        UUID otherUserId = UUID.randomUUID();
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, otherUserId))
                .thenThrow(new SecurityException("소유자가 아닙니다"));

        assertThatThrownBy(() -> strategyService.pause(STRATEGY_ID, otherUserId))
                .isInstanceOf(SecurityException.class);

        verify(strategyPort, never()).save(any());
    }

    @Test
    @DisplayName("resume() 호출 시 소유자가 아니면 SecurityException이 발생한다 (→ 403)")
    void resume_by_non_owner_throws_security_exception() {
        UUID otherUserId = UUID.randomUUID();
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(PAUSED_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, otherUserId))
                .thenThrow(new SecurityException("소유자가 아닙니다"));

        assertThatThrownBy(() -> strategyService.resume(STRATEGY_ID, otherUserId))
                .isInstanceOf(SecurityException.class);

        verify(strategyPort, never()).save(any());
    }

    @Test
    @DisplayName("pause() 호출 시 비소유자가 이미 일시중지된 전략을 요청해도 소유권 오류가 상태 오류보다 먼저 발생한다 (→ 403, 400 아님)")
    void pause_by_non_owner_on_already_paused_strategy_throws_security_exception_not_state_exception() {
        UUID otherUserId = UUID.randomUUID();
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(PAUSED_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, otherUserId))
                .thenThrow(new SecurityException("소유자가 아닙니다"));

        assertThatThrownBy(() -> strategyService.pause(STRATEGY_ID, otherUserId))
                .isInstanceOf(SecurityException.class)
                .isNotInstanceOf(IllegalStateException.class);

        verify(strategyPort, never()).save(any());
    }

    @Test
    @DisplayName("resume() 호출 시 비소유자가 이미 활성화된 전략을 요청해도 소유권 오류가 상태 오류보다 먼저 발생한다 (→ 403, 400 아님)")
    void resume_by_non_owner_on_already_active_strategy_throws_security_exception_not_state_exception() {
        UUID otherUserId = UUID.randomUUID();
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, otherUserId))
                .thenThrow(new SecurityException("소유자가 아닙니다"));

        assertThatThrownBy(() -> strategyService.resume(STRATEGY_ID, otherUserId))
                .isInstanceOf(SecurityException.class)
                .isNotInstanceOf(IllegalStateException.class);

        verify(strategyPort, never()).save(any());
    }

    @Test
    @DisplayName("update() 호출 시 newSeed가 null이면 재시작 정책만 변경되고 시드는 변경되지 않는다")
    void update_without_newSeed_only_changes_cycleRestart() {
        Strategy reinvestNone = ACTIVE_STRATEGY.withCycleRestart(TradingFixtures.REINVEST_NONE);
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyPort.updateCycleRestartUnlessArchived(STRATEGY_ID, TradingFixtures.REINVEST_NONE)).thenReturn(true);
        when(strategyCyclePort.findLatestByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(CYCLE));

        StrategyDetail result = strategyService.update(STRATEGY_ID, USER_ID,
                new UpdateStrategyCommand(new CycleRestartInput(true, 0), null));

        assertThat(result.strategy().cycleRestart()).isEqualTo(TradingFixtures.REINVEST_NONE);
        assertThat(result.initialDeposit()).isEqualTo(new BigDecimal("1000.00"));
        // 전체 save가 아니라 정책 컬럼만 조건부 갱신한다(오래된 스냅샷이 status를 덮지 않게)
        verify(strategyPort, never()).save(any());
        verify(strategyCyclePort, never()).updateStartAmount(any(), any());
        verify(cyclePositionPort, never()).updateBalance(any(), any());
        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("update() 자동 시작 끔 + 재투자 0%를 그대로 저장한다(재개 시드에 쓰인다)")
    void update_autoStartOffWithZeroPercent_savesBoth() {
        CycleRestartPolicy expected = new CycleRestartPolicy(false, 0);
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY.withCycleRestart(CycleRestartPolicy.REINVEST_ALL));
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyPort.updateCycleRestartUnlessArchived(STRATEGY_ID, expected)).thenReturn(true);
        when(strategyCyclePort.findLatestByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(CYCLE));

        StrategyDetail result = strategyService.update(STRATEGY_ID, USER_ID,
                new UpdateStrategyCommand(new CycleRestartInput(false, 0), null));

        assertThat(result.strategy().cycleRestart()).isEqualTo(expected);
        verify(strategyPort).updateCycleRestartUnlessArchived(STRATEGY_ID, expected);
    }

    @Test
    @DisplayName("update() 비율만 보내면 자동 시작 값은 그대로 두고 비율만 바꾼다")
    void update_percentOnly_keepsAutoStart() {
        Strategy current = ACTIVE_STRATEGY.withCycleRestart(CycleRestartPolicy.REINVEST_ALL);
        CycleRestartPolicy expected = new CycleRestartPolicy(true, 50);
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(current);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyPort.updateCycleRestartUnlessArchived(STRATEGY_ID, expected)).thenReturn(true);
        when(strategyCyclePort.findLatestByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(CYCLE));

        StrategyDetail result = strategyService.update(STRATEGY_ID, USER_ID,
                new UpdateStrategyCommand(new CycleRestartInput(null, 50), null));

        assertThat(result.strategy().cycleRestart()).isEqualTo(expected);
    }

    @Test
    @DisplayName("update() 재투자 비율이 0~100 밖이면 cycleReinvestPercent 필드 오류로 거절하고 쓰지 않는다")
    void update_percentOutOfRange_rejectsOnField() {
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());

        assertThatThrownBy(() -> strategyService.update(STRATEGY_ID, USER_ID,
                new UpdateStrategyCommand(new CycleRestartInput(true, 101), null)))
                .isInstanceOfSatisfying(FieldRejectedException.class,
                        e -> assertThat(e.field()).isEqualTo("cycleReinvestPercent"));
        verify(strategyPort, never()).updateCycleRestartUnlessArchived(any(), any());
    }

    @Test
    @DisplayName("update() 사전 검사 뒤 동시에 보관되면(조건부 갱신 0건) 변경 불가 예외를 던진다")
    void update_concurrentlyArchived_throws() {
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyPort.updateCycleRestartUnlessArchived(STRATEGY_ID, TradingFixtures.REINVEST_NONE)).thenReturn(false);

        assertThatThrownBy(() -> strategyService.update(STRATEGY_ID, USER_ID,
                new UpdateStrategyCommand(new CycleRestartInput(true, 0), null)))
                .isInstanceOf(IllegalStateException.class);

        verify(strategyPort, never()).save(any());
    }

    @Test
    @DisplayName("update() holdings가 있으면 시드 수정을 거절한다")
    void update_seed_with_holdings_throws() {
        CyclePosition latest = aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("500"))
                .closingPrice(new BigDecimal("110"))
                .avgPrice(new BigDecimal("100"))
                .holdings(BigDecimal.valueOf(10))
                .build();

        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyCyclePort.requireLatestByStrategyId(STRATEGY_ID)).thenReturn(CYCLE);
        when(cyclePositionPort.findLatestOne(CYCLE_ID)).thenReturn(Optional.of(latest));

        assertThatThrownBy(() -> strategyService.update(STRATEGY_ID, USER_ID,
                new UpdateStrategyCommand(null, new BigDecimal("5000"))))
                .isInstanceOf(IllegalArgumentException.class);

        verify(strategyCyclePort, never()).updateStartAmount(any(), any());
        verify(cyclePositionPort, never()).updateBalance(any(), any());
    }

    // 시드 수정 공통 스텁 — holdings 0·예수금 1000 최신 포지션
    private CyclePosition stubSeedUpdate(StrategyCycle cycle) {
        CyclePosition latest = aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("1000"))
                .closingPrice(new BigDecimal("110"))
                .holdings(BigDecimal.ZERO)
                .build();
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        lenient().when(strategyCyclePort.requireLatestByStrategyId(STRATEGY_ID)).thenReturn(cycle);
        lenient().when(cyclePositionPort.findLatestOne(CYCLE_ID)).thenReturn(Optional.of(latest));
        return latest;
    }

    @Test
    @DisplayName("update() 시드 수정은 openAmount를 건드리지 않고 최신 행 예수금을 바꾸며 차액을 RESET 이력으로 남긴다")
    void update_seed_change_recordsResetEvent() {
        CyclePosition latest = stubSeedUpdate(CYCLE);

        strategyService.update(STRATEGY_ID, USER_ID, new UpdateStrategyCommand(null, new BigDecimal("3000")));

        verify(strategyCyclePort).lockForUpdate(CYCLE_ID);
        verify(strategyCyclePort).updateStartAmount(CYCLE_ID, new BigDecimal("3000"));
        verify(cyclePositionPort).updateBalance(latest.id(), latest.toBalance().withDeposit(new BigDecimal("3000")));
        ArgumentCaptor<CycleCapitalEvent> event = ArgumentCaptor.forClass(CycleCapitalEvent.class);
        verify(cycleCapitalEventPort).save(event.capture());
        assertThat(event.getValue().kind()).isEqualTo(CycleCapitalEvent.Kind.RESET);
        assertThat(event.getValue().cyclePositionId()).isEqualTo(latest.id());
        assertThat(event.getValue().strategyCycleId()).isEqualTo(CYCLE_ID);
        assertThat(event.getValue().depositDelta()).isEqualByComparingTo("2000");
        assertThat(event.getValue().holdingsDelta()).isEqualByComparingTo("0");
        assertThat(event.getValue().principalDelta()).isEqualByComparingTo("2000");
        verify(eventPublisher).publishEvent(new StrategyCapitalChangedEvent(USER_ID));
    }

    @Test
    @DisplayName("update() 예수금을 체결 전 매수 주문 금액보다 적게 줄이면 거절하고, 같으면 허용한다")
    void update_seed_belowCommittedBuys_rejected() {
        stubSeedUpdate(CYCLE);
        Order buy = anOrder().accountId(ACCOUNT_ID).strategyCycleId(CYCLE_ID).direction(OrderDirection.BUY)
                .quantity(BigDecimal.valueOf(3)).price(new BigDecimal("200.00")).build();
        LocalDate today = LocalDate.now(FIXED);
        when(orderPort.findPlannedOrPlacedByCycleAndDate(eq(CYCLE_ID), any()))
                .thenAnswer(i -> today.equals(i.getArgument(1)) ? List.of(buy) : List.of());

        assertThatThrownBy(() -> strategyService.update(STRATEGY_ID, USER_ID, new UpdateStrategyCommand(null, new BigDecimal("599.99"))))
                .isInstanceOf(FieldRejectedException.class).hasMessageContaining("$600.00");
        verify(cyclePositionPort, never()).updateBalance(any(), any());

        strategyService.update(STRATEGY_ID, USER_ID, new UpdateStrategyCommand(null, new BigDecimal("600.00")));
        verify(strategyCyclePort).updateStartAmount(CYCLE_ID, new BigDecimal("600.00"));
    }

    @Test
    @DisplayName("update() 예수금 증액은 체결 전 매수 주문 금액보다 적어도 허용한다")
    void update_seed_increase_notCheckedAgainstCommittedBuys() {
        stubSeedUpdate(CYCLE); // 예수금 1000
        Order buy = anOrder().accountId(ACCOUNT_ID).strategyCycleId(CYCLE_ID).direction(OrderDirection.BUY)
                .quantity(BigDecimal.valueOf(6)).price(new BigDecimal("200.00")).build(); // 약정 1200
        lenient().when(orderPort.findPlannedOrPlacedByCycleAndDate(eq(CYCLE_ID), any())).thenReturn(List.of(buy));

        strategyService.update(STRATEGY_ID, USER_ID, new UpdateStrategyCommand(null, new BigDecimal("1100")));

        verify(strategyCyclePort).updateStartAmount(CYCLE_ID, new BigDecimal("1100"));
    }

    @Test
    @DisplayName("update() 시드 수정은 배치가 같은 계좌의 원장 판정~주문 저장 락을 쥔 동안 기다린다")
    void update_seed_waitsForAccountBudgetLock() throws Exception {
        stubSeedUpdate(CYCLE);
        Thread request = Thread.ofVirtual().unstarted(() ->
                strategyService.update(STRATEGY_ID, USER_ID, new UpdateStrategyCommand(null, new BigDecimal("500"))));

        budgetLock.call(ACCOUNT_ID, () -> {
            request.start();
            request.join(java.time.Duration.ofMillis(300));
            verify(cyclePositionPort, never()).updateBalance(any(), any());
            return null;
        });
        request.join(java.time.Duration.ofSeconds(5));

        verify(strategyCyclePort).updateStartAmount(CYCLE_ID, new BigDecimal("500"));
    }

    @Test
    @DisplayName("update() 투자금 추가·인출 이력이 있어도 시드 수정이 허용된다(RESET 이력으로 원금 유지)")
    void update_seed_allowedWithPriorCapitalHistory() {
        stubSeedUpdate(CYCLE);

        strategyService.update(STRATEGY_ID, USER_ID, new UpdateStrategyCommand(null, new BigDecimal("500")));

        verify(strategyCyclePort).updateStartAmount(CYCLE_ID, new BigDecimal("500"));
        ArgumentCaptor<CycleCapitalEvent> event = ArgumentCaptor.forClass(CycleCapitalEvent.class);
        verify(cycleCapitalEventPort).save(event.capture());
        assertThat(event.getValue().principalDelta()).isEqualByComparingTo("-500");
    }

    @Test
    @DisplayName("update() 종료된 사이클의 시드 수정은 거절하고 아무것도 쓰지 않는다")
    void update_seed_endedCycle_rejected() {
        StrategyCycle ended = aStrategyCycle()
                .id(CYCLE_ID)
                .strategyId(STRATEGY_ID)
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("1000"))
                .endAmount(new BigDecimal("1100"))
                .startDate(LocalDate.now(FIXED))
                .endDate(LocalDate.now(FIXED))
                .build();
        stubSeedUpdate(ended);

        assertThatThrownBy(() -> strategyService.update(STRATEGY_ID, USER_ID,
                new UpdateStrategyCommand(null, new BigDecimal("3000"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("종료된 사이클은 예수금을 수정할 수 없습니다. 재개한 뒤 수정해야 합니다.");

        verify(strategyCyclePort, never()).updateStartAmount(any(), any());
        verify(cyclePositionPort, never()).updateBalance(any(), any());
        verify(cycleCapitalEventPort, never()).save(any());
    }

    @Test
    @DisplayName("update() 마감 리포트 창에는 시드 수정을 거절한다")
    void update_seed_reportWindow_rejected() {
        stubSeedUpdate(CYCLE);
        LocalDate today = LocalDate.now(FIXED);
        when(orderPort.findByStrategyId(STRATEGY_ID, today, today)).thenReturn(List.of(todayOrder("ODNO1", "LOC_BUY")));
        when(batchRunPort.isReported(today, STRATEGY_ID)).thenReturn(false);

        assertThatThrownBy(() -> strategyService.update(STRATEGY_ID, USER_ID,
                new UpdateStrategyCommand(null, new BigDecimal("3000"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("마감 리포트가 끝나기 전에는 예수금을 수정할 수 없습니다.");

        verify(strategyCyclePort, never()).updateStartAmount(any(), any());
        verify(cycleCapitalEventPort, never()).save(any());
    }

    @Test
    @DisplayName("update() 시드가 현재 예수금과 같으면 이력을 남기지 않는다")
    void update_seed_same_noEvent() {
        stubSeedUpdate(CYCLE);

        strategyService.update(STRATEGY_ID, USER_ID, new UpdateStrategyCommand(null, new BigDecimal("1000")));

        verify(cycleCapitalEventPort, never()).save(any());
    }

    @Test
    @DisplayName("update() 시드가 0 이하이면 IllegalArgumentException 발생")
    void update_seed_zero_or_negative_throws() {
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());

        assertThatThrownBy(() -> strategyService.update(STRATEGY_ID, USER_ID,
                new UpdateStrategyCommand(null, BigDecimal.ZERO)))
                .isInstanceOf(IllegalArgumentException.class);

        verify(strategyCyclePort, never()).updateStartAmount(any(), any());
        verify(cyclePositionPort, never()).save(any());
    }

    @Test
    @DisplayName("update() VR 시드 수정은 저장 전에 거절하고 VR 재설정을 안내한다")
    void update_vrSeed_throwsBeforePersistenceMutation() {
        Strategy vrStrategy = aStrategy()
                .id(STRATEGY_ID)
                .accountId(ACCOUNT_ID)
                .type(StrategyType.VR)
                .ticker(StrategyTicker.TQQQ)
                .build();
        CyclePosition opening = aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("1000.00"))
                .holdings(BigDecimal.valueOf(0))
                .build();
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(vrStrategy);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        lenient().when(strategyCyclePort.findLatestByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(CYCLE));
        lenient().when(cyclePositionPort.findLatestOneByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(opening));

        assertThatThrownBy(() -> strategyService.update(
                STRATEGY_ID, USER_ID, new UpdateStrategyCommand(null, new BigDecimal("3000.00"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("VR 재설정");

        verify(strategyPort, never()).save(any());
        verify(strategyCyclePort, never()).updateStartAmount(any(), any());
        verify(cyclePositionPort, never()).updateBalance(any(), any());
    }

    @Test
    @DisplayName("update() VR의 자동 시작을 켜면 저장 전에 거절한다")
    void update_vrCycleAutoStart_throws() {
        Strategy vrStrategy = aStrategy()
                .id(STRATEGY_ID)
                .accountId(ACCOUNT_ID)
                .type(StrategyType.VR)
                .ticker(StrategyTicker.TQQQ)
                .build();
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(vrStrategy);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());

        assertThatThrownBy(() -> strategyService.update(
                STRATEGY_ID, USER_ID, new UpdateStrategyCommand(new CycleRestartInput(true, 0), null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("사이클 재시작 정책");

        verify(strategyPort, never()).save(any());
    }

    @Test
    @DisplayName("update() DCA의 자동 시작을 켜면 저장 전에 거절한다")
    void update_dcaCycleAutoStart_throws() {
        Strategy dcaStrategy = aStrategy()
                .id(STRATEGY_ID)
                .accountId(ACCOUNT_ID)
                .type(StrategyType.DCA)
                .ticker(StrategyTicker.UPRO)
                .build();
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(dcaStrategy);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());

        assertThatThrownBy(() -> strategyService.update(
                STRATEGY_ID, USER_ID, new UpdateStrategyCommand(new CycleRestartInput(true, 100), null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("사이클 재시작 정책");

        verify(strategyPort, never()).save(any());
    }

    @Test
    @DisplayName("update() DCA에 newSeed를 주면 일반 수정으로 예수금을 바꿀 수 없다고 거절한다")
    void update_dcaNewSeed_throws() {
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(aStrategy()
                .id(STRATEGY_ID)
                .accountId(ACCOUNT_ID)
                .type(StrategyType.DCA)
                .ticker(StrategyTicker.UPRO)
                .build());
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());

        assertThatThrownBy(() -> strategyService.update(STRATEGY_ID, USER_ID, new UpdateStrategyCommand(null, new BigDecimal("3000"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("DCA 전략의 예수금은 일반 수정으로 변경할 수 없습니다. 투자금 추가·인출을 이용해야 합니다.");
        verify(strategyCyclePort, never()).updateStartAmount(any(), any());
    }

    @Test
    @DisplayName("update() 호출 시 소유자가 아니면 SecurityException이 발생한다 (→ 403)")
    void update_by_non_owner_throws_security_exception() {
        UUID otherUserId = UUID.randomUUID();
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, otherUserId))
                .thenThrow(new SecurityException("소유자가 아닙니다"));

        assertThatThrownBy(() -> strategyService.update(STRATEGY_ID, otherUserId,
                new UpdateStrategyCommand(null, new BigDecimal("3000"))))
                .isInstanceOf(SecurityException.class);

        verify(strategyPort, never()).save(any());
    }

    // --- listByUserId() ---

    @Test
    @DisplayName("listByUserId() 호출 시 해당 사용자의 전 계좌 전략을 합쳐 반환한다")
    void listByUserId_aggregatesStrategiesAcrossAccounts() {
        UUID accountAId = UUID.randomUUID();
        UUID accountBId = UUID.randomUUID();
        Account accountA = anAccount()
                .id(accountAId)
                .userId(USER_ID)
                .nickname("계좌A")
                .accountNo("11111111")
                .appKey("k")
                .secretKey("s")
                .build();
        Account accountB = anAccount()
                .id(accountBId)
                .userId(USER_ID)
                .nickname("계좌B")
                .accountNo("22222222")
                .appKey("k")
                .secretKey("s")
                .build();

        UUID strategyAId = UUID.randomUUID();
        UUID strategyBId = UUID.randomUUID();
        Strategy strategyA = aStrategy().id(strategyAId).accountId(accountAId).build();
        Strategy strategyB = aStrategy().id(strategyBId).accountId(accountBId).ticker(StrategyTicker.TQQQ).build();

        when(accountPort.findByUserId(USER_ID)).thenReturn(List.of(accountA, accountB));
        when(strategyPort.findByAccountIds(List.of(accountAId, accountBId)))
                .thenReturn(Map.of(accountAId, List.of(strategyA), accountBId, List.of(strategyB)));
        when(strategyCyclePort.findLatestByStrategyIds(List.of(strategyAId, strategyBId)))
                .thenReturn(Map.of(strategyAId, CYCLE, strategyBId, CYCLE));

        List<StrategyDetail> result = strategyService.listByUserId(USER_ID, false);

        assertThat(result).extracting(d -> d.strategy().id())
                .containsExactlyInAnyOrder(strategyAId, strategyBId);
    }

    // --- register() 위임 — 등록 흐름은 StrategyCreationServiceTest ---

    @Test
    @DisplayName("register()는 계좌 소유 검증을 한 번만 하고, 응답은 같은 stub의 getById 결과와 같다")
    void register_requiresOwnedAccountOnce() {
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(tradingUserProfilePort.findByUserId(USER_ID)).thenReturn(Optional.of(activeUserProfile()));
        when(strategyPort.save(any())).thenReturn(ACTIVE_STRATEGY);
        when(strategyCyclePort.save(any())).thenReturn(CYCLE);
        when(cyclePositionPort.save(any())).thenAnswer(invocation -> invocation.getArgument(0));

        StrategyDetail registered = strategyService.register(USER_ID, ACCOUNT_ID, infinite().build());

        verify(accountPort, times(1)).requireOwnedAccount(ACCOUNT_ID, USER_ID);
        verify(eventPublisher).publishEvent(new StrategyCapitalChangedEvent(USER_ID)); // stats 캐시 무효화
        when(strategyPort.findByIdOrThrow(registered.strategy().id())).thenReturn(registered.strategy());
        StrategyDetail queried = strategyService.getById(registered.strategy().id(), USER_ID);
        assertThat(queried.todayOpenBatchMissed()).isNull(); // 등록 응답에만 싣는다
        assertThat(queried.withTodayOpenBatchMissed(false)).isEqualTo(registered);
    }

    @Test
    @DisplayName("validateRegistration()은 통과·거절 모두 저장·이벤트를 남기지 않는다")
    void validateRegistration_noWritesNoEvent() {
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());

        when(tradingUserProfilePort.findByUserId(USER_ID)).thenReturn(Optional.of(activeUserProfile()));

        assertThat(strategyService.validateRegistration(USER_ID, ACCOUNT_ID, infinite().build()).fieldErrors()).isEmpty();
        assertThat(strategyService.validateRegistration(USER_ID, ACCOUNT_ID, infinite().divisionCount(25).build()).fieldErrors()).containsExactly(
                new StrategyValidation.FieldError("divisionCount", "허용되지 않는 값(25)입니다."));
        verify(strategyPort, never()).save(any());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    @DisplayName("update()는 신규 생성 설정을 조회하지 않는다")
    void update_doesNotLoadCreationSettings() {
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyCyclePort.findLatestByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(CYCLE));

        strategyService.update(STRATEGY_ID, USER_ID, new UpdateStrategyCommand(null, null));

        verifyNoInteractions(strategyCreationPolicyPort);
    }

    // --- VR 상세 조립 ---

    @Test
    @DisplayName("toDetail() VR 전략 — VrSummary 조립, divisionCount=null, currentRound=null")
    void toDetail_vr_assemblesVrSummary() {
        UUID vrStrategyId = UUID.randomUUID();
        UUID vrCycleId = UUID.randomUUID();
        UUID vrVersionId = UUID.randomUUID();
        Strategy vrStrategy = aStrategy()
                .id(vrStrategyId)
                .accountId(ACCOUNT_ID)
                .type(StrategyType.VR)
                .ticker(StrategyTicker.TQQQ)
                .build();
        StrategyCycle vrCycle = aStrategyCycle()
                .id(vrCycleId)
                .strategyId(vrStrategyId)
                .strategyVersionId(vrVersionId)
                .startAmount(new BigDecimal("1600"))
                .startDate(LocalDate.now(FIXED))
                .build();
        CyclePosition latestPos = aCyclePosition()
                .strategyCycleId(vrCycleId)
                .deposit(new BigDecimal("700"))
                .holdings(BigDecimal.valueOf(0))
                .build();
        CyclePosition openingPosition = aCyclePosition()
                .strategyCycleId(vrCycleId)
                .deposit(new BigDecimal("1000"))
                .holdings(BigDecimal.valueOf(0))
                .build();
        StrategyVrDetail vrDetail = new StrategyVrDetail(vrVersionId, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        // 총 시작금액 1600과 개장 USD pool 1000은 분리된다. poolLimit은 1000 × 0.50 = 500.00이다.
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                vrCycleId, new BigDecimal("3000"), 10, new BigDecimal("0.50"), 0L);

        StrategyVersion vrVersion = new StrategyVersion(vrVersionId, vrStrategyId, 1, null);

        when(accountPort.findByUserId(USER_ID)).thenReturn(List.of(ownerAccount()));
        when(strategyPort.findByAccountIds(List.of(ACCOUNT_ID))).thenReturn(Map.of(ACCOUNT_ID, List.of(vrStrategy)));
        when(strategyCyclePort.findLatestByStrategyIds(List.of(vrStrategyId))).thenReturn(Map.of(vrStrategyId, vrCycle));
        when(cyclePositionPort.findLatestByCycleIds(List.of(vrCycleId))).thenReturn(Map.of(vrCycleId, latestPos));
        when(cyclePositionPort.findFirstByCycleIds(List.of(vrCycleId))).thenReturn(Map.of(vrCycleId, openingPosition));
        when(strategyVersionPort.findActiveByStrategyIds(List.of(vrStrategyId))).thenReturn(Map.of(vrStrategyId, vrVersion));
        when(strategyVrDetailPort.findByStrategyVersionIds(List.of(vrVersionId))).thenReturn(Map.of(vrVersionId, vrDetail));
        when(strategyCycleVrPort.findByCycleIds(List.of(vrCycleId))).thenReturn(Map.of(vrCycleId, cycleVr));
        // poolLimit = 개장 pool(1000) × poolLimitRate(0.50) = 500.00 (hand-computed, VrStrategyDetailService 공식과 동일)
        stubVrSummary(
                new VrSummary(new BigDecimal("3000"), new BigDecimal("15.00"), 4, 0,
                        new BigDecimal("500.00"), new BigDecimal("700"), new BigDecimal("0.50"), 10,
                        10, 52, 26, 20, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"), null, null, null));

        List<StrategyDetail> result = strategyService.listByUserId(USER_ID, false);

        assertThat(result).hasSize(1);
        StrategyDetail detail = result.getFirst();
        assertThat(detail.divisionCount()).isNull();
        assertThat(detail.currentRound()).isNull();
        // toDetail()이 조립하는 startDate는 findLatestByStrategyId로 조회한 사이클의 startDate와 일치해야 함
        assertThat(detail.startDate()).isEqualTo(vrCycle.startDate());
        assertThat(detail.initialDeposit()).isEqualByComparingTo("1000.00");
        assertThat(detail.vr()).isNotNull();
        assertThat(detail.vr().intervalWeeks()).isEqualTo(4);
        assertThat(detail.vr().bandWidth()).isEqualByComparingTo("15.00");
        assertThat(detail.vr().poolLimit()).isEqualByComparingTo("500.00");
        assertThat(detail.vr().poolLimitRate()).isEqualByComparingTo("0.50");
        assertThat(detail.vr().gradient()).isEqualTo(10);
    }

    @Test
    @DisplayName("toDetail() VR 개장 포지션이 없으면 잘못된 저장 상태로 즉시 실패한다")
    void toDetail_vrMissingOpeningPosition_throwsIllegalState() {
        UUID vrStrategyId = UUID.randomUUID();
        UUID vrCycleId = UUID.randomUUID();
        Strategy vrStrategy = aStrategy()
                .id(vrStrategyId)
                .accountId(ACCOUNT_ID)
                .type(StrategyType.VR)
                .ticker(StrategyTicker.TQQQ)
                .build();
        StrategyCycle vrCycle = aStrategyCycle()
                .id(vrCycleId)
                .strategyId(vrStrategyId)
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("1600.00"))
                .startDate(LocalDate.now(FIXED))
                .build();
        when(accountPort.findByUserId(USER_ID)).thenReturn(List.of(ownerAccount()));
        when(strategyPort.findByAccountIds(List.of(ACCOUNT_ID))).thenReturn(Map.of(ACCOUNT_ID, List.of(vrStrategy)));
        when(strategyCyclePort.findLatestByStrategyIds(List.of(vrStrategyId))).thenReturn(Map.of(vrStrategyId, vrCycle));
        // cyclePositionPort.findFirstByCycleIds는 stub하지 않음 — 빈 Map 기본값으로 개장 포지션 누락을 재현

        assertThatThrownBy(() -> strategyService.listByUserId(USER_ID, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("VR 시작 포지션이 없습니다");
    }

    // --- 단건↔배치 동등성 (toDetail vs toDetails) — 목록 조립 리팩토링이 단건 응답과 동일 결과를 내는지 검증 ---

    @Test
    @DisplayName("동등성: INFINITE(리버스모드 ON, divisionCount 커스텀) — getById와 listByUserId 결과가 같다")
    void equivalence_infiniteWithReverseModeAndCustomDivisionCount() {
        UUID strategyId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        UUID positionId = UUID.randomUUID();
        Strategy strategy = aStrategy().id(strategyId).accountId(ACCOUNT_ID).build();
        StrategyCycle cycle = aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(versionId)
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED))
                .build();
        CyclePosition position = aCyclePosition()
                .id(positionId)
                .strategyCycleId(cycleId)
                .deposit(new BigDecimal("500.00"))
                .avgPrice(new BigDecimal("20.00"))
                .holdings(BigDecimal.valueOf(10))
                .build();
        StrategyVersion version = new StrategyVersion(versionId, strategyId, 1, null);
        StrategyInfiniteDetail infiniteDetail = new StrategyInfiniteDetail(versionId, 30);
        CyclePositionInfiniteDetail reverseDetail = new CyclePositionInfiniteDetail(positionId, true);

        // 단건 경로(getById) stub
        when(strategyPort.findByIdOrThrow(strategyId)).thenReturn(strategy);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyCyclePort.findLatestByStrategyId(strategyId)).thenReturn(Optional.of(cycle));
        when(strategyInfiniteDetailPort.findActiveByStrategyId(strategyId)).thenReturn(Optional.of(infiniteDetail));
        when(cyclePositionPort.findLatestOneByStrategyId(strategyId)).thenReturn(Optional.of(position));
        when(cyclePositionInfiniteDetailPort.findLatestByCycleId(cycleId, 1)).thenReturn(List.of(reverseDetail));

        StrategyDetail single = strategyService.getById(strategyId, USER_ID);

        // 배치 경로(listByUserId) stub — 동일 데이터를 배치 메서드로 제공
        when(accountPort.findByUserId(USER_ID)).thenReturn(List.of(ownerAccount()));
        when(strategyPort.findByAccountIds(List.of(ACCOUNT_ID))).thenReturn(Map.of(ACCOUNT_ID, List.of(strategy)));
        when(strategyCyclePort.findLatestByStrategyIds(List.of(strategyId))).thenReturn(Map.of(strategyId, cycle));
        when(cyclePositionPort.findLatestByCycleIds(List.of(cycleId))).thenReturn(Map.of(cycleId, position));
        when(strategyVersionPort.findActiveByStrategyIds(List.of(strategyId))).thenReturn(Map.of(strategyId, version));
        when(strategyInfiniteDetailPort.findByStrategyVersionIds(List.of(versionId))).thenReturn(Map.of(versionId, infiniteDetail));
        when(cyclePositionInfiniteDetailPort.findLatestByCycleIds(List.of(cycleId))).thenReturn(Map.of(cycleId, reverseDetail));

        List<StrategyDetail> batch = strategyService.listByUserId(USER_ID, false);

        assertThat(batch).hasSize(1);
        assertThat(batch.getFirst()).isEqualTo(single);
        assertThat(single.divisionCount()).isEqualTo(30);
        assertThat(single.isReverseMode()).isTrue();
    }

    @Test
    @DisplayName("동등성: VR 정상 — getById와 listByUserId 결과가 같다")
    void equivalence_vrNormal() {
        UUID strategyId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        Strategy strategy = aStrategy()
                .id(strategyId)
                .accountId(ACCOUNT_ID)
                .type(StrategyType.VR)
                .ticker(StrategyTicker.TQQQ)
                .build();
        StrategyCycle cycle = aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(versionId)
                .startAmount(new BigDecimal("1600.00"))
                .startDate(LocalDate.now(FIXED))
                .build();
        CyclePosition openingPosition = aCyclePosition()
                .strategyCycleId(cycleId)
                .deposit(new BigDecimal("1000.00"))
                .holdings(BigDecimal.valueOf(0))
                .build();
        StrategyVersion version = new StrategyVersion(versionId, strategyId, 1, null);
        StrategyVrDetail vrDetail = new StrategyVrDetail(versionId, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(cycleId, new BigDecimal("3000.00"), 10, new BigDecimal("0.50"), 0L);

        // 단건 경로와 배치 경로가 동일한 VrSummary를 조립해야 동등성 검증이 성립 — 두 경로 모두 같은 fixture를 stub
        VrSummary vrSummaryFixture = new VrSummary(new BigDecimal("3000.00"), new BigDecimal("15.00"), 4, 0,
                new BigDecimal("500.00"), null, new BigDecimal("0.50"), 10,
                10, 52, 26, 20, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"), null, null, null);
        when(vrStrategyDetailService.findSummary(any(), any(), any(), any(), any(), any())).thenReturn(Optional.of(vrSummaryFixture));
        stubVrSummary(vrSummaryFixture);

        // 단건 경로
        when(strategyPort.findByIdOrThrow(strategyId)).thenReturn(strategy);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyCyclePort.findLatestByStrategyId(strategyId)).thenReturn(Optional.of(cycle));
        when(cyclePositionPort.findFirstOne(cycleId)).thenReturn(Optional.of(openingPosition));
        when(cyclePositionPort.findLatestOneByStrategyId(strategyId)).thenReturn(Optional.empty());

        StrategyDetail single = strategyService.getById(strategyId, USER_ID);

        // 배치 경로
        when(accountPort.findByUserId(USER_ID)).thenReturn(List.of(ownerAccount()));
        when(strategyPort.findByAccountIds(List.of(ACCOUNT_ID))).thenReturn(Map.of(ACCOUNT_ID, List.of(strategy)));
        when(strategyCyclePort.findLatestByStrategyIds(List.of(strategyId))).thenReturn(Map.of(strategyId, cycle));
        when(cyclePositionPort.findFirstByCycleIds(List.of(cycleId))).thenReturn(Map.of(cycleId, openingPosition));
        when(strategyVersionPort.findActiveByStrategyIds(List.of(strategyId))).thenReturn(Map.of(strategyId, version));
        when(strategyVrDetailPort.findByStrategyVersionIds(List.of(versionId))).thenReturn(Map.of(versionId, vrDetail));
        when(strategyCycleVrPort.findByCycleIds(List.of(cycleId))).thenReturn(Map.of(cycleId, cycleVr));

        List<StrategyDetail> batch = strategyService.listByUserId(USER_ID, false);

        assertThat(batch).hasSize(1);
        assertThat(batch.getFirst()).isEqualTo(single);
        assertThat(single.vr()).isNotNull();
        assertThat(single.divisionCount()).isNull();
        assertThat(single.currentRound()).isNull();
    }

    @Test
    @DisplayName("동등성: PRIVACY — getById와 listByUserId 결과가 같다")
    void equivalence_privacy() {
        UUID strategyId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        UUID positionId = UUID.randomUUID();
        Strategy strategy = aStrategy().id(strategyId).accountId(ACCOUNT_ID).type(StrategyType.PRIVACY).build();
        StrategyCycle cycle = aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("2000.00"))
                .startDate(LocalDate.now(FIXED))
                .build();
        CyclePosition position = aCyclePosition()
                .id(positionId)
                .strategyCycleId(cycleId)
                .deposit(new BigDecimal("1500.00"))
                .avgPrice(new BigDecimal("30.00"))
                .holdings(BigDecimal.valueOf(15))
                .build();

        // 단건 경로
        when(strategyPort.findByIdOrThrow(strategyId)).thenReturn(strategy);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyCyclePort.findLatestByStrategyId(strategyId)).thenReturn(Optional.of(cycle));
        when(cyclePositionPort.findLatestOneByStrategyId(strategyId)).thenReturn(Optional.of(position));

        StrategyDetail single = strategyService.getById(strategyId, USER_ID);

        // 배치 경로
        when(accountPort.findByUserId(USER_ID)).thenReturn(List.of(ownerAccount()));
        when(strategyPort.findByAccountIds(List.of(ACCOUNT_ID))).thenReturn(Map.of(ACCOUNT_ID, List.of(strategy)));
        when(strategyCyclePort.findLatestByStrategyIds(List.of(strategyId))).thenReturn(Map.of(strategyId, cycle));
        when(cyclePositionPort.findLatestByCycleIds(List.of(cycleId))).thenReturn(Map.of(cycleId, position));

        List<StrategyDetail> batch = strategyService.listByUserId(USER_ID, false);

        assertThat(batch).hasSize(1);
        assertThat(batch.getFirst()).isEqualTo(single);
        assertThat(single.divisionCount()).isNull();
        assertThat(single.currentRound()).isNull(); // 회차는 INFINITE 전용 — 보유 이력이 있어도 PRIVACY는 null
        assertThat(single.vr()).isNull();
        assertThat(single.cycleInProgress()).isTrue(); // 최신 사이클 endDate=null
        assertThat(single.ledgerDeposit()).isEqualByComparingTo("1500.00"); // 최신 포지션 장부 예수금
    }

    @Test
    @DisplayName("동등성: 최신 사이클이 종료된 전략 — 단건·목록 모두 cycleInProgress=false (투자금 추가 NO_ACTIVE_CYCLE 기준)")
    void equivalence_endedCycle_cycleNotInProgress() {
        UUID strategyId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        Strategy strategy = aStrategy()
                .id(strategyId)
                .accountId(ACCOUNT_ID)
                .type(StrategyType.PRIVACY)
                .status(StrategyStatus.PAUSED)
                .build();
        StrategyCycle endedCycle = aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("2000.00"))
                .endAmount(new BigDecimal("2100.00"))
                .startDate(LocalDate.now(FIXED).minusDays(10))
                .endDate(LocalDate.now(FIXED))
                .build();

        // 단건 경로
        when(strategyPort.findByIdOrThrow(strategyId)).thenReturn(strategy);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyCyclePort.findLatestByStrategyId(strategyId)).thenReturn(Optional.of(endedCycle));

        StrategyDetail single = strategyService.getById(strategyId, USER_ID);

        // 배치 경로
        when(accountPort.findByUserId(USER_ID)).thenReturn(List.of(ownerAccount()));
        when(strategyPort.findByAccountIds(List.of(ACCOUNT_ID))).thenReturn(Map.of(ACCOUNT_ID, List.of(strategy)));
        when(strategyCyclePort.findLatestByStrategyIds(List.of(strategyId))).thenReturn(Map.of(strategyId, endedCycle));

        List<StrategyDetail> batch = strategyService.listByUserId(USER_ID, false);

        assertThat(batch).hasSize(1);
        assertThat(batch.getFirst()).isEqualTo(single);
        assertThat(single.cycleInProgress()).isFalse();
        assertThat(single.ledgerDeposit()).isNull(); // 종료 사이클 + 포지션 stub 없음
    }

    @Test
    @DisplayName("동등성: 사이클 없는 신규 전략 — getById와 listByUserId 결과가 같다 (모두 null 필드)")
    void equivalence_newStrategyWithoutCycle() {
        UUID strategyId = UUID.randomUUID();
        Strategy strategy = aStrategy().id(strategyId).accountId(ACCOUNT_ID).build();

        // 단건 경로 — 사이클 없음(Optional.empty), 다른 stub 없이도 lenient 기본값(빈 Optional/Map)으로 처리됨
        when(strategyPort.findByIdOrThrow(strategyId)).thenReturn(strategy);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyCyclePort.findLatestByStrategyId(strategyId)).thenReturn(Optional.empty());
        when(strategyInfiniteDetailPort.findActiveByStrategyId(strategyId)).thenReturn(Optional.empty());
        when(cyclePositionPort.findLatestOneByStrategyId(strategyId)).thenReturn(Optional.empty());

        StrategyDetail single = strategyService.getById(strategyId, USER_ID);

        // 배치 경로 — 빈 Map 기본값(Mockito 기본 응답)에 의존
        when(accountPort.findByUserId(USER_ID)).thenReturn(List.of(ownerAccount()));
        when(strategyPort.findByAccountIds(List.of(ACCOUNT_ID))).thenReturn(Map.of(ACCOUNT_ID, List.of(strategy)));

        List<StrategyDetail> batch = strategyService.listByUserId(USER_ID, false);

        assertThat(batch).hasSize(1);
        assertThat(batch.getFirst()).isEqualTo(single);
        assertThat(single.startDate()).isNull();
        assertThat(single.initialDeposit()).isNull();
        assertThat(single.divisionCount()).isEqualTo(StrategyDefaults.DEFAULT_DIVISION_COUNT);
        assertThat(single.currentRound()).isNull();
        assertThat(single.currentHoldings()).isNull();
        assertThat(single.cycleInProgress()).isFalse(); // 사이클 없음
        assertThat(single.ledgerDeposit()).isNull(); // 포지션 없음
    }

    @Test
    @DisplayName("동등성: VR 개장 포지션 없음 — getById와 listByUserId 모두 동일한 IllegalStateException을 던진다")
    void equivalence_vrMissingOpeningPosition_bothThrowSameException() {
        UUID strategyId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        Strategy strategy = aStrategy()
                .id(strategyId)
                .accountId(ACCOUNT_ID)
                .type(StrategyType.VR)
                .ticker(StrategyTicker.TQQQ)
                .build();
        StrategyCycle cycle = aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("1600.00"))
                .startDate(LocalDate.now(FIXED))
                .build();

        when(strategyPort.findByIdOrThrow(strategyId)).thenReturn(strategy);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyCyclePort.findLatestByStrategyId(strategyId)).thenReturn(Optional.of(cycle));
        // cyclePositionPort.findFirstOne은 stub하지 않음 — Optional.empty() 기본값으로 개장 포지션 누락 재현

        assertThatThrownBy(() -> strategyService.getById(strategyId, USER_ID))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("VR 시작 포지션이 없습니다");

        when(accountPort.findByUserId(USER_ID)).thenReturn(List.of(ownerAccount()));
        when(strategyPort.findByAccountIds(List.of(ACCOUNT_ID))).thenReturn(Map.of(ACCOUNT_ID, List.of(strategy)));
        when(strategyCyclePort.findLatestByStrategyIds(List.of(strategyId))).thenReturn(Map.of(strategyId, cycle));
        // cyclePositionPort.findFirstByCycleIds도 stub하지 않음 — 빈 Map 기본값

        assertThatThrownBy(() -> strategyService.listByUserId(USER_ID, false))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("VR 시작 포지션이 없습니다");
    }

    @Test
    @DisplayName("N+1 재발 방지: listByUserId는 전략 수와 무관하게 단건 조회 port 메서드를 호출하지 않는다")
    void listByUserId_neverCallsSingleItemPortMethods() {
        UUID strategyAId = UUID.randomUUID();
        UUID strategyBId = UUID.randomUUID();
        UUID cycleAId = UUID.randomUUID();
        UUID cycleBId = UUID.randomUUID();
        Strategy strategyA = aStrategy().id(strategyAId).accountId(ACCOUNT_ID).build();
        Strategy strategyB = aStrategy().id(strategyBId).accountId(ACCOUNT_ID).type(StrategyType.PRIVACY).build();
        StrategyCycle cycleA = aStrategyCycle()
                .id(cycleAId)
                .strategyId(strategyAId)
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED))
                .build();
        StrategyCycle cycleB = aStrategyCycle()
                .id(cycleBId)
                .strategyId(strategyBId)
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("2000.00"))
                .startDate(LocalDate.now(FIXED))
                .build();

        when(accountPort.findByUserId(USER_ID)).thenReturn(List.of(ownerAccount()));
        when(strategyPort.findByAccountIds(List.of(ACCOUNT_ID)))
                .thenReturn(Map.of(ACCOUNT_ID, List.of(strategyA, strategyB)));
        when(strategyCyclePort.findLatestByStrategyIds(List.of(strategyAId, strategyBId)))
                .thenReturn(Map.of(strategyAId, cycleA, strategyBId, cycleB));

        strategyService.listByUserId(USER_ID, false);

        verify(strategyPort, never()).findByAccountId(any());
        verify(strategyCyclePort, never()).findLatestByStrategyId(any());
        verify(cyclePositionPort, never()).findLatestOneByStrategyId(any());
        verify(cyclePositionPort, never()).findFirstOne(any());
        verify(strategyVersionPort, never()).findActiveByStrategyId(any());
        verify(strategyInfiniteDetailPort, never()).findActiveByStrategyId(any());
        verify(strategyVrDetailPort, never()).findActiveByStrategyId(any());
        verify(strategyCycleVrPort, never()).findByCycleId(any());
        verify(cyclePositionInfiniteDetailPort, never()).findLatestByCycleId(any(), anyInt());
    }

    // --- update() newSeed 검증 (CQ-58 자릿수, CQ-63 INFINITE 최소 시드) ---

    private void stubInfiniteSeedUpdate() {
        CyclePosition latest = aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("1000"))
                .closingPrice(new BigDecimal("110"))
                .holdings(BigDecimal.ZERO)
                .build();
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyInfiniteDetailPort.findActiveByStrategyId(STRATEGY_ID))
                .thenReturn(Optional.of(new StrategyInfiniteDetail(STRATEGY_VERSION_ID, 20)));
        lenient().when(strategyCyclePort.requireLatestByStrategyId(STRATEGY_ID)).thenReturn(CYCLE);
        lenient().when(cyclePositionPort.findLatestOne(CYCLE_ID)).thenReturn(Optional.of(latest));
    }

    @Test
    @DisplayName("update() INFINITE 시드가 최소 시드(전일종가×분할×2) 미만이면 거부하고 저장하지 않는다")
    void update_infinite_seedBelowMin_rejected() {
        stubInfiniteSeedUpdate();
        when(marketData.requireLatestClose(eq(StrategyTicker.SOXL))).thenReturn(new BigDecimal("60")); // 최소 2,400

        assertThatThrownBy(() -> strategyService.update(STRATEGY_ID, USER_ID, new UpdateStrategyCommand(null, new BigDecimal("2399.99"))))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("최소 투자금 $2,400.00 이상이 필요합니다.");
        verify(strategyCyclePort, never()).updateStartAmount(any(), any());
    }

    @Test
    @DisplayName("update() INFINITE 전일종가 조회가 실패하면 최소 시드 검사만 건너뛰고 수정된다")
    void update_infinite_priceFetchFails_skipsMinCheck() {
        stubInfiniteSeedUpdate();
        when(marketData.requireLatestClose(eq(StrategyTicker.SOXL))).thenThrow(new RuntimeException("시세 장애"));

        strategyService.update(STRATEGY_ID, USER_ID, new UpdateStrategyCommand(null, new BigDecimal("100")));

        verify(strategyCyclePort).updateStartAmount(CYCLE_ID, new BigDecimal("100"));
    }

    @Test
    @DisplayName("update() 시드가 계좌 통화 자릿수를 넘으면 거부한다")
    void update_seed_beyondCurrencyScale_rejected() {
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        lenient().when(marketData.requireLatestClose(any())).thenReturn(new BigDecimal("1"));
        lenient().when(strategyCyclePort.requireLatestByStrategyId(STRATEGY_ID)).thenReturn(CYCLE);

        assertThatThrownBy(() -> strategyService.update(STRATEGY_ID, USER_ID, new UpdateStrategyCommand(null, new BigDecimal("5000.123"))))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("금액은 소수 2자리까지 입력할 수 있습니다.");
        verify(strategyCyclePort, never()).updateStartAmount(any(), any());
        verifyNoInteractions(marketData); // 싼 검증이 외부 시세 호출보다 먼저
    }

    // ── DCA 조회 ──────────────────────────────────────────────

    static final String DCA_KEY = "11111111-1111-1111-1111-111111111111";

    private static Strategy dcaStrategy(UUID id, StrategyTicker ticker) {
        return aStrategy().id(id).accountId(ACCOUNT_ID).type(StrategyType.DCA).ticker(ticker).build();
    }

    // 주식 DCA 다음 실행일 계산용 캘린더 stub
    private void stubUsCalendar() {
        when(marketCalendarPort.usSessionDateOf(any())).thenAnswer(inv -> ((LocalDate) inv.getArgument(0)).minusDays(1));
        when(marketCalendarPort.kstTradeDateOf(any())).thenAnswer(inv -> ((LocalDate) inv.getArgument(0)).plusDays(1));
        when(marketCalendarPort.isUsSessionOpen(any())).thenReturn(true);
    }

    @Test
    @DisplayName("DCA 전략 조회는 활성 설정·최근 회차·다음 실행일을 싣는다")
    void getById_dca_includesSummary() {
        Strategy dca = dcaStrategy(STRATEGY_ID, StrategyTicker.UPRO);
        DcaExecution last = DcaExecution.skipped(STRATEGY_ID, DCA_KEY, OrderDirection.BUY, LocalDate.of(2026, 9, 30),
                DcaSkipReason.CONDITION_NOT_MET, "상세", null);
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(dca);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        when(strategyCyclePort.findLatestByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(CYCLE));
        when(cyclePositionPort.findLatestOneByStrategyId(STRATEGY_ID)).thenReturn(Optional.empty());
        DcaStrategyConfig keyed = TradingFixtures.dcaConfig(TradingFixtures.stockDcaRule(DCA_KEY, OrderDirection.BUY, "300", OrderType.MOC));
        when(dcaDetailPort.findActiveByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(keyed));
        when(dcaExecutionPort.findLatestByStrategyIds(List.of(STRATEGY_ID))).thenReturn(Map.of(STRATEGY_ID, Map.of(DCA_KEY, last)));
        stubUsCalendar();

        StrategyDetail detail = strategyService.getById(STRATEGY_ID, USER_ID);

        assertThat(detail.dca().rules()).singleElement().satisfies(r -> {
            // 응답 정액 금액은 USD scale 2로 반올림된다(픽스처 "300" → 300.00)
            assertThat(r.rule()).isEqualTo(keyed.rules().getFirst().withSizing(
                    new DcaSizing(com.kista.shared.kernel.DcaSizingType.AMOUNT, new BigDecimal("300.00"), null)));
            assertThat(r.lastExecution()).isEqualTo(last);
            assertThat(r.nextKstTradeDate()).isNotNull();
        });
        assertThat(detail.currentRound()).isNull();
    }

    // --- 검증 전용(validateUpdate) — 저장 경로와 대칭 ---

    @Test
    @DisplayName("검증: 수정의 VR 자동 시작 켜기는 update와 같은 문장을 cycleAutoStart에 귀속하고 쓰지 않는다")
    void validateUpdate_vrCycleAutoStart_symmetric() {
        Strategy vrStrategy = aStrategy()
                .id(STRATEGY_ID)
                .accountId(ACCOUNT_ID)
                .type(StrategyType.VR)
                .ticker(StrategyTicker.TQQQ)
                .build();
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(vrStrategy);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        UpdateStrategyCommand cmd = new UpdateStrategyCommand(new CycleRestartInput(true, 0), null);
        Throwable thrown = catchThrowable(() -> strategyService.update(STRATEGY_ID, USER_ID, cmd));

        StrategyValidation validation = strategyService.validateUpdate(STRATEGY_ID, USER_ID, cmd);

        assertThat(validation.fieldErrors()).containsExactly(new StrategyValidation.FieldError("cycleAutoStart", thrown.getMessage()));
        verify(strategyPort, never()).updateCycleRestartUnlessArchived(any(), any());
    }

    @Test
    @DisplayName("검증: 수정의 INFINITE 최소 시드 미만은 update와 같은 문장을 initialDeposit에 귀속하고 최소 시드를 파생값으로 준다")
    void validateUpdate_infiniteSeedBelowMin_symmetric() {
        stubInfiniteSeedUpdate();
        when(marketData.requireLatestClose(eq(StrategyTicker.SOXL))).thenReturn(new BigDecimal("60"));
        UpdateStrategyCommand cmd = new UpdateStrategyCommand(null, new BigDecimal("2399.99"));
        Throwable thrown = catchThrowable(() -> strategyService.update(STRATEGY_ID, USER_ID, cmd));
        clearInvocations(strategyPort, strategyCyclePort);

        StrategyValidation validation = strategyService.validateUpdate(STRATEGY_ID, USER_ID, cmd);

        assertThat(validation.fieldErrors()).containsExactly(new StrategyValidation.FieldError("initialDeposit", thrown.getMessage()));
        assertThat(validation.derived().minSeed()).isEqualByComparingTo("2400");
        verify(strategyPort, never()).updateCycleRestartUnlessArchived(any(), any());
        verify(strategyCyclePort, never()).lockForUpdate(any());
        verify(strategyCyclePort, never()).updateStartAmount(any(), any());
    }

    // 수정 검증 시드 미리보기 — PRIVACY 전략 + 보유 0 최신 포지션 (writer 검사가 시드 수정을 허용하는 상태)
    private void stubPrivacySeedUpdate() {
        Strategy privacy = aStrategy().id(STRATEGY_ID).accountId(ACCOUNT_ID).type(StrategyType.PRIVACY).build();
        CyclePosition latest = aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("1000"))
                .closingPrice(BigDecimal.ZERO)
                .holdings(BigDecimal.ZERO)
                .build();
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(privacy);
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(ownerAccount());
        lenient().when(strategyCyclePort.requireLatestByStrategyId(STRATEGY_ID)).thenReturn(CYCLE);
        lenient().when(cyclePositionPort.findLatestOne(CYCLE_ID)).thenReturn(Optional.of(latest));
    }

    @Test
    @DisplayName("검증: PRIVACY 시드 수정은 등록 검증과 같은 시드 미리보기로 기준가·최소 시드·가용 예수금을 채우고 초과 경고를 준다(거절하지 않음)")
    void validateUpdate_privacySeed_fillsSeedPreview() {
        stubPrivacySeedUpdate();
        when(privacyTradePort.findSeedPreviewBase())
                .thenReturn(Optional.of(new PrivacyCurrentBase(StrategyTicker.SOXL, new BigDecimal("5000.00"), null)));
        when(marginPort.getUsdBuyableAmount(any())).thenReturn(new BigDecimal("1234.5"));

        StrategyValidation validation = strategyService.validateUpdate(STRATEGY_ID, USER_ID,
                new UpdateStrategyCommand(null, new BigDecimal("2000")));

        StrategyValidation.Derived derived = validation.derived();
        assertThat(derived.basePrice()).isEqualByComparingTo("5000.00");
        assertThat(derived.minSeed()).isEqualByComparingTo("2500.00"); // 최소 시드 미만이어도 서버는 거절하지 않는다(Q-35)
        assertThat(derived.skipReason()).isNull();
        assertThat(derived.availableCash()).isEqualByComparingTo("1234.5");
        assertThat(validation.warnings()).extracting(StrategyValidation.Warning::code)
                .containsExactly(StrategyValidation.Code.AVAILABLE_CASH_EXCEEDED);
        assertThat(validation.warnings().getFirst().detail()).contains("$1,234.50");
    }

    @Test
    @DisplayName("검증: 시드 수정의 가용 예수금은 이 전략 자신의 원장을 빼지 않는다 — 시드를 그대로 두면 초과 경고가 없다")
    void validateUpdate_availableCash_includesOwnDeposit() {
        stubPrivacySeedUpdate();
        when(privacyTradePort.findSeedPreviewBase())
                .thenReturn(Optional.of(new PrivacyCurrentBase(StrategyTicker.SOXL, new BigDecimal("5000.00"), null)));
        Strategy self = aStrategy().id(STRATEGY_ID).accountId(ACCOUNT_ID).type(StrategyType.PRIVACY).build();
        when(strategyPort.findByAccountId(ACCOUNT_ID)).thenReturn(List.of(self));
        when(strategyCyclePort.findLatestByStrategyIds(List.of(STRATEGY_ID))).thenReturn(Map.of(STRATEGY_ID, CYCLE));
        when(cyclePositionPort.findLatestByCycleIds(List.of(CYCLE_ID))).thenReturn(Map.of(CYCLE_ID, aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("1200"))
                .closingPrice(BigDecimal.ZERO)
                .holdings(BigDecimal.ZERO)
                .build()));
        when(marginPort.getUsdBuyableAmount(any())).thenReturn(new BigDecimal("1500")); // 이 전략 시드 1200 + 미배정 300

        StrategyValidation validation = strategyService.validateUpdate(STRATEGY_ID, USER_ID,
                new UpdateStrategyCommand(null, new BigDecimal("1200")));

        assertThat(validation.derived().availableCash()).isEqualByComparingTo("1500");
        assertThat(validation.warnings()).isEmpty();
    }

    @Test
    @DisplayName("검증: PRIVACY 기준표가 없으면 skipReason=NO_PRIVACY_BASE만 내리고 거절하지 않는다")
    void validateUpdate_privacyNoBase_skipReason() {
        stubPrivacySeedUpdate();
        when(privacyTradePort.findSeedPreviewBase()).thenReturn(Optional.empty());

        StrategyValidation validation = strategyService.validateUpdate(STRATEGY_ID, USER_ID,
                new UpdateStrategyCommand(null, new BigDecimal("2000")));

        assertThat(validation.derived().skipReason()).isEqualTo("NO_PRIVACY_BASE");
        assertThat(validation.derived().minSeed()).isNull();
        assertThat(validation.derived().availableCash()).isNull();
    }

    @Test
    @DisplayName("검증: INFINITE 시드 수정은 최소 시드를 활성 버전 분할 수 기준으로 유지하고 기준가·가용 예수금을 채운다")
    void validateUpdate_infiniteSeed_keepsMinSeedAndFillsPreview() {
        stubInfiniteSeedUpdate();
        when(marketData.requireLatestClose(eq(StrategyTicker.SOXL))).thenReturn(new BigDecimal("60"));
        when(marginPort.getUsdBuyableAmount(any())).thenReturn(new BigDecimal("10000"));

        StrategyValidation validation = strategyService.validateUpdate(STRATEGY_ID, USER_ID,
                new UpdateStrategyCommand(null, new BigDecimal("3000")));

        assertThat(validation.fieldErrors()).isEmpty();
        assertThat(validation.warnings()).isEmpty();
        assertThat(validation.derived().minSeed()).isEqualByComparingTo("2400"); // 60 × 20분할 × 2
        assertThat(validation.derived().basePrice()).isEqualByComparingTo("60");
        assertThat(validation.derived().availableCash()).isEqualByComparingTo("10000");
    }

    @Test
    @DisplayName("검증: 시드 수정 중 시세 조회가 실패하면 파생값을 비우고 거절하지 않는다(fail-open)")
    void validateUpdate_priceFailure_failOpen() {
        stubInfiniteSeedUpdate();
        when(marketData.requireLatestClose(eq(StrategyTicker.SOXL))).thenThrow(new StubBrokerApiException("ALPACA", "시세 실패"));

        StrategyValidation validation = strategyService.validateUpdate(STRATEGY_ID, USER_ID,
                new UpdateStrategyCommand(null, new BigDecimal("3000")));

        assertThat(validation.fieldErrors()).isEmpty();
        assertThat(validation.warnings()).isEmpty();
        assertThat(validation.derived()).isEqualTo(StrategyValidation.Derived.EMPTY);
    }

    @Test
    @DisplayName("adminStatusChangeOwner() 다른 상태로 바꾸면 계좌 소유자 userId를 돌려준다")
    void adminStatusChangeOwner_returns_owner_when_status_differs() {
        when(accountPort.findByIdOrThrow(ACCOUNT_ID)).thenReturn(ownerAccount());
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);

        assertThat(strategyService.adminStatusChangeOwner(ACCOUNT_ID, STRATEGY_ID, StrategyStatus.PAUSED)).contains(USER_ID);
    }

    @Test
    @DisplayName("adminStatusChangeOwner() 이미 같은 상태면 empty(no-op)")
    void adminStatusChangeOwner_empty_when_same_status() {
        when(accountPort.findByIdOrThrow(ACCOUNT_ID)).thenReturn(ownerAccount());
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);

        assertThat(strategyService.adminStatusChangeOwner(ACCOUNT_ID, STRATEGY_ID, StrategyStatus.ACTIVE)).isEmpty();
    }

    @Test
    @DisplayName("adminStatusChangeOwner() 다른 계좌 소속 전략이거나 ARCHIVED 요청이면 IAE")
    void adminStatusChangeOwner_rejects_foreign_strategy_and_archived_target() {
        UUID otherAccountId = UUID.randomUUID();
        when(accountPort.findByIdOrThrow(otherAccountId)).thenReturn(TradingFixtures.stockAccount(otherAccountId, USER_ID));
        when(strategyPort.findByIdOrThrow(STRATEGY_ID)).thenReturn(ACTIVE_STRATEGY);
        assertThatThrownBy(() -> strategyService.adminStatusChangeOwner(otherAccountId, STRATEGY_ID, StrategyStatus.PAUSED))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("전략이 해당 계좌에 속하지 않습니다.");

        when(accountPort.findByIdOrThrow(ACCOUNT_ID)).thenReturn(ownerAccount());
        assertThatThrownBy(() -> strategyService.adminStatusChangeOwner(ACCOUNT_ID, STRATEGY_ID, StrategyStatus.ARCHIVED))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("종료 상태로는 변경할 수 없습니다.");
    }

    @Test
    void archive_rejects_when_past_day_not_reported() {
        stubArchivable(ACTIVE_STRATEGY);
        when(cyclePositionPort.findLatestOneByStrategyId(STRATEGY_ID)).thenReturn(Optional.of(positionWithHoldings(0)));
        when(batchRunPort.hasUnreportedBefore(LocalDate.now(FIXED), STRATEGY_ID)).thenReturn(true);

        assertThatThrownBy(() -> strategyService.archive(STRATEGY_ID, USER_ID))
                .isInstanceOf(IllegalStateException.class).hasMessage("지난 거래일에 접수된 주문이 마감 반영된 뒤 종료할 수 있습니다.");
        verify(strategyPort, never()).archiveIfPaused(any());
    }
}
