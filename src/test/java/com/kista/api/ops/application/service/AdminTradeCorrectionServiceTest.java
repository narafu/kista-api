package com.kista.api.ops.application.service;

import com.kista.api.ops.application.port.output.AuditLogPort;
import com.kista.api.ops.domain.model.TradeCorrectionRequest;
import com.kista.api.ops.domain.model.TradeCorrectionResponse;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.application.service.ManualTradeCorrectionService;
import com.kista.tradingcore.trading.domain.model.ManualTradeCorrectionCommand;
import com.kista.tradingcore.trading.domain.model.ManualTradeCorrectionResult;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// 실제 수동 체결 보정 로직은 trading-core 서비스 — 이 테스트는 위임·응답 변환과 감사 로그 호출만 검증
@ExtendWith(MockitoExtension.class)
class AdminTradeCorrectionServiceTest {

    @Mock ManualTradeCorrectionService manualTradeCorrectionService;
    @Mock AuditLogPort auditLogPort;

    @InjectMocks AdminTradeCorrectionService service;

    private static final UUID ADMIN_ID    = UUID.randomUUID();
    private static final UUID USER_ID     = UUID.randomUUID();
    private static final UUID ACCOUNT_ID  = UUID.randomUUID();
    private static final UUID STRATEGY_ID = UUID.randomUUID();

    @Test
    void correctManualFills_요청을_서비스_command로_바꿔_전달하고_응답을_되돌리고_감사로그를_남긴다() {
        TradeCorrectionRequest command = new TradeCorrectionRequest(
                USER_ID, ACCOUNT_ID, STRATEGY_ID,
                List.of(new TradeCorrectionRequest.Fill(
                        LocalDate.of(2026, 7, 1), OrderDirection.SELL, BigDecimal.valueOf(2),
                        new BigDecimal("267.37"), "MANUAL-1", "manual correction")));
        ManualTradeCorrectionResult result = new ManualTradeCorrectionResult(
                USER_ID, ACCOUNT_ID, STRATEGY_ID, 1, new BigDecimal("3"),
                new BigDecimal("266.65"), new BigDecimal("7200.05"),
                StrategyStatus.PAUSED, true, LocalDate.of(2026, 7, 1));
        when(manualTradeCorrectionService.correctManualFills(any())).thenReturn(result);

        TradeCorrectionResponse response = service.correctManualFills(ADMIN_ID, command);

        ArgumentCaptor<ManualTradeCorrectionCommand> captor = ArgumentCaptor.forClass(ManualTradeCorrectionCommand.class);
        verify(manualTradeCorrectionService).correctManualFills(captor.capture());
        ManualTradeCorrectionCommand sent = captor.getValue();
        assertThat(sent.userId()).isEqualTo(USER_ID);
        assertThat(sent.accountId()).isEqualTo(ACCOUNT_ID);
        assertThat(sent.strategyId()).isEqualTo(STRATEGY_ID);
        assertThat(sent.fills()).hasSize(1);
        ManualTradeCorrectionCommand.Fill fill = sent.fills().getFirst();
        assertThat(fill.tradeDate()).isEqualTo(LocalDate.of(2026, 7, 1));
        assertThat(fill.direction()).isEqualTo(OrderDirection.SELL);
        assertThat(fill.quantity()).isEqualByComparingTo("2");
        assertThat(fill.price()).isEqualByComparingTo("267.37");
        assertThat(fill.externalOrderId()).isEqualTo("MANUAL-1");
        assertThat(fill.memo()).isEqualTo("manual correction");

        assertThat(response.finalHoldings()).isEqualByComparingTo("3");
        assertThat(response.finalAvgPrice()).isEqualByComparingTo("266.65");
        assertThat(response.finalDeposit()).isEqualByComparingTo("7200.05");
        assertThat(response.processedCount()).isEqualTo(1);
        assertThat(response.strategyStatus()).isEqualTo(StrategyStatus.PAUSED);
        assertThat(response.cycleEnded()).isTrue();
        assertThat(response.cycleEndDate()).isEqualTo(LocalDate.of(2026, 7, 1));

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(auditLogPort).log(eq(ADMIN_ID), eq("TRADE_MANUAL_CORRECTION"), eq("STRATEGY"), eq(STRATEGY_ID), payload.capture());
        // 체결 명세의 메모·외부 주문번호까지 감사 로그에 남는다
        assertThat(payload.getValue().get("fillDetails").toString()).contains("manual correction", "MANUAL-1");
    }

    // 보정과 감사 기록을 한 트랜잭션으로 묶는다 — 감사 기록 실패가 보정을 되돌려야 기록 없는 원장 변경이 남지 않는다
    @Test
    void 보정과_감사기록이_같은_트랜잭션에서_실행된다() {
        assertThat(AdminTradeCorrectionService.class.isAnnotationPresent(
                org.springframework.transaction.annotation.Transactional.class)).isTrue();
    }
}
