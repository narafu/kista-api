package com.kista.tradingcore.trading.application.port.output;

import org.springframework.modulith.NamedInterface;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCyclePageQuery;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

// 다른 모듈(stats·ops)이 읽는 메서드만 공개한다 — trading 안에서는 StrategyCycleStore를 직접 쓴다
@NamedInterface("api")
public interface StrategyCyclePort {
    // 여러 전략의 전체 사이클 배치 조회 (통계용) — createdAt 오름차순
    List<StrategyCycle> findByStrategyIds(Collection<UUID> strategyIds);

    // 사용자 사이클 성과 목록 keyset 페이지 (created_at DESC, id DESC) — 본인 계좌의 비삭제 전략·사이클만, 필터 AND 적용
    List<StrategyCycle> findPageByUser(StrategyCyclePageQuery query);

    // 여러 사이클의 투자금 변경 이력 — occurredAt 오름차순, 빈 입력이면 DB 조회 없이 빈 목록
    List<CycleCapitalEvent> findCapitalEvents(Collection<UUID> cycleIds);
}
