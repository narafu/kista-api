package com.kista.api.ops.adapter.in.event;

import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.api.ops.domain.model.AuditAction;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.application.event.UserSeedPromotedEvent;
import com.kista.shared.platform.event.DurableEventListener;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;

// ADMIN_KAKAO_IDS seed 자동 승격을 관리자 화면 역할 변경과 같은 감사 로그(USER_ROLE_CHANGE)로 남긴다 — 행위자는 사람이 아니라 seed
@Component
@RequiredArgsConstructor
class UserSeedPromotedAuditListener {

    private static final String SEED_ACTOR = "ADMIN_SEED"; // 환경변수 seed 경로 행위자 표기 (admin_id는 null)

    private final AuditLogStore auditLogStore; // 감사 로그 기록

    // AFTER_COMMIT 시점엔 발행 트랜잭션이 이미 커밋돼 REQUIRED 저장이 합류만 하고 반영되지 않는다 — 새 트랜잭션으로 연다
    @DurableEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    void on(UserSeedPromotedEvent event) {
        auditLogStore.log(null, AuditAction.USER_ROLE_CHANGE, event.userId(),
                Map.of("newRole", UserRole.ADMIN.name(), "actor", SEED_ACTOR));
    }
}
