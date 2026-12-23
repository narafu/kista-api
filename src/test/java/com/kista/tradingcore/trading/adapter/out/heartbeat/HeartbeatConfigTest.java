package com.kista.tradingcore.trading.adapter.out.heartbeat;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;

class HeartbeatConfigTest {

    // 핑은 배치 락 안에서 동기로 불린다 — 제한이 없으면 응답이 멈췄을 때 배치 스레드가 끝나지 않는다
    @Test
    void 핑_클라이언트에_연결과_읽기_제한을_둔다() {
        Object factory = ReflectionTestUtils.getField(new HeartbeatConfig().heartbeatRestClient(), "clientRequestFactory");

        assertThat((Integer) ReflectionTestUtils.getField(factory, "connectTimeout")).isEqualTo(3_000);
        assertThat((Integer) ReflectionTestUtils.getField(factory, "readTimeout")).isEqualTo(7_000);
    }
}
