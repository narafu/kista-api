package com.kista.api.user.adapter.out.kakao;

import com.kista.shared.platform.http.HttpClientTimeouts;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration
@EnableConfigurationProperties(KakaoProperties.class)
public class KakaoConfig {
    @Bean
    public RestClient kakaoRestClient() {
        return RestClient.builder().requestFactory(HttpClientTimeouts.jdkTimeouts(3_000, 10_000)).build();
    }
}
