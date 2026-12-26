package com.kista.api.ops.application.service;

import static org.mockito.Mockito.when;
import com.kista.api.user.domain.model.AdminNotificationSettings;
import com.kista.api.user.application.port.output.AdminNotificationSettingsPort;
import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.api.ops.domain.model.PrivacyBaseUpdateRequest;
import com.kista.shared.contract.privacy.FidaOrderRequest;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.tradingcore.privacy.application.service.PrivacyService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

// 관리자 기준 매매표 보정의 롤백 — 규칙 위반·감사 실패면 저장이 되돌아가고, 차단 경보는 롤백돼도 관리자에게 간다
@Tag("integration")
@SpringBootTest
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB
class AdminPrivacyTradeRollbackIT {

    private static final LocalDate RELEASE_DATE = LocalDate.of(2097, 6, 3); // 다른 데이터와 겹치지 않는 먼 미래
    private static final UUID ADMIN_ID = UUID.randomUUID();

    @Autowired AdminPrivacyTradeService service;
    @Autowired PrivacyService privacyService;
    @Autowired JdbcTemplate jdbcTemplate;
    @MockitoBean AuditLogStore auditLogStore;
    @MockitoBean AdminNotificationSettingsPort adminNotificationSettingsPort; // 관리자 알림을 받을 사람
    @MockitoBean TelegramHttpClient telegramHttpClient; // 관리자 텔레그램 차단·발송 확인

    @AfterEach
    void tearDown() {
        jdbcTemplate.update("DELETE FROM trading_ref.privacy_trade_bases WHERE release_date = ?", RELEASE_DATE);
        jdbcTemplate.update("DELETE FROM public.app_error_logs WHERE message LIKE '%SELL_WITHOUT_HOLDINGS%'");
    }

    @Test
    void 등록이_차단돼_롤백돼도_관리자_경보를_보낸다() {
        when(adminNotificationSettingsPort.findActiveAdmins())
                .thenReturn(List.of(AdminNotificationSettings.defaultFor(ADMIN_ID).withTelegram("token", "chat", "bot")));

        assertThatThrownBy(() -> service.createBase(ADMIN_ID, base(0, sell(1)))).isInstanceOf(IllegalArgumentException.class);

        verify(telegramHttpClient).sendMessage(any(), any(), contains("SELL_WITHOUT_HOLDINGS"), any());
    }

    @Test
    void 규칙에_어긋나는_수정은_저장되지_않는다() {
        UUID baseId = privacyService.executeFidaOrder(base(5, sell(5))).id();

        assertThatThrownBy(() -> service.updateBase(ADMIN_ID, baseId, update(3))).isInstanceOf(IllegalArgumentException.class);

        assertThat(holdings(baseId)).isEqualTo(5);
    }

    @Test
    void 감사_기록이_실패하면_수정도_되돌린다() {
        UUID baseId = privacyService.executeFidaOrder(base(5, sell(5))).id();
        doThrow(new IllegalStateException("감사 저장 실패")).when(auditLogStore).log(any(), any(), any(), any());

        assertThatThrownBy(() -> service.updateBase(ADMIN_ID, baseId, update(9))).hasMessage("감사 저장 실패");

        assertThat(holdings(baseId)).isEqualTo(5);
    }

    private Integer holdings(UUID baseId) {
        return jdbcTemplate.queryForObject("SELECT holdings FROM trading_ref.privacy_trade_bases WHERE id = ?", Integer.class, baseId);
    }

    private static PrivacyBaseUpdateRequest update(int holdings) {
        return new PrivacyBaseUpdateRequest(new BigDecimal("30.00"), BigDecimal.ZERO, new BigDecimal("29.00"), holdings);
    }

    private static FidaOrderRequest base(int holdings, FidaOrderRequest.PlannedOrder... orders) {
        return new FidaOrderRequest(RELEASE_DATE, StrategyTicker.SOXL, new BigDecimal("28.50"), BigDecimal.ZERO, holdings > 0 ? new BigDecimal("29.00") : null, holdings, List.of(orders));
    }

    private static FidaOrderRequest.PlannedOrder sell(int quantity) {
        return new FidaOrderRequest.PlannedOrder(OrderDirection.SELL, OrderType.LOC, quantity, new BigDecimal("30.00"));
    }
}
