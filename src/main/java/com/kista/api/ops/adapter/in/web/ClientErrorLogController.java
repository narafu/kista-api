package com.kista.api.ops.adapter.in.web;

import com.kista.shared.kernel.AdminNotificationRequestedEvent;
import com.kista.api.ops.adapter.in.web.dto.ClientErrorLogRequest;
import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;

@Tag(name = "ClientErrorLog", description = "kista-ui 오류 바운더리 리포트")
@RestController
@RequestMapping("/api/client-errors")
public class ClientErrorLogController {

    private final AppErrorLogStore appErrorLogStore; // 오류 로그 저장 포트
    private final ApplicationEventPublisher eventPublisher; // 하루 한도 도달 관리자 알림
    private final ClientErrorLogLimiter limiter;   // 저장 건수 한도

    public ClientErrorLogController(AppErrorLogStore appErrorLogStore, ApplicationEventPublisher eventPublisher, Clock clock) {
        this.appErrorLogStore = appErrorLogStore;
        this.eventPublisher = eventPublisher;
        this.limiter = new ClientErrorLogLimiter(clock);
    }

    // 비인증 허용 — 로그인 전 화면(error.tsx/global-error.tsx)에서도 오류 리포트 필요
    @Operation(summary = "클라이언트 오류 리포트", description = "브라우저에서 발생한 미처리 오류를 app_error_logs에 저장합니다.")
    @ApiResponse(responseCode = "204", description = "저장 성공(저장에 실패하거나 저장 한도를 넘어도 204 — 리포트 실패가 사용자 경험에 영향을 주지 않도록 격리)")
    @PostMapping
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void log(@Valid @RequestBody ClientErrorLogRequest body) {
        // 한도를 넘은 리포트는 저장하지 않고 204로 끝낸다 — 리포트 실패를 화면에 알리지 않는다
        ClientErrorLogLimiter.Decision decision = limiter.tryAcquire();
        // 발송은 한도 판정 잠금 밖에서 한다 — 텔레그램 응답이 늦어도 다른 리포트를 막지 않는다
        if (decision == ClientErrorLogLimiter.Decision.DROP_AND_ALERT) {
            eventPublisher.publishEvent(AdminNotificationRequestedEvent.error(
                    "화면 오류 리포트가 하루 저장 한도에 도달했습니다. 오늘 자정(KST)까지 새 리포트를 저장하지 않습니다."));
        }
        if (decision != ClientErrorLogLimiter.Decision.SAVE) return;
        // AppErrorLogStore.save()가 저장 실패를 삼키므로 여기서 별도 try/catch 불필요
        appErrorLogStore.save(body.errorType(), body.message(), body.stackTrace(), body.context());
    }
}
