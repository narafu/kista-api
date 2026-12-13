// broker 애그리게이트(Meritz/Toss/Mock 증권사 API 연동) 모듈 — 타입 단위 "api" 하나만 공개(바깥이 쓰는 포트·BrokerCallGuard·BrokerConnectionTesters·공용 시세 MarketDataClient·공용 환율 FrankfurterExchangeRateClient·벤더 중립 값 객체), 그 밖의 adapter와 domain.model.toss(벤더 전용 모델)는 internal.
@org.springframework.modulith.ApplicationModule(
    id = "broker",
    allowedDependencies = {
        "calendar :: api",
        "kernel",
        "platform"
    }
)
package com.kista.tradingcore.broker;
