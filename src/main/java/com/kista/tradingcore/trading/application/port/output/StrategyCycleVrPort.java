package com.kista.tradingcore.trading.application.port.output;

import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.trading.domain.model.VrRolloverHoldReason;

import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public interface StrategyCycleVrPort {

    // VR 사이클 상세 저장 (upsert — strategy_cycle_id PK 기준)
    StrategyCycleVrDetail save(StrategyCycleVrDetail detail);

    // 롤오버 보류 사유 기록 — 직전 기록과 다르면(처음이거나 사유가 바뀌면) 저장하고 true. 호출측이 사이클 행을 잠근 상태여야 한다
    boolean markRolloverHold(UUID strategyCycleId, VrRolloverHoldReason reason);

    // 사이클 ID 기준 단건 조회
    Optional<StrategyCycleVrDetail> findByCycleId(UUID strategyCycleId);

    // 여러 사이클의 VR 상세 배치 조회 (목록 조회 N+1 방지) — PK(strategyCycleId) IN 조회
    Map<UUID, StrategyCycleVrDetail> findByCycleIds(Collection<UUID> cycleIds);
}
