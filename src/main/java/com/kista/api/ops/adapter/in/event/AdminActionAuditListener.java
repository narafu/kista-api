package com.kista.api.ops.adapter.in.event;

import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.api.ops.application.event.AdminActionPerformedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

// ops 밖 관리자 행위(AdminActionPerformedEvent)를 감사 로그로 남긴다.
// 동기 @EventListener — 스케쥴러 트리거처럼 발행 지점이 트랜잭션 밖이면 @TransactionalEventListener는 이벤트를 버린다.
// 발행 쪽 트랜잭션이 있으면 합류하고, 없으면 여기서 연다
@Component
@RequiredArgsConstructor
class AdminActionAuditListener {

    private final AuditLogStore auditLogStore; // 감사 로그 기록

    @EventListener
    @Transactional
    void on(AdminActionPerformedEvent event) {
        auditLogStore.log(event.adminId(), event.action(), event.targetType(), event.targetId(), event.payload());
    }
}
