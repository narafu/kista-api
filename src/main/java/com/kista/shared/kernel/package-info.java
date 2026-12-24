// 여러 애그리게이트가 합의한 전역 공용 어휘(ubiquitous vocabulary) — DDD Shared Kernel과 유사.
// outbound reference 0이면 담을 수 있다: 도메인 값 타입(enum: Strategy*/Order*/Dca*/Broker/Currency/Notification* 등) + 수량 유틸(Quantities).
// 남은 이유는 의존 방향이다 — matching·contract 가드가 kernel만 참조하게 허용하고, Broker는 StrategyType 등이 필드로 쓰며,
// Notification*은 tradingcore가 참조해 api로 옮길 수 없다. 나머지(시간·마스킹 유틸, 정책 record, 상태 enum)는 원 소유 모듈로 이동했다.
// 프로세스 간 통합 이벤트(UserDeletedEvent/WithdrawnUserPurgeEvent/AppErrorRaisedEvent)는 EPR FQCN 때문에 남긴다.
// 알림 발송 요청(UserNotificationRequestedEvent/AdminNotificationRequestedEvent)은 업무 모듈이 api.notify를 모르고 발행하도록 여기 둔다.
// 포트 인터페이스는 두지 않는다 — 포트는 그것을 필요로 하는 모듈이 소유한다(과거 shared.kernel.port는 폐지됨).
// 이 패키지가 다른 모듈을 참조하는 순간 shared.kernel 전제가 깨진다.
@org.springframework.modulith.ApplicationModule(
    id = "kernel",
    type = org.springframework.modulith.ApplicationModule.Type.OPEN
)
package com.kista.shared.kernel;
