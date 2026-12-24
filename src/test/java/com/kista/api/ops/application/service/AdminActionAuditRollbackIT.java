package com.kista.api.ops.application.service;

import com.kista.api.finance.application.service.FinanceCategoryService;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceCategoryCommand;
import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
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

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
// ops 밖 관리자 변경도 감사 기록과 한 트랜잭션이다 — 이벤트를 받은 동기 리스너가 실패하면 시스템 카테고리 등록이 되돌아간다
@Tag("integration")
@SpringBootTest
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB
class AdminActionAuditRollbackIT {

    @Autowired FinanceCategoryService financeCategoryService;
    @Autowired JdbcTemplate jdbcTemplate;
    @MockitoBean AuditLogStore auditLogStore;

    private final String name = "감사IT" + UUID.randomUUID().toString().substring(0, 8);

    @AfterEach
    void tearDown() {
        jdbcTemplate.update("DELETE FROM finance.finance_categories WHERE name = ?", name);
    }

    @Test
    void 감사_기록이_실패하면_시스템_카테고리_등록도_되돌린다() {
        doThrow(new IllegalStateException("감사 저장 실패")).when(auditLogStore).log(any(), any(), any(), any(), any());

        assertThatThrownBy(() -> financeCategoryService.createSystem(UUID.randomUUID(),
                new FinanceCategoryCommand(null, FinanceCategory.Type.EXPENSE, name, 10))).hasMessage("감사 저장 실패");

        assertThat(jdbcTemplate.queryForObject("SELECT count(*) FROM finance.finance_categories WHERE name = ?", Integer.class, name)).isZero();
    }
}
