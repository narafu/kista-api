package com.kista.api.ops.application.service;

import com.kista.api.ops.domain.model.PrivacyBaseCreateResult;
import com.kista.api.ops.application.port.output.AuditLogPort;
import com.kista.shared.contract.privacy.FidaOrderRequest;
import com.kista.api.ops.domain.model.PrivacyBaseUpdateRequest;
import com.kista.api.ops.domain.model.PrivacyOrderAddRequest;
import com.kista.api.ops.domain.model.PrivacyOrderUpdateRequest;
import com.kista.api.ops.domain.model.PrivacyTradeBaseResponse;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.privacy.application.service.PrivacyService;
import com.kista.tradingcore.privacy.domain.model.PrivacyBaseUpdateCommand;
import com.kista.tradingcore.privacy.domain.model.PrivacyOrderAddCommand;
import com.kista.tradingcore.privacy.domain.model.PrivacyOrderUpdateCommand;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBaseView;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeSaveResult;
import com.kista.shared.kernel.StrategyTicker;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// trading-core PrivacyService·PrivacyTradePort 직접 호출 + 감사 로그 검증(저장/보정 로직은 trading-core 소유)
@ExtendWith(MockitoExtension.class)
class AdminPrivacyTradeServiceTest {

    @Mock PrivacyService privacyService;
    @Mock PrivacyTradePort privacyTradePort;
    @Mock AuditLogPort auditLogPort;

    @InjectMocks AdminPrivacyTradeService service;

    private static final UUID ADMIN_ID = UUID.randomUUID();
    private static final UUID BASE_ID = UUID.randomUUID();
    private static final UUID ORDER_ID = UUID.randomUUID();

    private static PrivacyTradeBaseView view(BigDecimal start, BigDecimal pnl, BigDecimal avg, int holdings) {
        return new PrivacyTradeBaseView(BASE_ID, LocalDate.of(2026, 6, 10), "SOXL", start, pnl, avg, holdings, List.of());
    }

    @Test
    void createBase_서비스에_위임하고_결과와_감사로그를_남긴다() {
        FidaOrderRequest command = new FidaOrderRequest(LocalDate.of(2026, 6, 10), StrategyTicker.SOXL,
                new BigDecimal("28.50"), BigDecimal.ZERO, null, 0, List.of());
        PrivacyTradeBaseView view = view(new BigDecimal("28.50"), BigDecimal.ZERO, null, 0);
        when(privacyService.executeFidaOrder(command)).thenReturn(new PrivacyTradeSaveResult(BASE_ID, true));
        when(privacyTradePort.findByIdOrThrow(BASE_ID)).thenReturn(view);

        PrivacyBaseCreateResult result = service.createBase(ADMIN_ID, command);

        assertThat(result.view()).isEqualTo(PrivacyTradeBaseResponse.from(view));
        assertThat(result.created()).isTrue();
        verify(auditLogPort).log(eq(ADMIN_ID), eq("PRIVACY_BASE_CREATE"), eq("PRIVACY_TRADE_BASE"), eq(BASE_ID), any());
    }

    @Test
    void updateBase_서비스에_위임하고_감사로그를_남긴다() {
        PrivacyBaseUpdateRequest command = new PrivacyBaseUpdateRequest(
                new BigDecimal("30.00"), new BigDecimal("5.00"), new BigDecimal("29.00"), 100);
        PrivacyTradeBaseView view = view(new BigDecimal("30.00"), new BigDecimal("5.00"), new BigDecimal("29.00"), 100);
        when(privacyService.updateBase(BASE_ID, new PrivacyBaseUpdateCommand(
                new BigDecimal("30.00"), new BigDecimal("5.00"), new BigDecimal("29.00"), 100))).thenReturn(view);

        PrivacyTradeBaseResponse result = service.updateBase(ADMIN_ID, BASE_ID, command);

        assertThat(result).isEqualTo(PrivacyTradeBaseResponse.from(view));
        verify(auditLogPort).log(eq(ADMIN_ID), eq("PRIVACY_BASE_UPDATE"), eq("PRIVACY_TRADE_BASE"), eq(BASE_ID), any());
    }

