package com.kista.api.ops.application.port.output;

import com.kista.api.ops.domain.model.AppErrorLog;
import com.kista.shared.platform.page.InstantKeyset;
import com.kista.shared.platform.time.KstDateRange;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public interface AppErrorLogPort {
    // 오류 로그 DB 저장 — 서버 예외(AppErrorRaisedEvent)·클라이언트(UI) 오류 리포트 공용
    // 계약: 저장 자체가 실패해도 이 메서드는 예외를 던지지 않는다(구현체가 격리 책임을 짐) — 호출부에서 별도 try/catch 불필요
    void save(String errorType, String message, String stackTrace, Map<String, String> context);
    // 미처리 건 기간 keyset 조회 (created_at DESC, id DESC) — limit은 hasMore 판정용 size+1
    List<AppErrorLog> findPage(KstDateRange range, @Nullable InstantKeyset after, int limit);
    // 처리 완료 표시 — resolved_at 설정(목록에서 제외), 없으면 NoSuchElementException
    void resolve(UUID id);
    // resolvedBefore 전에 처리된 행과 createdBefore 전에 생긴 행을 하드 삭제한다 — 반환: error_type별 지운 건수
    Map<String, Long> deleteExpired(Instant resolvedBefore, Instant createdBefore);
}
