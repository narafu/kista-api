package com.kista.tradingcore.trading.adapter.out.heartbeat;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

// 스케쥴러 정상 실행 신호 — 외부 감시(healthchecks.io)가 시간 내 신호 없으면 알림 (dead-man's switch)
@Slf4j
@Component
@RequiredArgsConstructor
public class HeartbeatAdapter {

    private final RestClient heartbeatRestClient; // 빈 이름과 필드명 일치 필수
    private final HeartbeatProperties properties;

    // 하루 1회 — 그날 개장·마감 배치가 모두 끝났거나 휴장
    // 핑 실패는 매매에 영향 없어야 함 — 로그만 남기고 삼킴
    public void ping() {
        String url = properties.url();
        if (url == null || url.isBlank()) return;
        try {
            heartbeatRestClient.get().uri(url).retrieve().body(String.class);
            log.info("heartbeat 핑 완료");
        } catch (Exception e) {
            // 예외 메시지에 핑 URL이 들어갈 수 있어 종류만 남긴다 — URL을 알면 누구나 정상 신호를 보낼 수 있다
            log.warn("heartbeat 핑 실패: {}", e.getClass().getSimpleName());
        }
    }
}