    @Test
    void updateOrder_서비스에_위임하고_감사로그를_남긴다() {
        PrivacyOrderUpdateRequest command = new PrivacyOrderUpdateRequest(new BigDecimal("31.00"), 15);
        PrivacyTradeBaseView view = view(new BigDecimal("30.00"), new BigDecimal("5.00"), new BigDecimal("29.00"), 100);
        when(privacyService.updateOrder(BASE_ID, ORDER_ID, new PrivacyOrderUpdateCommand(new BigDecimal("31.00"), 15)))
                .thenReturn(view);

        PrivacyTradeBaseResponse result = service.updateOrder(ADMIN_ID, BASE_ID, ORDER_ID, command);

        assertThat(result).isEqualTo(PrivacyTradeBaseResponse.from(view));
        verify(auditLogPort).log(eq(ADMIN_ID), eq("PRIVACY_ORDER_UPDATE"), eq("PRIVACY_TRADE_BASE_ORDER"), eq(ORDER_ID), any());
    }

    @Test
    void addOrder_삭제_서비스에_위임하고_감사로그를_남긴다() {
        PrivacyOrderAddRequest add = new PrivacyOrderAddRequest(OrderDirection.SELL, OrderType.LOC, new BigDecimal("32.00"), null);
        PrivacyTradeBaseView view = view(new BigDecimal("30.00"), BigDecimal.ZERO, null, 0);
        when(privacyService.addOrder(BASE_ID, new PrivacyOrderAddCommand(OrderDirection.SELL, OrderType.LOC, new BigDecimal("32.00"), null)))
                .thenReturn(view);
        when(privacyService.deleteOrder(BASE_ID, ORDER_ID)).thenReturn(view);

        assertThat(service.addOrder(ADMIN_ID, BASE_ID, add)).isEqualTo(PrivacyTradeBaseResponse.from(view));
        assertThat(service.deleteOrder(ADMIN_ID, BASE_ID, ORDER_ID)).isEqualTo(PrivacyTradeBaseResponse.from(view));

        verify(auditLogPort).log(eq(ADMIN_ID), eq("PRIVACY_ORDER_ADD"), eq("PRIVACY_TRADE_BASE"), eq(BASE_ID), any());
        verify(auditLogPort).log(eq(ADMIN_ID), eq("PRIVACY_ORDER_DELETE"), eq("PRIVACY_TRADE_BASE_ORDER"), eq(ORDER_ID), any());
    }

    // 관리자 등록은 FIDA 계약을 쓰지만 값 하한은 관리자 수정 요청과 같다 — 위반이면 저장 전에 400
    @Test
    void createBase_수정_요청과_같은_하한을_어기면_IAE이고_저장하지_않는다() {
        FidaOrderRequest zeroAvg = new FidaOrderRequest(LocalDate.of(2026, 6, 10), StrategyTicker.SOXL,
                new BigDecimal("28.50"), BigDecimal.ZERO, BigDecimal.ZERO, 0, List.of());
        FidaOrderRequest zeroPrice = new FidaOrderRequest(LocalDate.of(2026, 6, 10), StrategyTicker.SOXL,
                new BigDecimal("28.50"), BigDecimal.ZERO, null, 0,
                List.of(new FidaOrderRequest.PlannedOrder(OrderDirection.BUY, OrderType.LOC, 1, BigDecimal.ZERO)));
        FidaOrderRequest zeroQuantity = new FidaOrderRequest(LocalDate.of(2026, 6, 10), StrategyTicker.SOXL,
                new BigDecimal("28.50"), BigDecimal.ZERO, null, 0,
                List.of(new FidaOrderRequest.PlannedOrder(OrderDirection.BUY, OrderType.LOC, 0, new BigDecimal("28.00"))));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.createBase(ADMIN_ID, zeroAvg))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("평단가");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.createBase(ADMIN_ID, zeroPrice))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("주문 가격");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.createBase(ADMIN_ID, zeroQuantity))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("주문 수량");
        org.mockito.Mockito.verifyNoInteractions(privacyService, auditLogPort);
    }

    // 보정과 감사 기록을 한 트랜잭션으로 — 규칙 위반·감사 실패가 보정을 되돌린다
    @Test
    void 보정과_감사기록이_같은_트랜잭션에서_실행된다() {
        assertThat(AdminPrivacyTradeService.class.isAnnotationPresent(
                org.springframework.transaction.annotation.Transactional.class)).isTrue();
    }
}
