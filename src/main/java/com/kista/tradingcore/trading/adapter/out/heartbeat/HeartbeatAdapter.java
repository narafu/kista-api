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

    @Override
    public void pingOpen() {
        ping(properties.openUrl(), "open");
    }

    @Override
    public void pingClose() {
        ping(properties.closeUrl(), "close");
    }

    // 핑 실패는 매매에 영향 없어야 함 — 로그만 남기고 삼킴
    private void ping(String url, String name) {
        if (url == null || url.isBlank()) return;
        try {
            heartbeatRestClient.get().uri(url).retrieve().body(String.class);
            log.info("heartbeat {} 핑 완료", name);
        } catch (Exception e) {
            // 예외 메시지에 핑 URL이 들어갈 수 있어 종류만 남긴다 — URL을 알면 누구나 정상 신호를 보낼 수 있다
            log.warn("heartbeat {} 핑 실패: {}", name, e.getClass().getSimpleName());
        }
    }
}
