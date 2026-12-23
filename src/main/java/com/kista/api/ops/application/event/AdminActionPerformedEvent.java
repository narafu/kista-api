package com.kista.api.ops.application.event;

import org.jspecify.annotations.Nullable;

import java.util.Map;
import java.util.UUID;

// ops 밖에서 일어난 관리자 행위 1건 — ops AdminActionAuditListener가 audit_logs에 남긴다.
// 앱셸(app)은 application.service에 의존하지 않는 inbound sink라 감사 포트·서비스 대신 이 이벤트로 넘긴다.
// 동기 @EventListener로 받으므로 발행 지점에 트랜잭션이 있으면 같은 트랜잭션에 기록된다
public record AdminActionPerformedEvent(
        UUID adminId,                              // 행위자 관리자
        String action,                             // 감사 액션 코드 (예: SCHEDULER_TRIGGER)
        String targetType,                         // 대상 종류 (예: SCHEDULER, FINANCE_CATEGORY)
        @Nullable UUID targetId,                   // 대상 id — 스케쥴러처럼 행이 없는 대상은 null
        @Nullable Map<String, Object> payload      // 액션 메타데이터
) {
}
