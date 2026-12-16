package com.kista.tradingcore.stats.domain.model;

import java.math.BigDecimal;
import java.time.Instant;
import org.springframework.modulith.NamedInterface;

// 공포탐욕지수 시점 값 1건 — observedAt 시각에 확인된 값(0~100)
@NamedInterface("api")
public record FearGreedReading(Instant observedAt, BigDecimal value) {}
