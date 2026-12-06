package com.kista.tradingcore.support;

import com.kista.tradingcore.trading.application.port.output.TradingErrorReportPort;
import org.mockito.Mockito;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

// 관리자 알림 포트를 mock으로 대체 — application.service 테스트가 포트를 필드로 두면 아키텍처 규칙에 걸린다
@TestConfiguration
public class MockErrorReportConfig {

    @Bean
    @Primary
    TradingErrorReportPort errorReportPort() {
        return Mockito.mock(TradingErrorReportPort.class);
    }
}
