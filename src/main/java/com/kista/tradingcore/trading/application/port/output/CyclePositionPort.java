package com.kista.tradingcore.trading.application.port.output;

import org.springframework.modulith.NamedInterface;
import com.kista.tradingcore.trading.domain.model.CycleHistoryQuery;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.CyclePositionHistoryEntry;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

// 다른 모듈(stats·ops)이 읽는 메서드만 공개한다 — trading 안에서는 CyclePositionStore를 직접 쓴다
@NamedInterface("api")
public interface CyclePositionPort {
    // 여러 사이클의 최신 포지션 배치 조회 (목록 조회 N+1 방지) — cycleId 기준 최신 1건씩
    Map<UUID, CyclePosition> findLatestByCycleIds(Collection<UUID> cycleIds);

    // 사용자 스코프 스냅샷 범위 조회 (통계 equity curve용) — created_at 오름차순
    List<CyclePosition> findByUserAndRange(UUID userId, Instant from, Instant to);

    // 사이클 ID 목록 스코프 범위 조회 (통계 equity curve type 필터용 — 이미 알고 있는 cycleIds로 DB 조회 자체를 좁힘) — created_at 오름차순
    List<CyclePosition> findByCycleIdsAndRange(Set<UUID> cycleIds, Instant from, Instant to);

    // 개별 전략 스코프 월별 수익률 계산용 — created_at 오름차순
    List<CyclePosition> findByStrategyAndRange(UUID strategyId, Instant from, Instant to);

    // keyset 페이지 조회 (created_at DESC, id DESC) — query.limit건 반환 (hasMore 판단용으로 size+1 전달)
    List<CyclePositionHistoryEntry> findByAccountIdWithCursor(UUID accountId, CycleHistoryQuery query);
}
