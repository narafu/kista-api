// finance 애그리게이트(가계부) 모듈 — 타입 단위 "api"(app이 쓰는 enum)와 "events"(application.event)만 공개 계약, application.service·adapter는 internal.
@org.springframework.modulith.ApplicationModule(
    id = "finance",
    allowedDependencies = {
        "notify :: api",
        "user :: api",
        "kernel",
        "platform"
    }
)
package com.kista.api.finance;
