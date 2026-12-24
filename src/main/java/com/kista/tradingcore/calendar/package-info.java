// calendar 애그리게이트(미국 시장 휴장일·거래일 계산) 모듈 — 타입 단위 "api"(SessionTradeDates·거래일 값 타입, MarketCalendarPort는 propagate)와 "events"(MarketCalendarChangedEvent — trading-notify가 소비)만 공개 계약, 나머지 service·adapter는 internal.
// trading의 유일한 market 계열 의존이 이 모듈로 좁혀진다("api").
@org.springframework.modulith.ApplicationModule(
    id = "calendar",
    allowedDependencies = {
        "platform"
    }
)
package com.kista.tradingcore.calendar;
