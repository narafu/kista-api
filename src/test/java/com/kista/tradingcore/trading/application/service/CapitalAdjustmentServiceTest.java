package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import org.mockito.InOrder;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.broker.application.port.output.BrokerPricePort;
import com.kista.tradingcore.broker.domain.model.BrokerCallFailedException;
import com.kista.tradingcore.support.StubBrokerApiException;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import com.kista.tradingcore.trading.domain.model.InjectCapitalCommand;
import com.kista.tradingcore.trading.domain.model.WithdrawCapitalCommand;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.ArgumentMatchers.any;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// CapitalAdjustmentService 진입 — 전 전략 원장 서비스로 보내고, 주식 추가 매수단가 필수/현재가 대입과 VR 현재가 전달을 정한다
@ExtendWith(MockitoExtension.class)
class CapitalAdjustmentServiceTest {

    @Mock StrategyStore strategyStore;
    @Mock AccountPort accountPort;
    @Mock InfiniteMinSeedGuard minSeedGuard;
    @Mock CapitalLedgerService capitalLedger;
    @Mock BrokerPricePort brokerPricePort;
    @Mock FullWithdrawalCycleRestarter cycleRestarter;
    @Mock FullWithdrawalFillRefresher fillRefresher;

    final AccountBudgetLock budgetLock = new AccountBudgetLock();
    CapitalAdjustmentService service;
    Account account;

