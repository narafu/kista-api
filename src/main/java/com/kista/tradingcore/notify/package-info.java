// trading 매매 알림 모듈(순수 리스너 sink) — trading·privacy·account·calendar가 발행하는 이벤트를 구독해 문구를 정하고 발송 요청 이벤트(api.notify가 발송)를 발행한다. 체결 SSE만 Redis Pub/Sub로 직접 보낸다. trading은 이 모듈을 모른다(단방향).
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
