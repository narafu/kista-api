// trading 통계·백테스트 모듈 — trading 핵심(주문/사이클 실행 이력)의 공개 계약("api"·"events")만 읽는 조회 전용 소비자라 trading은 이 모듈을 모른다(단방향).
// 타입 단위 "api"(InvestmentPointsQueryService·PortfolioService·ReturnMetrics)만 공개, 나머지 application.service·adapter는 internal.
@org.springframework.modulith.ApplicationModule(
    id = "stats",
    allowedDependencies = {
        "account :: api",
        "broker :: api",
        "calendar :: api",
        "matching :: kernel",
        "privacy :: api",
        "trading :: api",
        "trading :: events",
        "kernel",
        "platform"
    }
)
package com.kista.tradingcore.stats;
