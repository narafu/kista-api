// market 모듈의 공개 계약 일부 — FearGreedFetchFailedEvent. notify 모듈이 @TransactionalEventListener로
// 구독한다(CLOSED↔CLOSED 모듈 간 이벤트 교차). "events" 이름으로 공개된다.
@org.springframework.modulith.NamedInterface("events")
package com.kista.api.market.application.event;
