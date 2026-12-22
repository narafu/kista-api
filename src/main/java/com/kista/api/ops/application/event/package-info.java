// ops 모듈의 공개 계약 일부 — AdminActionPerformedEvent. ops 밖(app 스케쥴러 수동 트리거·finance 시스템 카테고리)이
// 관리자 행위를 발행하면 ops가 감사 로그로 남긴다. "events" 이름으로 공개된다(finance·market의 event 패키지와 같은 패턴).
@org.springframework.modulith.NamedInterface("events")
package com.kista.api.ops.application.event;
