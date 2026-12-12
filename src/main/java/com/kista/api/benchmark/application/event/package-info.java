// benchmark 모듈의 공개 계약 일부 — BenchmarkAlertRaisedEvent. notify 모듈이 @TransactionalEventListener로 구독한다
// (CLOSED↔CLOSED 모듈 간 이벤트 교차, market.application.event와 동일 패턴). "events" 이름으로 공개된다.
@org.springframework.modulith.NamedInterface("events")
package com.kista.api.benchmark.application.event;
