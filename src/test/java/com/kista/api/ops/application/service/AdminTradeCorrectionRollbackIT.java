package com.kista.api.ops.application.service;

import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.api.ops.domain.model.TradeCorrectionRequest;
import com.kista.tradingcore.trading.application.service.ManualTradeCorrectionService;
import com.kista.tradingcore.trading.domain.model.ManualTradeCorrectionResult;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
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
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
// 감사 기록이 실패하면 보정 쓰기도 되돌아간다 — 보정 서비스는 대역이 같은 연결로 행 하나를 써 트랜잭션 경계만 본다
@Tag("integration")
@SpringBootTest
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB
class AdminTradeCorrectionRollbackIT {

    @Autowired AdminTradeCorrectionService service;
    @Autowired JdbcTemplate jdbcTemplate;
    @MockitoBean ManualTradeCorrectionService manualTradeCorrectionService;
    @MockitoBean AuditLogStore auditLogStore;

    private final UUID probeId = UUID.randomUUID(); // 보정 쓰기를 대신하는 행

    @AfterEach
    void tearDown() {
        jdbcTemplate.update("DELETE FROM public.audit_logs WHERE id = ?", probeId);
    }

    @Test
    void 감사_기록이_실패하면_보정도_되돌린다() {
        when(manualTradeCorrectionService.correctManualFills(any())).thenAnswer(inv -> {
            jdbcTemplate.update("INSERT INTO public.audit_logs (id, action) VALUES (?, 'PROBE')", probeId);
            return new ManualTradeCorrectionResult(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), 0,
                    BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, StrategyStatus.ACTIVE, false, null);
        });
        doThrow(new IllegalStateException("감사 저장 실패")).when(auditLogStore).log(any(), any(), any(), any(), any());

        assertThatThrownBy(() -> service.correctManualFills(UUID.randomUUID(),
                new TradeCorrectionRequest(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), List.of())))
                .hasMessage("감사 저장 실패");

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM public.audit_logs WHERE id = ?", Integer.class, probeId)).isZero();
    }
}
