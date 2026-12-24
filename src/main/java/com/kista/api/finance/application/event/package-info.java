// finance 모듈의 공개 계약 일부 — FinanceRegistrationReminderDueEvent. finance 자신의 FinanceReminderChannelNotifier가 @EventListener로 구독한다
// (CLOSED↔CLOSED 모듈 간 이벤트 교차, market/benchmark의 event 패키지와 동일 패턴). "events" 이름으로 공개된다.
@org.springframework.modulith.NamedInterface("events")
package com.kista.api.finance.application.event;
