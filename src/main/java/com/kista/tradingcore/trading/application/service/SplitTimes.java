package com.kista.tradingcore.trading.application.service;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.time.LocalDate;
import java.util.stream.Stream;

// 분할일(미국 세션일) 기준 시각 계산. 캘린더가 없으면 추정하지 않고 예외다
@Component
@RequiredArgsConstructor
class SplitTimes {

    private static final int RECENT_SESSIONS = 10;     // 분할 영향을 보는 최근 세션 수
    private static final int MAX_LOOKBACK_DAYS = 25;   // 그 세션 수가 연휴에도 차는 달력일 범위
    private static final int MAX_SESSION_GAP_DAYS = 7; // 이웃한 두 세션의 최대 날짜 차 — 가장 긴 휴장(2001년 9월, 주말 포함 6일)보다 하루 길다

    private final MarketCalendarPort calendar;

    // 분할이 발효하는 시각 — 분할일 직전 거래 세션의 실제 마감
    Instant effectiveAt(LocalDate exDate) {
        return session(previousSession(exDate)).closeAt();
    }

    // usDate 직전 거래 세션일
    LocalDate previousSession(LocalDate usDate) {
        return sessionsBefore(usDate).findFirst()
                .orElseThrow(() -> new IllegalStateException("직전 거래 세션을 찾지 못했습니다."));
    }

    // now에 발효했는지 — 오래 지났거나 직전 세션이 아직 올 수 없을 만큼 멀면 캘린더를 읽지 않는다(그 해 캘린더가 없어도 막히지 않는다)
    boolean isEffective(LocalDate exDate, Instant now) {
        LocalDate today = LocalDate.ofInstant(now, TimeZones.NY);
        if (exDate.isBefore(today.minusDays(MAX_LOOKBACK_DAYS))) return true;
        return !exDate.isAfter(today.plusDays(MAX_SESSION_GAP_DAYS)) && !now.isBefore(effectiveAt(exDate));
    }

    // 분할일 세션의 실제 마감
    Instant settledAt(LocalDate exDate) {
        return session(exDate).closeAt();
    }

    // 분할일 세션의 실제 개장
    Instant openAt(LocalDate exDate) {
        return session(exDate).openAt();
    }

    // 두 분할일이 10개 세션 안에 있는지 — 달력으로 이미 멀면 캘린더를 읽지 않는다
    boolean isNear(LocalDate one, LocalDate other) {
        LocalDate earlier = one.isBefore(other) ? one : other;
        LocalDate later = one.isBefore(other) ? other : one;
        return earlier.isAfter(later.minusDays(MAX_LOOKBACK_DAYS)) && earlier.isAfter(lookbackStart(later));
    }

    // 분할일 세션의 KST 거래일
    LocalDate firstTradeDate(LocalDate exDate) {
        return calendar.kstTradeDateOf(exDate);
    }

    // usSessionDate의 10번째 앞 세션 — 분할일이 이보다 뒤면 최근 10개 세션(이번 세션 포함) 안이다
    LocalDate lookbackStart(LocalDate usSessionDate) {
        return sessionsBefore(usSessionDate).skip(RECENT_SESSIONS - 1).findFirst()
                .orElseThrow(() -> new IllegalStateException("최근 거래 세션을 찾지 못했습니다."));
    }

    // usDate보다 앞선 거래 세션일 — 가까운 날부터
    private Stream<LocalDate> sessionsBefore(LocalDate usDate) {
        return Stream.iterate(usDate.minusDays(1), date -> date.minusDays(1)).limit(MAX_LOOKBACK_DAYS)
                .filter(date -> calendar.findSession(calendar.kstTradeDateOf(date)).isPresent());
    }

    private MarketSessionTimes session(LocalDate usDate) {
        return calendar.findSession(calendar.kstTradeDateOf(usDate))
                .orElseThrow(() -> new IllegalStateException("분할일이 휴장일이라 거래 세션이 없습니다."));
    }
}
