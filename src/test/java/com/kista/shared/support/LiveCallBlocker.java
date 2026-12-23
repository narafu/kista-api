package com.kista.shared.support;

import org.mockito.Mockito;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationListener;
import org.springframework.context.annotation.Bean;
import org.springframework.context.event.EventListener;
import org.springframework.context.event.EventListenerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.SchedulingConfigurer;
import org.springframework.scheduling.config.ScheduledTaskRegistrar;
import org.springframework.web.client.RestClient;

import java.lang.reflect.Method;
import java.util.List;

// 테스트 컨텍스트에서 실제 @Scheduled·기동 작업·텔레그램 전송을 막는다 — 외부 호출과 테스트 DB 커밋 방지(가드: NoLiveCallsContextTest).
// src/test/resources의 AutoConfiguration.imports가 등록하므로 @Import도 컴포넌트 스캔 범위도 필요 없다. 스케줄러 빈·cron 해석·TaskScheduler 빈은 그대로다
@AutoConfiguration
class LiveCallBlocker implements SchedulingConfigurer, EventListenerFactory, Ordered {

    // 텔레그램 요청을 보내지 않고 빈 200으로 답한다 — TelegramHttpClient와 발송 어댑터 코드는 그대로 실행된다
    @Bean
    static BeanPostProcessor telegramRequestBlocker() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessAfterInitialization(Object bean, String beanName) {
                if (!beanName.equals("telegramRestClient")) return bean;
                return ((RestClient) bean).mutate()
                        .requestInterceptor((_, _, _) -> new MockClientHttpResponse(new byte[0], HttpStatus.OK))
                        .build();
            }
        };
    }

    // 아무것도 예약하지 않는 스케줄러를 @Scheduled 등록에만 쓴다 — getClock() 기본 구현은 필요해 실제 메서드를 부른다
    @Override
    public void configureTasks(ScheduledTaskRegistrar registrar) {
        registrar.setTaskScheduler(Mockito.mock(TaskScheduler.class, Mockito.CALLS_REAL_METHODS));
    }

    // 우리 코드의 @EventListener(ApplicationReadyEvent.class)만 가로챈다 — ApplicationRunner 등 다른 기동 훅을 새로 쓰면 여기와 가드를 넓힌다
    @Override
    public boolean supportsMethod(Method method) {
        EventListener listener = AnnotatedElementUtils.findMergedAnnotation(method, EventListener.class);
        return method.getDeclaringClass().getName().startsWith("com.kista.")
                && listener != null && List.of(listener.classes()).contains(ApplicationReadyEvent.class);
    }

    // 원래 메서드 대신 아무 일도 하지 않는 리스너를 연결한다 — 람다는 이벤트 타입이 지워져 모든 이벤트에 호출되므로 익명 클래스를 쓴다
    @Override
    public ApplicationListener<?> createApplicationListener(String beanName, Class<?> type, Method method) {
        return new ApplicationListener<ApplicationReadyEvent>() {
            @Override
            public void onApplicationEvent(ApplicationReadyEvent event) {
            }
        };
    }

    // 기본 팩토리들보다 먼저 판정한다
    @Override
    public int getOrder() {
        return HIGHEST_PRECEDENCE;
    }
}
