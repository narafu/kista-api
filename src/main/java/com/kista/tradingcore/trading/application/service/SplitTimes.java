package com.kista.tradingcore.trading.application.service;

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

    private final MarketCalendarPort calendar;

    // 분할이 발효하는 시각 — 분할일 직전 거래 세션의 실제 마감
    Instant effectiveAt(LocalDate exDate) {
        return session(sessionsBefore(exDate).findFirst()
                .orElseThrow(() -> new IllegalStateException("분할일 직전 거래 세션을 찾지 못했습니다."))).closeAt();
    }

    // 분할일 세션의 실제 마감
    Instant settledAt(LocalDate exDate) {
        return session(exDate).closeAt();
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
