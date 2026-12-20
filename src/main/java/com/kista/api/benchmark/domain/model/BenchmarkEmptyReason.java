package com.kista.api.benchmark.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.modulith.NamedInterface;

// 비교 결과가 비는 이유 — 메타 번들(benchmarkEmptyReasons)로 라벨과 함께 내려가 kista-ui가 문구를 고른다
@Getter
@RequiredArgsConstructor
@NamedInterface("api")
public enum BenchmarkEmptyReason {
    NO_INVESTMENT_DATA("기간 안에 투자 기록이 없습니다"),             // 기간 안에 투자 지수 시점이 없다
    INSUFFICIENT_OVERLAP("투자와 벤치마크가 겹치는 시점이 부족합니다"); // 함께 값을 가진 시점이 2개 미만이다

    private final String label; // 한국어 표시 문구 (메타 번들)
}
