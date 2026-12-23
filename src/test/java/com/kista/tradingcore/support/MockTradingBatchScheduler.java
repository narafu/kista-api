package com.kista.tradingcore.support;

import com.kista.tradingcore.trading.adapter.in.schedule.TradingBatchScheduler;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

// 매매 배치 스케줄러(기동 재개·예약)를 mock으로 끈다 — application 패키지 테스트가 adapter.in 타입을 필드로 두면 아키텍처 규칙에 걸린다
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@MockitoBean(types = TradingBatchScheduler.class)
public @interface MockTradingBatchScheduler {
}
