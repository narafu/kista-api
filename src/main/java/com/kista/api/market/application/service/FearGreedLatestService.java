package com.kista.api.market.application.service;

import com.kista.api.market.adapter.out.feargreed.CnnFearGreedAdapter;
import com.kista.api.market.adapter.out.persistence.feargreed.FearGreedSnapshotStore;
import com.kista.api.market.domain.model.FearGreedSnapshot;
import com.kista.api.market.domain.model.FearGreedSource;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.trading.application.port.output.FearGreedIndexPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.Optional;

// trading이 정의한 FearGreedIndexPort의 market 구현(포트 역전, FearGreedHistoryService와 같은 방식) — DCA FEAR_GREED 조건의 최신 점수.
// latest(AT_OPEN): CNN을 한 번 더 시도한 뒤에도 실패하면 직전 미국 장 마감 뒤 저장된 스냅샷을 쓴다.
// afterLastClose(AT_CLOSE, 사용자 결정 2026-12-21): 장중 값 대신 그 스냅샷만 쓴다 — DCA 백테스트(FearGreedSessions: 장 마감 뒤 값)와 같다.
// 값이 없으면 empty — 호출부가 DATA_UNAVAILABLE로 건너뛴다
@Slf4j
@Service
@RequiredArgsConstructor
class FearGreedLatestService implements FearGreedIndexPort {

    private static final LocalTime US_CLOSE = LocalTime.of(16, 0); // 정규장 마감(뉴욕) — 조기 폐장일도 16:00으로 본다(FearGreedSessions와 같음)
    private static final int PREVIOUS_SESSION_SCAN_DAYS = 10;      // 직전 개장일 역탐색 상한(연휴 여유)
    static final Duration RETRY_DELAY = Duration.ofSeconds(1);     // 배치 지연을 늘리지 않도록 짧게 1회만

    private final CnnFearGreedAdapter cnnFearGreedAdapter;
    private final FearGreedSnapshotStore fearGreedSnapshotStore;
    private final MarketCalendarPort marketCalendarPort;
    private final Clock clock;
    Duration retryDelay = RETRY_DELAY; // 테스트에서 0으로 교체

    @Override
    public Optional<BigDecimal> latest() {
        BigDecimal live = fetchLiveOrNull();
        if (live != null) return Optional.of(live);
        Optional<BigDecimal> fallback = afterLastClose();
        fallback.ifPresentOrElse(
                v -> log.warn("[DCA] CNN 공포탐욕지수 조회 실패 — 직전 장 마감 뒤 스냅샷 {}로 대체", v),
                () -> log.warn("[DCA] CNN 공포탐욕지수 조회 실패, 대체할 스냅샷도 없음"));
        return fallback;
    }

    private @Nullable BigDecimal fetchLiveOrNull() {
        for (int attempt = 1; attempt <= 2; attempt++) {
            try {
                return cnnFearGreedAdapter.fetch().score().value().setScale(2, RoundingMode.HALF_UP);
            } catch (RuntimeException e) { // HTTP 오류·빈 응답·0~100 밖 점수
                log.warn("[DCA] CNN 공포탐욕지수 조회 실패({}회차): {}", attempt, e.toString());
                if (attempt == 1 && !pause()) return null;
            }
        }
        return null;
    }

    // 직전 미국 장 마감(지금 이전) 뒤에 저장된 가장 최근 CNN 스냅샷 — AT_CLOSE 규칙의 판정값이자 실시간 조회 실패 시 대체값
    @Override
    public Optional<BigDecimal> afterLastClose() {
        Instant now = clock.instant();
        Instant lastClose = lastUsCloseBefore(now);
        if (lastClose == null) return Optional.empty();
        return fearGreedSnapshotStore.findLatest(FearGreedSource.CNN)
                .filter(s -> !s.snapshotDate().isBefore(lastClose))
                .map(FearGreedSnapshot::value)
                .map(v -> BigDecimal.valueOf(v).setScale(2, RoundingMode.HALF_UP));
    }

    private @Nullable Instant lastUsCloseBefore(Instant now) {
        LocalDate day = now.atZone(TimeZones.NY).toLocalDate();
        for (int i = 0; i <= PREVIOUS_SESSION_SCAN_DAYS; i++, day = day.minusDays(1)) {
            ZonedDateTime close = day.atTime(US_CLOSE).atZone(TimeZones.NY);
            if (!close.toInstant().isAfter(now) && marketCalendarPort.isUsSessionOpen(day)) return close.toInstant();
        }
        return null;
    }

    private boolean pause() {
        try {
            Thread.sleep(retryDelay);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
