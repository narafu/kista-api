package com.kista.api.benchmark.domain.model;

import com.kista.shared.kernel.Currency;

import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;

// 벤치마크 비교 요청 — 검증을 이 한 곳에서 끝낸다. 값이 같으면 같은 결과라 그대로 캐시 키로 쓴다.
// currency는 PORTFOLIO 합산 통화이고 STRATEGY는 전략 계좌 통화를 쓰므로 무시된다. from/to null은 전체 구간.
public record BenchmarkComparisonCommand(
        UUID userId,
        BenchmarkScope scope,
        UUID strategyId,     // STRATEGY일 때만, PORTFOLIO면 null
        Currency currency,
        BenchmarkTarget target,
        LocalDate from,
        LocalDate to
) {
    public BenchmarkComparisonCommand {
        Objects.requireNonNull(userId, "userId");
        if (scope == null) {
            throw new IllegalArgumentException("비교 범위는 필수입니다.");
        }
        if (scope == BenchmarkScope.STRATEGY && strategyId == null) {
            throw new IllegalArgumentException("전략 비교에는 전략을 지정해야 합니다.");
        }
        if (scope == BenchmarkScope.PORTFOLIO && strategyId != null) {
            throw new IllegalArgumentException("포트폴리오 비교에는 전략을 지정할 수 없습니다.");
        }
        Objects.requireNonNull(currency, "currency");
        Objects.requireNonNull(target, "target");
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("시작일은 종료일 이후일 수 없습니다.");
        }
    }
}
