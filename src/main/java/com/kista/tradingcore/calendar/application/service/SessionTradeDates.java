package com.kista.tradingcore.calendar.application.service;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;

import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;

// KST 거래일 전환은 해당 날짜의 실제 마감 배치 시각을 따른다
// trading 서비스들이 쓰는 거래일 계산 — 이 타입만 공개
@org.springframework.modulith.NamedInterface("api")
public final class SessionTradeDates {

    private static final int MAX_OPEN_SEARCH_DAYS = 10; // 주말+연휴 최장 휴장(4~6일)보다 넉넉한 탐색 상한(앞·뒤 탐색 공용)

    private SessionTradeDates() {}

    public static LocalDate nextTradeDate(ZonedDateTime now, MarketCalendarPort calendar) {
        LocalDate today = now.withZoneSameInstant(TimeZones.KST).toLocalDate();
        return MarketSessionTimes.nextTradeDate(now, calendar.findSession(today));
    }

    // date부터 첫 개장 거래일(KST) — 연도 캘린더 미적재면 isMarketOpen이 계속 false라 범위를 넘으면 empty
    public static Optional<LocalDate> firstOpenOnOrAfter(LocalDate date, MarketCalendarPort calendar) {
        for (int i = 0; i < MAX_OPEN_SEARCH_DAYS; i++) {
            LocalDate candidate = date.plusDays(i);
            if (calendar.isMarketOpen(candidate)) return Optional.of(candidate);
        }
        return Optional.empty();
    }

    // date 이전(당일 포함) 마지막 개장 거래일(KST) — 비거래일 마감일을 그 직전 거래일로 당길 때 쓴다(VR 롤오버).
    // 연도 캘린더 미적재면 isMarketOpen이 계속 false라 범위를 넘으면 empty — 호출부가 원래 날짜로 폴백한다
    public static Optional<LocalDate> lastOpenOnOrBefore(LocalDate date, MarketCalendarPort calendar) {
        for (int i = 0; i < MAX_OPEN_SEARCH_DAYS; i++) {
            LocalDate candidate = date.minusDays(i);
            if (calendar.isMarketOpen(candidate)) return Optional.of(candidate);
        }
        return Optional.empty();
    }

    // 취소·인출·보관 점검 대상 날짜 — 캘린더 없이 오늘·내일(KST)을 모두 본다. 다음 거래일은 오늘 또는 내일이라 어느 쪽이든 포함하고,
    // 경계 전에는 내일 날짜 주문이 없어 조회만 늘 뿐이다. 정지·삭제·탈퇴가 캘린더 미적재로 막히지 않게 fail-closed인 nextTradeDate를 거치지 않는다
    public static List<LocalDate> tradeDateCandidates(ZonedDateTime now) {
        LocalDate today = now.withZoneSameInstant(TimeZones.KST).toLocalDate();
        return List.of(today, today.plusDays(1));
    }
}