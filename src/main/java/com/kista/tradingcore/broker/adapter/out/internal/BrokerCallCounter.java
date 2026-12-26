package com.kista.tradingcore.broker.adapter.out.internal;

import com.kista.shared.kernel.Broker;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;

// 증권사 논리 호출 1건의 최종 결과 카운터(kista.broker.calls) — 재시도는 세지 않는다. 계좌·경로는 태그에 넣지 않는다
public final class BrokerCallCounter {

    public static final String NAME = "kista.broker.calls";

    public enum Outcome {
        OK,
        REJECTED,       // 증권사 실패 응답(업무 오류·4xx)
        RATE_LIMITED,   // 호출 한도 — BrokerRateLimitException
        TOKEN_REJECTED, // 토큰 확보·복구 실패, 토큰 재시도 소진
        IO_ERROR,       // 통신 실패 — RestClientException(Toss는 5xx·본문 변환 실패 포함)
        ERROR           // 그 밖 — 응답 해석 불가·호출 대기열 과다·인터럽트 등
    }

    private final Map<Outcome, Counter> counters = new EnumMap<>(Outcome.class);

    // 결과별로 0을 미리 등록한다 — Prometheus increase()는 새 시리즈의 첫 값을 증가로 보지 않는다
    public BrokerCallCounter(MeterRegistry registry, Broker broker) {
        for (Outcome outcome : Outcome.values()) {
            counters.put(outcome, registry.counter(NAME,
                    "broker", broker.name().toLowerCase(Locale.ROOT),
                    "outcome", outcome.name().toLowerCase(Locale.ROOT)));
        }
    }

    public void increment(Outcome outcome) {
        counters.get(outcome).increment();
    }
}
