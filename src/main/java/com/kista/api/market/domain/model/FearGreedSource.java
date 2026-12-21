package com.kista.api.market.domain.model;

// 공포탐욕지수 출처 — CNN은 DB 스냅샷(수집·DCA 백테스트), CRYPTO는 alternative.me 직접 조회(대시보드 전용). DB source 컬럼은 @Enumerated(STRING)
public enum FearGreedSource {
    CNN,
    CRYPTO
}
