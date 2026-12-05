package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import com.kista.tradingcore.trading.domain.model.InjectCapitalCommand;
import com.kista.tradingcore.trading.domain.model.ReconfigureVrCommand;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycleSeedType;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.domain.model.WithdrawCapitalCommand;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// CapitalAdjustmentService 진입 분기 — VR은 재설정 위임, 그 외는 원장 서비스
@ExtendWith(MockitoExtension.class)
class CapitalAdjustmentServiceTest {

    @Mock StrategyPort strategyPort;
    @Mock AccountPort accountPort;
    @Mock InfiniteMinSeedGuard minSeedGuard;
    @Mock CapitalLedgerService capitalLedger;
    @Mock VrReconfigureService vrReconfigure;

    CapitalAdjustmentService service;

    private final UUID strategyId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new CapitalAdjustmentService(strategyPort, accountPort, minSeedGuard, capitalLedger, vrReconfigure);
    }

    private void stub(StrategyType type) {
        StrategyTicker ticker = type == StrategyType.VR ? StrategyTicker.TQQQ : StrategyTicker.SOXL;
        when(strategyPort.findByIdOrThrow(strategyId)).thenReturn(
                new Strategy(strategyId, accountId, type, StrategyStatus.ACTIVE, ticker, StrategyCycleSeedType.NONE));
        Account account = TradingFixtures.stockAccount(accountId, userId);
        when(accountPort.requireOwnedAccount(accountId, userId)).thenReturn(account);
    }

    @Test
    void vr_injection_delegates_to_reconfigure() {
        stub(StrategyType.VR);
        InjectCapitalCommand cmd = new InjectCapitalCommand(new BigDecimal("500"), 10, new BigDecimal("45.50"));

        service.inject(strategyId, userId, cmd);

        verify(vrReconfigure).reconfigure(strategyId, userId, ReconfigureVrCommand.ofInjection(cmd));
        verifyNoInteractions(capitalLedger);
    }

    @Test
    void non_vr_injection_uses_ledger() {
        stub(StrategyType.INFINITE);
        InjectCapitalCommand cmd = new InjectCapitalCommand(new BigDecimal("500"), null, null);

        service.inject(strategyId, userId, cmd);

        verify(capitalLedger).inject(strategyId, userId, cmd);
        verifyNoInteractions(vrReconfigure);
    }

    @Test
    void vr_injection_needs_something() {
        stub(StrategyType.VR);

        assertThatThrownBy(() -> service.inject(strategyId, userId, new InjectCapitalCommand(null, null, null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("추가할 예수금 또는 주식을 입력해야 합니다.");
        verifyNoInteractions(vrReconfigure, capitalLedger);
    }

    @Test
    void vr_withdrawal_delegates_to_reconfigure() {
        stub(StrategyType.VR);
        WithdrawCapitalCommand cmd = new WithdrawCapitalCommand(null, 5);

        service.withdraw(strategyId, userId, cmd);

        verify(vrReconfigure).reconfigure(strategyId, userId, ReconfigureVrCommand.ofWithdrawal(cmd));
        verifyNoInteractions(minSeedGuard, capitalLedger);
    }

    @Test
    void vr_withdrawal_rejects_bad_scale() {
        stub(StrategyType.VR);

        assertThatThrownBy(() -> service.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("1.234"), null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("금액은 소수 2자리까지 입력할 수 있습니다.");
        verifyNoInteractions(vrReconfigure);
    }

    @Test
    void withdrawal_without_amount_and_shares_rejected() {
        stub(StrategyType.VR);

        FieldRejectedException e = catchThrowableOfType(FieldRejectedException.class,
                () -> service.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, null)));

        assertThat(e.field()).isEqualTo("amount");
        assertThat(e).hasMessage("인출 금액은 필수입니다.");
        verify(vrReconfigure, never()).reconfigure(any(), any(), any());
    }

    @Test
    void non_vr_withdrawal_with_shares_rejected() {
        stub(StrategyType.INFINITE);

        FieldRejectedException e = catchThrowableOfType(FieldRejectedException.class,
                () -> service.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("100"), 5)));

        assertThat(e.field()).isEqualTo("shares");
        assertThat(e).hasMessage("주식 인출은 VR 전략만 지원합니다.");
        verifyNoInteractions(minSeedGuard, capitalLedger, vrReconfigure);
    }

    @Test
    void vr_withdrawal_rejection_field_is_remapped_to_request_field() {
        stub(StrategyType.VR);
        org.mockito.Mockito.doThrow(new FieldRejectedException("withdrawShares", "투자금 인출 주식 수는 보유 수량(10)을 초과할 수 없습니다."))
                .when(vrReconfigure).reconfigure(any(), any(), any());

        FieldRejectedException e = catchThrowableOfType(FieldRejectedException.class,
                () -> service.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 99)));

        assertThat(e.field()).isEqualTo("shares");
        assertThat(e).hasMessage("투자금 인출 주식 수는 보유 수량(10)을 초과할 수 없습니다.");
    }

    @Test
    void vr_injection_sharePrice_rejection_field_is_remapped() {
        stub(StrategyType.VR);
        org.mockito.Mockito.doThrow(new FieldRejectedException("injectSharePrice", "투자금 추가 주식의 매수단가는 0보다 커야 합니다."))
                .when(vrReconfigure).reconfigure(any(), any(), any());

        FieldRejectedException e = catchThrowableOfType(FieldRejectedException.class,
                () -> service.inject(strategyId, userId, new InjectCapitalCommand(null, 10, new BigDecimal("45.50"))));

        assertThat(e.field()).isEqualTo("sharePrice");
    }

    @Test
    void vr_injection_pair_mismatch_is_attributed_to_sharePrice() {
        stub(StrategyType.VR);

        FieldRejectedException e = catchThrowableOfType(FieldRejectedException.class,
                () -> service.inject(strategyId, userId, new InjectCapitalCommand(null, 10, null)));

        assertThat(e.field()).isEqualTo("sharePrice");
        verifyNoInteractions(vrReconfigure);
    }
}
