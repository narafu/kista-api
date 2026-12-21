package com.kista.api.market.application.service;

import com.kista.api.market.application.port.output.CnnFearGreedPort;
import com.kista.api.market.application.port.output.CnnFearGreedPort.CnnFearGreedData;
import com.kista.api.market.application.port.output.FearGreedSnapshotPort;
import com.kista.api.market.domain.model.FearGreedSnapshot;
import com.kista.api.market.domain.model.FearGreedSource;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

// CNN 공포탐욕지수 수집·저장 — 비공식 엔드포인트라 장애 버퍼로 DB에 쌓는다.
// 실패는 예외로 올려 스케쥴러 골격(SchedulerJobRunner)의 FAILED 알림 하나로 알린다(전용 실패 이벤트 없음)
@Slf4j
@Service
@RequiredArgsConstructor
public class FearGreedService {

    static final List<Duration> RETRY_DELAYS = List.of(Duration.ofSeconds(30), Duration.ofMinutes(2)); // 일시 장애 재시도 — 총 3회
    static final Duration STALE_AFTER = Duration.ofDays(5); // 새 값 없이 이만큼 지나면 갱신 중단으로 보고 실패 처리(긴 연휴 4일 여유)

    private final CnnFearGreedPort cnnFearGreedPort;
    private final FearGreedSnapshotPort fearGreedSnapshotPort;
    List<Duration> retryDelays = RETRY_DELAYS; // 테스트에서 0으로 교체

    // collectedAt 시각으로 CNN 공포탐욕지수를 저장 — 직전 저장 이후 CNN 값이 바뀌지 않았으면 저장하지 않는다
    public void fetchAndSave(Instant collectedAt) {
        CnnFearGreedData data = fetchWithRetry();
        Optional<Instant> latest = fearGreedSnapshotPort.findLatest(FearGreedSource.CNN.name()).map(FearGreedSnapshot::snapshotDate);
        // CNN 기준 시각이 직전 저장보다 늦지 않으면 같은 값의 재수집(주말·12:00·18:00) — 저장 생략.
        // 기준 시각을 모르면 예전처럼 저장한다(형식 변화로 수집이 멈추지 않게)
        if (data.observedAt() != null && latest.isPresent() && !data.observedAt().isAfter(latest.get())) {
            if (latest.get().isBefore(collectedAt.minus(STALE_AFTER))) {
                throw new IllegalStateException("CNN 공포탐욕지수가 %s 이후 갱신되지 않았습니다.".formatted(data.observedAt()));
            }
            log.info("CNN 공포탐욕지수 새 값 없음 — 저장 생략 (observedAt={}, latest={})", data.observedAt(), latest.get());
            return;
        }
        FearGreedSnapshot snapshot = FearGreedSnapshot.of(FearGreedSource.CNN.name(), collectedAt, data.score().rounded(), data.rating());
        fearGreedSnapshotPort.save(snapshot);
        log.info("CNN 공포탐욕지수 저장 (snapshotDate={}, value={}, rating={}, observedAt={})",
                collectedAt, snapshot.value(), snapshot.rating(), data.observedAt());
    }

    private CnnFearGreedData fetchWithRetry() {
        for (int attempt = 0; ; attempt++) {
            try {
                return cnnFearGreedPort.fetch();
            } catch (RuntimeException e) {
                if (attempt >= retryDelays.size()) throw e;
                log.warn("CNN 공포탐욕지수 조회 실패({}회차) — {} 뒤 재시도: {}", attempt + 1, retryDelays.get(attempt), e.toString());
                pause(retryDelays.get(attempt));
            }
        }
    }

    private static void pause(Duration delay) {
        try {
            Thread.sleep(delay);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("공포탐욕지수 재시도 대기가 중단되었습니다.", e);
        }
    }
}
