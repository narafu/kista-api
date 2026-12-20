package com.kista.api.benchmark.domain.model;

import com.kista.shared.kernel.Currency;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.modulith.NamedInterface;

@Getter
@RequiredArgsConstructor
@NamedInterface("api")
public enum BenchmarkAssetType {
    HOUSING("주택", Currency.KRW), // 주택 가격 벤치마크 — KB Land 지수는 원화
    ETF("ETF", Currency.USD);      // ETF 벤치마크 — 미국 상장 종가는 달러

    private final String label;       // 한국어 표시 이름 (메타 번들)
    private final Currency currency;  // 벤치마크 시세 통화 — 투자 쪽과 환율 변환 없이 현지 통화로 비교한다
}
