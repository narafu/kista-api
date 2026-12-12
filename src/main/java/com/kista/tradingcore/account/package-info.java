// account 애그리게이트(계좌 자격증명·브로커 연결) 모듈 —
// "events"(application.event)와 타입 단위 "api"(AccountService·ApiKeyExpiry.Status)만 공개 계약, 나머지 application.service·adapter internal.
@org.springframework.modulith.ApplicationModule(
    id = "account",
    allowedDependencies = {
        "broker :: api",
        "kernel",
        "platform"
    }
)
package com.kista.tradingcore.account;
