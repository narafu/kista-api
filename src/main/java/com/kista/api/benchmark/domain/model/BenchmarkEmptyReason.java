package com.kista.api.benchmark.domain.model;

// 비교 결과가 비는 이유 — kista-ui가 문구를 고른다
public enum BenchmarkEmptyReason {
    NO_INVESTMENT_DATA,  // 기간 안에 투자 지수 시점이 없다
    INSUFFICIENT_OVERLAP // 투자와 벤치마크가 함께 값을 가진 시점이 2개 미만이다
}
