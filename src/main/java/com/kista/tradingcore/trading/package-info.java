// trading 실행 엔진(주문/사이클 실행 이력/주문생성 전략 계열) 모듈 — 타입 단위 "api"(서비스·스케쥴러·바깥이 쓰는 포트와 값)와 "events"(application.event) 2개 NamedInterface 공개, application.service·adapter.out.*은 internal. 통계·백테스트는 stats 모듈로 분리됐다. 매매 알림 문구는 adapter/out/notify가 정하고 발송은 api.notify가 한다.
@org.springframework.modulith.ApplicationModule(
    id = "trading",
    allowedDependencies = {
        "account :: api",
        "account :: events",
        "broker :: api",
        "calendar :: api",
        "matching :: kernel",
        "privacy :: api",
        "contract",
        "kernel",
        "platform"
    }
)
package com.kista.tradingcore.trading;
