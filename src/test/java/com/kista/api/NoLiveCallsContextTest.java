package com.kista.api;

import com.kista.tradingcore.calendar.application.service.MarketCalendarRefreshService;
import com.kista.tradingcore.trading.application.service.support.TradingErrorReporter;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.event.ApplicationListenerMethodAdapter;
import org.springframework.context.event.EventListener;
import org.springframework.context.support.AbstractApplicationContext;
import org.springframework.core.ResolvableType;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.scheduling.config.ScheduledTask;
import org.springframework.scheduling.config.ScheduledTaskHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;

import java.util.Arrays;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// role=all 테스트 컨텍스트에서 실제 @Scheduled·기동 작업·텔레그램 전송이 나가지 않는지 보는 가드 — 07:00에 돌던 전체 테스트가 CNN 값을 테스트 DB에 커밋한 적이 있다.
// 빈 등록은 그대로여야 하고 실행만 없어야 한다(LiveCallBlocker). 이름 변경·통합에 흔들리지 않게 스케줄러 클래스를 직접 참조하지 않는다
@SpringBootTest
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB 연결 컨텍스트 로드
class NoLiveCallsContextTest {

    @Autowired
    private AbstractApplicationContext context;
    @Autowired
    private RestClient telegramRestClient; // RestClient 빈이 여럿이라 필드명으로 고른다

    // ApplicationContextLoadTest와 같은 대역 — 컨텍스트 캐시를 공유하고, 차단이 깨졌을 때도 외부를 부르지 않는다
    @MockitoBean
    private MarketCalendarRefreshService marketCalendarRefreshService;
    @MockitoBean
    private TradingErrorReporter tradingErrorReporter;

    @Test
    void Scheduled_작업은_등록되지만_예약되지_않는다() {
        List<ScheduledTask> tasks = context.getBeansOfType(ScheduledTaskHolder.class).values().stream()
                .flatMap(holder -> holder.getScheduledTasks().stream())
                .toList();
        // 스케줄러 빈과 cron 해석은 유지 — 잘못된 cron은 여전히 컨텍스트 로드에서 실패한다
        assertThat(tasks).extracting(ScheduledTask::toString).anyMatch(name -> name.startsWith("com.kista."));
        assertThat(tasks).as("실제로 예약된 @Scheduled").allMatch(task -> task.nextExecution() == null);
    }

    @Test
    void 기동_작업은_빈으로_남지만_기동_이벤트에_연결되지_않는다() {
        // 대상 빈이 사라져 아래 단언이 헛돌지 않게 기동 작업 빈의 존재부터 확인한다
        assertThat(context.getBeanDefinitionNames()).anyMatch(name -> hasStartupListener(context.getType(name)));
        ResolvableType readyEvent = ResolvableType.forClass(ApplicationReadyEvent.class);
        assertThat(context.getApplicationListeners())
                .filteredOn(listener -> listener instanceof ApplicationListenerMethodAdapter adapter && adapter.supportsEventType(readyEvent))
                .extracting(Object::toString) // 리스너 메서드 시그니처
                .filteredOn(method -> method.contains("com.kista."))
                .isEmpty();
    }

    @Test
    void 텔레그램_요청은_네트워크로_나가지_않는다() {
        // 닫힌 로컬 포트로 보낸다 — 차단이 풀리면 외부를 부르지 않고 연결 거부로 실패한다
        assertThat(telegramRestClient.post().uri("http://localhost:1/sendMessage").retrieve().toBodilessEntity().getStatusCode().value())
                .isEqualTo(200);
    }

    private static boolean hasStartupListener(Class<?> type) {
        return type != null && type.getName().startsWith("com.kista.") && Arrays.stream(type.getDeclaredMethods())
                .map(method -> AnnotatedElementUtils.findMergedAnnotation(method, EventListener.class))
                .anyMatch(listener -> listener != null && List.of(listener.classes()).contains(ApplicationReadyEvent.class));
    }
}
