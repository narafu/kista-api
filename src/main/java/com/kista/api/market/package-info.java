// market 애그리게이트(공포탐욕지수) 모듈 — "events"(application.event)만 공개 계약, application.service·adapter는 internal.
// 미국 시장 휴장일 캘린더는 com.kista.tradingcore.calendar로 분리됨.
@org.springframework.modulith.ApplicationModule(
    id = "market",
    allowedDependencies = {
        "broker :: api",
        "calendar :: api",
        "matching :: kernel",
        "notify :: api",
        "stats :: api",
        "kernel",
        "platform"
    }
)
package com.kista.api.market;
