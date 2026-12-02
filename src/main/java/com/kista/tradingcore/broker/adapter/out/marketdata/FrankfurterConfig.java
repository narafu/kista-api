package com.kista.tradingcore.broker.adapter.out.marketdata;

import com.kista.shared.platform.http.RestClients;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

// 다른 모듈의 *Config와 기본 빈 이름 충돌을 피하려 명시적 이름 지정
@Configuration("brokerFrankfurterConfig")
class FrankfurterConfig {

    // 환율 API baseUrl 고정(.app은 301 리다이렉트) — 키 없음, 클라이언트는 상대 경로만 넘긴다
    @Bean
    RestClient frankfurterRestClient() {
        return RestClients.withTimeouts("https://api.frankfurter.dev/v1", 3_000, 7_000); // 연결 3초, 읽기 7초
    }
}
