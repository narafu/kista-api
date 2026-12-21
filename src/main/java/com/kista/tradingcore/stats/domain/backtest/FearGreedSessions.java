package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.stats.domain.model.FearGreedReading;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

// 공포탐욕지수 시점 값 → 계획일(US 세션 D) 매핑 — 순수 계산
// 세션 N 주문은 D 장 마감 뒤 N 개장 배치(N 22:00 KST)에서 만든다. 그 사이 마지막으로 확인된 값을 D에 붙인다
// 구간에 값이 없으면 키를 넣지 않는다 — 엔진이 DATA_UNAVAILABLE로 건너뛴다(직전 값으로 메우지 않는다)
public final class FearGreedSessions {

    private static final LocalTime US_CLOSE = LocalTime.of(16, 0);   // 미국 정규장 마감(뉴욕)
    // 계획 기준 시각(KST) — 옛 개장 배치 발화 시각. 실매매는 06 T3부터 개장 시각에 계획하지만 백테스트 기준은 그대로 둔다
    private static final LocalTime PLAN_CUTOFF_KST = LocalTime.of(22, 0);

    private FearGreedSessions() {}

    // planDays: 계획일 D(오름차순), nextSessions: 같은 인덱스의 다음 세션 N
    public static Map<LocalDate, BigDecimal> bySession(List<FearGreedReading> readings, List<LocalDate> planDays,
                                                       List<LocalDate> nextSessions) {
        NavigableMap<Instant, BigDecimal> timeline = new TreeMap<>();
        readings.forEach(r -> timeline.put(r.observedAt(), r.value()));
        Map<LocalDate, BigDecimal> result = new HashMap<>();
        for (int i = 0; i < planDays.size(); i++) {
            Instant from = closeOf(planDays.get(i));
            Instant to = nextSessions.get(i).atTime(PLAN_CUTOFF_KST).atZone(TimeZones.KST).toInstant();
            Map.Entry<Instant, BigDecimal> latest = timeline.floorEntry(to);
            if (latest != null && !latest.getKey().isBefore(from)) result.put(planDays.get(i), latest.getValue());
        }
        return result;
    }

    // US 세션 D 장 마감 시각 — 조기 폐장일도 16:00으로 본다(그 사이 수집이 없어 결과가 같다)
    public static Instant closeOf(LocalDate usSession) {
        return usSession.atTime(US_CLOSE).atZone(TimeZones.NY).toInstant();
    }
}
