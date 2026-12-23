package com.kista.tradingcore.trading.adapter.out.heartbeat;

import com.kista.tradingcore.trading.application.port.output.HeartbeatPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

@Slf4j
@Component
@RequiredArgsConstructor
class HeartbeatAdapter implements HeartbeatPort {

    private final RestClient heartbeatRestClient; // 빈 이름과 필드명 일치 필수
    private final HeartbeatProperties properties;

    // 핑 실패는 매매에 영향 없어야 함 — 로그만 남기고 삼킴
    @Override
    public void ping() {
        String url = properties.url();
        if (url == null || url.isBlank()) return;
        try {
            heartbeatRestClient.get().uri(url).retrieve().body(String.class);
            log.info("heartbeat 핑 완료");
        } catch (Exception e) {
            log.warn("heartbeat 핑 실패: {}", e.getMessage());
        }
    }
}
