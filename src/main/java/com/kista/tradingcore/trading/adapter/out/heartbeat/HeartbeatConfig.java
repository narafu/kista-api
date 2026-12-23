package com.kista.tradingcore.trading.adapter.out.heartbeat;

import com.kista.shared.platform.http.RestClients;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(HeartbeatProperties.class)
class HeartbeatConfig {

    // 핑은 배치 락 안에서 동기로 부른다 — 기본 RestClient는 읽기 제한이 없어 응답이 멈추면 락을 쥔 배치 스레드가 끝나지 않는다
    @Bean
    RestClient heartbeatRestClient() {
        return RestClients.withTimeouts(3_000, 7_000); // 연결 3초, 읽기 7초
    }
}
