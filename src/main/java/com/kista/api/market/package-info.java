// market 애그리게이트(공포탐욕지수) 모듈 — 공개 계약 없음(바깥 소비자 없음), application.service·adapter는 internal.
// 수집 실패 알림은 스케쥴러 골격(SchedulerJobRunner) FAILED 알림 하나로 한다.
// 미국 시장 휴장일 캘린더는 com.kista.tradingcore.calendar로 분리됨.
@org.springframework.modulith.ApplicationModule(
    id = "market",
    allowedDependencies = {
        "broker :: api",
        "calendar :: api",
        "matching :: kernel",
        "stats :: api",
        "trading :: api",
        "kernel",
        "platform"
    }
)
package com.kista.api.market;
