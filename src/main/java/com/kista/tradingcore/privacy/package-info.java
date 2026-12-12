// privacy 애그리게이트(FIDA 기준 매매표 — PRIVACY 전략의 전역 SSOT 매매 계획) 모듈 — "events"(application.event)와 타입 단위 "api"(PrivacyService·PrivacyTradeValidationService·PrivacyDates)만
// 공개 계약, application.service·adapter는 internal.
@org.springframework.modulith.ApplicationModule(
    id = "privacy",
    allowedDependencies = {
        "matching :: kernel",
        "contract",
        "kernel",
        "platform"
    }
)
package com.kista.tradingcore.privacy;
