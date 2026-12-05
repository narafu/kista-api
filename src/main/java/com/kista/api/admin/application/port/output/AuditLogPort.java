package com.kista.api.admin.application.port.output;

import com.kista.api.admin.domain.model.AuditLog;
import com.kista.shared.platform.page.InstantKeyset;
import com.kista.shared.platform.time.KstDateRange;
import org.jspecify.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface AuditLogPort {
    // 감사 로그 기록 (adminId 기준, payload는 action 관련 메타데이터)
    void log(UUID adminId, String action, String targetType, UUID targetId, Map<String, Object> payload);
    // id로 단건 조회
    AuditLog findById(UUID id);
    // 기간 keyset 조회 (created_at DESC, id DESC) — limit은 hasMore 판정용 size+1
    List<AuditLog> findPage(KstDateRange range, @Nullable InstantKeyset after, int limit);
}
