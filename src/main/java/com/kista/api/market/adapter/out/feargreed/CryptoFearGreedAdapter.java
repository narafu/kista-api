package com.kista.api.market.adapter.out.feargreed;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.kista.api.market.domain.model.FearGreedRating;
import com.kista.api.market.domain.model.FearGreedScore;
import com.kista.api.market.domain.model.FearGreedSnapshot;
import com.kista.api.market.domain.model.FearGreedSource;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

// https://api.alternative.me/fng/ — Crypto Fear & Greed Index (일 1회 UTC 00:00 갱신, 2018-02-01부터 이력 제공)
@Slf4j
@Component
@RequiredArgsConstructor
public class CryptoFearGreedAdapter { // 구현 하나뿐이라 포트 없이 서비스가 직접 쓴다(constraints.md)

    private static final String URL = "https://api.alternative.me/fng/?limit={limit}"; // limit=N이면 최신 N건(최신순)

    private final RestClient fearGreedRestClient;

    // 최신 limit일(0=전체) 일별 이력 — 시각 오름차순, snapshotDate는 지수 기준일 UTC 00:00.
    // 해석할 수 없는 행은 건너뛴다(한 행 때문에 수천 일 이력 전체가 비지 않게). 남는 행이 없으면 실패
    public List<FearGreedSnapshot> fetchHistory(int limit) {
        FngResponse response = fearGreedRestClient.get().uri(URL, limit).retrieve().body(FngResponse.class);
        if (response == null || response.data() == null || response.data().isEmpty()) {
            throw new IllegalStateException("Crypto Fear & Greed Index API 응답이 비어있음");
        }
        List<FearGreedSnapshot> history = new ArrayList<>();
        int skipped = 0;
        for (FngEntry e : response.data().reversed()) { // 응답은 최신순 — 오름차순으로 뒤집는다
            FearGreedSnapshot snapshot = toSnapshot(e);
            if (snapshot == null) skipped++;
            else history.add(snapshot);
        }
        if (history.isEmpty()) throw new IllegalStateException("Crypto Fear & Greed Index API 응답에 해석 가능한 값이 없음");
        if (skipped > 0) log.warn("[CryptoFearGreed] 해석할 수 없는 행 {}건 건너뜀", skipped);
        log.debug("[CryptoFearGreed] 이력 {}건 (최신 {})", history.size(), history.getLast().snapshotDate());
        return List.copyOf(history);
    }

    private static @Nullable FearGreedSnapshot toSnapshot(FngEntry e) {
        try {
            FearGreedScore score = FearGreedScore.of(Double.parseDouble(e.value()));
            return FearGreedSnapshot.of(FearGreedSource.CRYPTO.name(),
                    Instant.ofEpochSecond(Long.parseLong(e.timestamp())), // UTC 00:00 = KST 같은 날 09:00이라 KST 일자 그대로
                    score.rounded(),
                    FearGreedRating.fromLabelOrScore(e.valueClassification(), score));
        } catch (RuntimeException ex) { // null·빈 문자열·숫자 아님·범위 밖
            return null;
        }
    }

    // alternative.me API 응답 구조
    record FngResponse(@JsonProperty("data") @Nullable List<FngEntry> data) {}

    record FngEntry(
            @JsonProperty("value") @Nullable String value,
            @JsonProperty("value_classification") @Nullable String valueClassification,
            @JsonProperty("timestamp") @Nullable String timestamp
    ) {}
}
