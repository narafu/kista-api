package com.kista.api.ops.adapter.in.web;

import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import com.kista.shared.kernel.AdminNotificationRequestedEvent;
import org.springframework.context.ApplicationEventPublisher;
import com.kista.api.ops.adapter.in.web.dto.ClientErrorLogRequest;

import com.kista.shared.platform.time.TimeZones;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// 익명 오류 리포트가 매매와 함께 쓰는 DB를 채우지 못하게 묶는 저장 한도
@Execution(ExecutionMode.SAME_THREAD) // 표준 출력을 세므로 다른 메서드의 경고가 섞이지 않게 한다
@ExtendWith({MockitoExtension.class, OutputCaptureExtension.class})
class ClientErrorLogLimitTest {

    @Mock AppErrorLogStore appErrorLogStore;
    @Mock ApplicationEventPublisher eventPublisher;

    private Instant now = Instant.parse("2026-01-05T15:00:00Z"); // KST 01-06 00:00

    @Test
    void 분당_60건까지만_저장하고_다음_분에_다시_받는다(CapturedOutput output) {
        ClientErrorLogController controller = controller();

        report(controller, 60, "first");
        report(controller, 40, "over");
        verify(appErrorLogStore, times(60)).save(eq("first"), any(), any(), any());
        verify(appErrorLogStore, never()).save(eq("over"), any(), any(), any());
        // 넘친 사실은 분당 한 번만 남긴다
        assertThat(output.getOut().split("저장 한도를 넘어", -1)).hasSize(2);
        // 분당 한도는 곧 풀리므로 관리자에게 알리지 않는다
        verify(eventPublisher, never()).publishEvent(any(AdminNotificationRequestedEvent.class));

        now = now.plus(Duration.ofMinutes(1));
        report(controller, 1, "next");
        verify(appErrorLogStore).save(eq("next"), any(), any(), any());
    }

    @Test
    void 하루_2000건까지만_저장하고_KST_다음_날_다시_받는다() {
        ClientErrorLogController controller = controller();

        for (int minute = 0; minute < 40; minute++) {
            report(controller, 60, "day1");
            now = now.plus(Duration.ofMinutes(1));
        }
        verify(appErrorLogStore, times(2000)).save(eq("day1"), any(), any(), any());

        now = Instant.parse("2026-01-06T15:00:00Z"); // KST 01-07 00:00
        report(controller, 1, "day2");
        verify(appErrorLogStore).save(eq("day2"), any(), any(), any());
    }

    @Test
    void 하루_한도로_처음_버릴_때만_관리자에게_알리고_다음_날_다시_알린다() {
        ClientErrorLogController controller = controller();

        fillDay(controller);
        verify(eventPublisher, never()).publishEvent(any(AdminNotificationRequestedEvent.class)); // 2,000건째까지는 모두 저장됐다

        report(controller, 1, "over");
        now = now.plus(Duration.ofMinutes(1));
        report(controller, 5, "over");
        verify(eventPublisher, times(1)).publishEvent(any(AdminNotificationRequestedEvent.class));

        now = Instant.parse("2026-01-06T15:00:00Z"); // KST 01-07 00:00
        fillDay(controller);
        report(controller, 1, "over");
        verify(eventPublisher, times(2)).publishEvent(any(AdminNotificationRequestedEvent.class));
    }

    // 하루 한도 2,000건을 정확히 채운다 — 33분 × 60건 + 20건
    private void fillDay(ClientErrorLogController controller) {
        for (int minute = 0; minute < 33; minute++) {
            report(controller, 60, "fill");
            now = now.plus(Duration.ofMinutes(1));
        }
        report(controller, 20, "fill");
    }

    private ClientErrorLogController controller() {
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenAnswer(_ -> now);
        when(clock.getZone()).thenReturn(TimeZones.KST);
        return new ClientErrorLogController(appErrorLogStore, eventPublisher, clock);
    }

    private static void report(ClientErrorLogController controller, int times, String errorType) {
        for (int i = 0; i < times; i++) {
            controller.log(new ClientErrorLogRequest(errorType, "m", "s", null));
        }
    }
}
