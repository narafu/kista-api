// notify 애그리게이트(Telegram/FCM 알림 발송) 모듈 — 공개 NamedInterface 없음: 다른 모듈은 kernel의 UserNotificationRequestedEvent·AdminNotificationRequestedEvent를 발행한다. SSE의 wire 타입은 com.kista.shared.contract(TradeEventMessage)를 그대로 쓴다 — 얇은 게이트웨이 모듈.
@org.springframework.modulith.ApplicationModule(
    id = "notify",
    allowedDependencies = {
        "user :: api",
        "user :: events",
        "contract",
        "kernel",
        "platform"
    }
)
package com.kista.api.notify;
