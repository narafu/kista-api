package com.kista.shared.platform.event;

import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

// 커밋 뒤 실행하고 실패하면 재시도하는 리스너 — 이 애너테이션이 붙은 리스너만 EPR(public.event_publication)에 행을 남긴다
// (application.yml spring.modulith.events.registry-trigger-annotation이 이 FQCN을 가리킨다).
// 늦게 또는 두 번 실행돼도 안전한 cascade·동기화·감사에만 쓴다(감사는 커밋 직후 종료되면 드물게 한 줄 중복될 수 있다). 알림은 @TransactionalEventListener(fallbackExecution = true)로 받아 유실을 허용한다.
// fallbackExecution — 트랜잭션 밖에서 발행하면 행만 남고 재기동 때 늦게 실행되므로 즉시 실행으로 고정한다
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
public @interface DurableEventListener {
}
