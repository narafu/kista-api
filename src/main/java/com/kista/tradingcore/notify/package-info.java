// trading 매매 알림 모듈(순수 리스너·게이트웨이 sink) — trading·privacy·account·calendar가 발행하는 이벤트를 구독해 텔레그램·FCM·Redis Pub/Sub로 내보낸다. trading은 이 모듈을 모른다(단방향).
// NamedInterface 없음(외부 소비자 0). ID는 api.notify와 겹치지 않게 trading-notify(한 애플리케이션 모델).
@org.springframework.modulith.ApplicationModule(
    id = "trading-notify",
    allowedDependencies = {
        "account :: events",
        "calendar :: events",
        "privacy :: events",
        "trading :: api",
        "trading :: events",
        "contract",
        "kernel",
        "platform"
    }
)
package com.kista.tradingcore.notify;
