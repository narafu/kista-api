package com.kista.api.ops.adapter.in.event;

import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import com.kista.shared.kernel.AppErrorRaisedEvent;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.List;

// 애플리케이션 안에서 발행된 AppErrorRaisedEvent(ProblemDetailExceptionHandler 500 · TelegramAdapter.notifyError ·
// trading-core TradingNotifyAdapter.notifyError)를 app_error_logs에 저장하는 인바운드 이벤트 어댑터 — 옛 ErrorLogAspect(NotifyPort 포인트컷)를 대체한다.
// 동기 @EventListener인 이유: 발행 지점이 트랜잭션 밖인 경우가 많아 @TransactionalEventListener는 이벤트를 버린다.
// AppErrorLogStore.save()가 저장 실패를 삼키므로 여기서 별도 try/catch가 필요 없다.
@Component
class AppErrorRaisedListener {

    static final String METRIC = "kista.app.errors"; // 오류 보고 횟수 — 태그 caller
    private static final String UNKNOWN_CALLER = "unknown"; // context에 caller가 없는 보고
    // 알려진 발행 지점 — 다른 모듈의 비공개 클래스라 참조하지 못해 이름으로 적는다(이름이 바뀌면 AppErrorRaisedListenerTest가 실패한다)
    static final List<String> KNOWN_CALLERS = List.of("TelegramAdapter", "TradingNotifyAdapter", "ApiExceptionReporter");

    private final AppErrorLogStore appErrorLogStore; // 오류 로그 저장소
    private final MeterRegistry registry;

    AppErrorRaisedListener(AppErrorLogStore appErrorLogStore, MeterRegistry registry) {
        this.appErrorLogStore = appErrorLogStore;
        this.registry = registry;
        // 0을 미리 등록한다 — Prometheus increase()는 새 시리즈의 첫 값을 증가로 보지 않는다
        KNOWN_CALLERS.forEach(caller -> registry.counter(METRIC, "caller", caller));
        registry.counter(METRIC, "caller", UNKNOWN_CALLER);
    }

    @EventListener
    void on(AppErrorRaisedEvent event) {
        // 저장보다 먼저 센다 — DB 장애로 저장하지 못해도 지표에는 남는다
        registry.counter(METRIC, "caller", event.context().getOrDefault("caller", UNKNOWN_CALLER)).increment();
        appErrorLogStore.save(event.errorType(), event.message(), event.stackTrace(), event.context());
    }
}
