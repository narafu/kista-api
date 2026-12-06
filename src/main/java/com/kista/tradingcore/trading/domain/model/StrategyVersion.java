package com.kista.tradingcore.trading.domain.model;

import java.time.Instant;
import java.util.UUID;

// 전략 설정 버전 이력 — 현재 버전은 version_no 최대, 옛 버전은 자기 사이클이 계속 가리킨다
public record StrategyVersion(
        UUID id,               // PK
        UUID strategyId,       // FK → strategy.id
        int versionNo,         // 전략 내 버전 번호
        Instant createdAt      // 생성 시각
) {}
