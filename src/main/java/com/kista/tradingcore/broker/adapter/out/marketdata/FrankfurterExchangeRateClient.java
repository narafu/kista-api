package com.kista.tradingcore.broker.adapter.out.marketdata;

import com.kista.shared.platform.cache.TtlResultCache;
import com.kista.tradingcore.broker.domain.model.ReferenceExchangeRate;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Map;

// 계좌와 무관한 공용 USD/KRW 참고 환율(Frankfurter, ECB 기준) — 벤치마크 비교·토스 잔고 원화 환산의 단일 출처다.
// 구현이 하나라 포트 인터페이스 없이 이 클래스를 직접 주입한다(가드 interfaces_must_earn_their_keep). 실패는 예외로 던지고 호출자가 흡수한다
@Component
@NamedInterface("marketdata")
public class FrankfurterExchangeRateClient {

    public static final String SOURCE = "FRANKFURTER"; // 출처 라벨
    // ECB는 영업일 1회 갱신 — 1시간 캐시면 발표 뒤 지연이 1시간 이내이고 호출은 하루 24회 이하다
    private static final Duration RATE_TTL = Duration.ofHours(1);
    private static final String CACHE_KEY = "usdKrw";

    private final RestClient frankfurterRestClient; // baseUrl 고정
    private final TtlResultCache cache;             // 예외·null은 캐시되지 않는다

    FrankfurterExchangeRateClient(RestClient frankfurterRestClient, Clock clock) {
        this.frankfurterRestClient = frankfurterRestClient;
        this.cache = new TtlResultCache(clock);
    }

    // 최신 USD/KRW 기준율 — 응답이 비었거나 0 이하면 예외
    public ReferenceExchangeRate usdKrw() {
        return cache.getOrCompute(CACHE_KEY, RATE_TTL, this::fetch);
    }

    private ReferenceExchangeRate fetch() {
        LatestResponse body = frankfurterRestClient.get()
                .uri("/latest?base=USD&symbols=KRW")
                .retrieve()
                .body(LatestResponse.class);
        BigDecimal rate = body == null || body.rates() == null ? null : body.rates().get("KRW");
        if (rate == null || rate.signum() <= 0 || body.date() == null) { // 환율·기준일 중 하나라도 없으면 무효
            throw new IllegalStateException("Frankfurter USD/KRW 환율 응답이 올바르지 않습니다.");
        }
        return new ReferenceExchangeRate(rate, LocalDate.parse(body.date()), SOURCE);
    }

    // 응답 {"amount":1.0,"base":"USD","date":"2026-11-27","rates":{"KRW":1334.9}} 중 쓰는 필드만
    private record LatestResponse(String date, Map<String, BigDecimal> rates) {}
}
