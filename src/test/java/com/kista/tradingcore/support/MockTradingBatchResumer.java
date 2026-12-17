package com.kista.tradingcore.support;

import com.kista.tradingcore.trading.adapter.in.schedule.TradingBatchResumer;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

// 기동 재개(TradingBatchResumer)를 mock으로 끈다 — application 패키지 테스트가 adapter.in 타입을 필드로 두면 아키텍처 규칙에 걸린다
@Target(ElementType.TYPE)
@Retention(RetentionPolicy.RUNTIME)
@Documented
@MockitoBean(types = TradingBatchResumer.class)
public @interface MockTradingBatchResumer {
}