    private final UUID strategyId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new CapitalAdjustmentService(strategyStore, accountPort, minSeedGuard, capitalLedger, brokerPricePort, budgetLock, cycleRestarter, fillRefresher);
    }

    private StrategyTicker stub(StrategyType type) {
        StrategyTicker ticker = switch (type) {
            case VR -> StrategyTicker.TQQQ;
            case DCA -> StrategyTicker.UPRO;
            default -> StrategyTicker.SOXL;
        };
        when(strategyStore.findByIdOrThrow(strategyId)).thenReturn(
                aStrategy().id(strategyId).accountId(accountId).type(type).ticker(ticker).build());
        account = TradingFixtures.stockAccount(accountId, userId);
        when(accountPort.requireOwnedAccount(accountId, userId)).thenReturn(account);
        return ticker;
    }

    private void stubPrice(StrategyTicker ticker, String price) {
        when(brokerPricePort.currentPrices(account.toBrokerRef(), List.of(ticker))).thenReturn(Map.of(ticker, new BigDecimal(price)));
    }

    @Test
    @DisplayName("인출 — 배치가 같은 계좌의 원장 판정~주문 저장 락을 쥐고 있으면 끝날 때까지 원장을 건드리지 않는다")
    void withdraw_waits_for_account_budget_lock() throws Exception {
        stub(StrategyType.VR);
        WithdrawCapitalCommand cmd = new WithdrawCapitalCommand(new BigDecimal("100"), null);
        Thread request = Thread.ofVirtual().unstarted(() -> service.withdraw(strategyId, userId, cmd));

        budgetLock.call(accountId, () -> {
            request.start();
            request.join(Duration.ofMillis(300));
            verify(capitalLedger, never()).withdraw(any(), any(), any(), any());
            return null;
        });
        request.join(Duration.ofSeconds(5));

        verify(capitalLedger).withdraw(strategyId, userId, cmd, null);
    }

    @Test
    @DisplayName("무한매수 전량 인출 — 체결 재확인은 원장 처리 전, 새 사이클은 계좌 락 안, 알림 발송은 락을 푼 뒤")
    void fullWithdrawal_publishesOutsideAccountLock() {
        stub(StrategyType.INFINITE);
        WithdrawCapitalCommand cmd = new WithdrawCapitalCommand(null, 10);
        StrategyCycle ended = aStrategyCycle().strategyId(strategyId).build();
        List<Object> events = List.of("알림");
        when(capitalLedger.withdraw(strategyId, userId, cmd, null)).thenReturn(Optional.of(ended));
        when(cycleRestarter.restart(any(), eq(ended))).thenAnswer(_ -> {
            assertThat(lockFreeForOthers()).isFalse();
            return events;
        });
        doAnswer(_ -> {
            assertThat(lockFreeForOthers()).isTrue(); // 텔레그램이 느려도 같은 계좌 배치가 기다리지 않는다
            return null;
        }).when(cycleRestarter).publish(strategyId, events);

        service.withdraw(strategyId, userId, cmd);

        InOrder order = inOrder(fillRefresher, capitalLedger, cycleRestarter);
        order.verify(fillRefresher).refresh(any(), eq(10), any());
        order.verify(capitalLedger).withdraw(strategyId, userId, cmd, null);
        order.verify(cycleRestarter).restart(any(), eq(ended));
        order.verify(cycleRestarter).publish(strategyId, events);
    }

    // 다른 스레드가 계좌 락을 바로 잡을 수 있는지
    private boolean lockFreeForOthers() throws InterruptedException {
        AtomicBoolean acquired = new AtomicBoolean();
        Thread other = Thread.ofVirtual().start(() -> {
            try {
                budgetLock.call(accountId, () -> {
                    acquired.set(true);
                    return null;
                });
            } catch (InterruptedException _) {
                // 잡지 못한 채 중단 — acquired false 유지
            }
        });
        other.join(Duration.ofMillis(300));
        boolean free = acquired.get();
        other.interrupt();
        return free;
    }

    @Test
    @DisplayName("예수금만 추가 — 현재가 조회 없이 원장으로")
    void cashInjection_usesLedgerWithoutPrice() {
        stub(StrategyType.INFINITE);
        InjectCapitalCommand cmd = new InjectCapitalCommand(new BigDecimal("500"), null, null);

        service.inject(strategyId, userId, cmd);

        verify(capitalLedger).inject(strategyId, userId, cmd, null);
        verifyNoInteractions(brokerPricePort);
    }

    @Test
    @DisplayName("VR 예수금만 추가도 원장 in-place — 재설정·롤오버 없음")
    void vr_cashInjection_usesLedger() {
        stub(StrategyType.VR);
        InjectCapitalCommand cmd = new InjectCapitalCommand(new BigDecimal("500"), null, null);

        service.inject(strategyId, userId, cmd);

        verify(capitalLedger).inject(strategyId, userId, cmd, null);
        verifyNoInteractions(brokerPricePort);
    }

    @Test
    @DisplayName("VR 주식 추가 — 입력 단가는 그대로, V 증분용 현재가를 함께 넘긴다")
    void vr_shareInjection_passesCurrentPrice() {
        StrategyTicker t = stub(StrategyType.VR);
        stubPrice(t, "50.00");
        InjectCapitalCommand cmd = new InjectCapitalCommand(null, 10, new BigDecimal("45.50"));

        service.inject(strategyId, userId, cmd);

        verify(capitalLedger).inject(strategyId, userId, cmd, new BigDecimal("50.00"));
    }

    @Test
    @DisplayName("VR 주식 추가 단가 생략 — 현재가를 단가로 넣는다")
    void vr_shareInjection_withoutPrice_usesCurrentPrice() {
        StrategyTicker t = stub(StrategyType.VR);
        stubPrice(t, "50.00");

        service.inject(strategyId, userId, new InjectCapitalCommand(null, 10, null));

        verify(capitalLedger).inject(strategyId, userId,
                new InjectCapitalCommand(null, 10, new BigDecimal("50.00")), new BigDecimal("50.00"));
    }

    @Test
    @DisplayName("PRIVACY 주식 추가 단가 생략 — 현재가를 단가로, V 없음이라 현재가는 넘기지 않는다")
    void privacy_shareInjection_withoutPrice_usesCurrentPrice() {
        StrategyTicker t = stub(StrategyType.PRIVACY);
        stubPrice(t, "31.20");

        service.inject(strategyId, userId, new InjectCapitalCommand(null, 3, null));

        verify(capitalLedger).inject(strategyId, userId, new InjectCapitalCommand(null, 3, new BigDecimal("31.20")), null);
    }

    @Test
    @DisplayName("무한매수·DCA 주식 추가 단가 생략 — sharePrice 필드로 거절")
    void infiniteAndDca_shareInjection_requiresPrice() {
        for (StrategyType type : List.of(StrategyType.INFINITE, StrategyType.DCA)) {
            org.mockito.Mockito.reset(strategyStore, accountPort);
            stub(type);
            FieldRejectedException e = catchThrowableOfType(FieldRejectedException.class,
                    () -> service.inject(strategyId, userId, new InjectCapitalCommand(null, 3, null)));
            assertThat(e.field()).isEqualTo("sharePrice");
            assertThat(e).hasMessage("이 전략은 주식을 추가할 때 매수단가를 입력해야 합니다.");
        }
        verifyNoInteractions(capitalLedger, brokerPricePort);
    }

    @Test
    @DisplayName("증권사 응답에 현재가가 없으면 주식 추가를 502 BrokerCallFailedException으로 거절")
    void shareInjection_priceMissing_rejected() {
        StrategyTicker t = stub(StrategyType.VR);
        when(brokerPricePort.currentPrices(account.toBrokerRef(), List.of(t))).thenReturn(Map.of());

        assertThatThrownBy(() -> service.inject(strategyId, userId, new InjectCapitalCommand(null, 10, new BigDecimal("45.50"))))
                .isInstanceOf(BrokerCallFailedException.class);
        verifyNoInteractions(capitalLedger);
    }

    @Test
    @DisplayName("주식 추가의 현재가 조회가 예상 밖으로 실패하면 502 BrokerCallFailedException — VR(단가 입력)·PRIVACY(단가 생략) 모두, 원장은 건드리지 않는다")
    void shareInjection_priceCallFailure_isBrokerCallFailed() {
        // VR은 단가를 넣어도 V 증분에 현재가를 쓰고, PRIVACY는 단가를 비우면 현재가를 대입한다 — 두 경로 모두 BrokerCallGuard.wrap을 지난다
        for (InjectCapitalCommand cmd : List.of(
                new InjectCapitalCommand(null, 10, new BigDecimal("45.50")),
                new InjectCapitalCommand(null, 10, null))) {
            StrategyType type = cmd.sharePrice() != null ? StrategyType.VR : StrategyType.PRIVACY;
            IllegalStateException cause = new IllegalStateException("시세 없음");
            StrategyTicker t = stub(type);
            when(brokerPricePort.currentPrices(account.toBrokerRef(), List.of(t))).thenThrow(cause);

            assertThatThrownBy(() -> service.inject(strategyId, userId, cmd))
                    .as(type.name()).isExactlyInstanceOf(BrokerCallFailedException.class).hasCause(cause);
        }
        verifyNoInteractions(capitalLedger);
    }

    @Test
    @DisplayName("주식 추가의 현재가 조회가 증권사 타입 예외면 502로 바꾸지 않고 그대로 전파한다(503·422·429 매핑 보존)")
    void shareInjection_brokerTypedFailure_passesThrough() {
        StrategyTicker t = stub(StrategyType.VR);
        StubBrokerApiException outage = new StubBrokerApiException("점검 중");
        when(brokerPricePort.currentPrices(account.toBrokerRef(), List.of(t))).thenThrow(outage);

        assertThatThrownBy(() -> service.inject(strategyId, userId, new InjectCapitalCommand(null, 10, null)))
                .isSameAs(outage);
        verifyNoInteractions(capitalLedger);
    }

    @Test
    @DisplayName("추가할 것이 없으면 시세 조회 전에 거절")
    void injection_needs_something() {
        stub(StrategyType.VR);

        assertThatThrownBy(() -> service.inject(strategyId, userId, new InjectCapitalCommand(null, null, null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("추가할 예수금 또는 주식을 입력해야 합니다.");
        verifyNoInteractions(capitalLedger, brokerPricePort);
    }

    @Test
    @DisplayName("주식 인출 — 전 전략 원장으로, 최소 시드 검사값을 함께 넘긴다")
    void shareWithdrawal_allStrategies_useLedger() {
        stub(StrategyType.INFINITE);
        when(minSeedGuard.minSeed(org.mockito.ArgumentMatchers.any())).thenReturn(new BigDecimal("300"));
        WithdrawCapitalCommand cmd = new WithdrawCapitalCommand(new BigDecimal("100"), 5);

        service.withdraw(strategyId, userId, cmd);

        verify(capitalLedger).withdraw(strategyId, userId, cmd, new BigDecimal("300"));
    }

    @Test
    @DisplayName("VR 인출도 원장 in-place")
    void vr_withdrawal_usesLedger() {
        stub(StrategyType.VR);
        WithdrawCapitalCommand cmd = new WithdrawCapitalCommand(null, 5);

        service.withdraw(strategyId, userId, cmd);

        verify(capitalLedger).withdraw(strategyId, userId, cmd, null);
    }

    @Test
    @DisplayName("인출 금액 자릿수 초과는 시세 조회 전에 거절")
    void withdrawal_rejects_bad_scale() {
        stub(StrategyType.VR);

        assertThatThrownBy(() -> service.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("1.234"), null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("금액은 소수 2자리까지 입력할 수 있습니다.");
        verifyNoInteractions(capitalLedger, minSeedGuard);
    }

    @Test
    @DisplayName("예수금·주식 모두 없으면 amount 필드로 거절")
    void withdrawal_without_amount_and_shares_rejected() {
        stub(StrategyType.PRIVACY);

        FieldRejectedException e = catchThrowableOfType(FieldRejectedException.class,
                () -> service.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, null)));

        assertThat(e.field()).isEqualTo("amount");
        assertThat(e).hasMessage("인출할 예수금 또는 주식을 입력해야 합니다.");
        verifyNoInteractions(capitalLedger, minSeedGuard);
    }
}
