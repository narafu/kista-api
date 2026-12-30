package com.kista.tradingcore.calendar.application.service;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;

import lombok.extern.slf4j.Slf4j;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;

// KST 거래일 전환은 해당 날짜의 실제 마감 배치 시각을 따른다
// trading 서비스들이 쓰는 거래일 계산 — 이 타입만 공개
@Slf4j
@org.springframework.modulith.NamedInterface("api")
public final class SessionTradeDates {

    private static final int MAX_OPEN_SEARCH_DAYS = 10; // 주말+연휴 최장 휴장(4~6일)보다 넉넉한 탐색 상한(앞·뒤 탐색 공용)

    private SessionTradeDates() {}

    public static LocalDate nextTradeDate(ZonedDateTime now, MarketCalendarPort calendar) {
        LocalDate today = now.withZoneSameInstant(TimeZones.KST).toLocalDate();
        return MarketSessionTimes.nextTradeDate(now, calendar.findSession(today));
    }

    // 이미 지난 시각 → 그 시각의 KST 거래일(nextTradeDate와 같은 경계) — 한 번의 조회·계산 안에서 여러 시각을 분류할 때 쓴다(호출마다 새로 만든다)
    // 날짜별 세션을 한 번만 읽고, 그 날짜 행이 미적재·검증 실패면 휴장일과 같은 04:30 KST 경계로 폴백한다 — 지난 조정의 분류(VR 개장 pool)라
    // fail-closed로 상세·목록·주문 계산을 막지 않는다. 폴백 차이는 그날 실제 마감 30분 전~04:30 사이뿐(서머타임은 같고 표준시는 1시간, 조기 폐장은 더)
    public static Function<Instant, LocalDate> tradeDateResolver(MarketCalendarPort calendar) {
        Map<LocalDate, Optional<MarketSessionTimes>> sessions = new HashMap<>();
        return at -> {
            ZonedDateTime kst = at.atZone(TimeZones.KST);
            Optional<MarketSessionTimes> session = sessions.computeIfAbsent(kst.toLocalDate(), date -> sessionOrBoundary(date, calendar));
            return MarketSessionTimes.nextTradeDate(kst, session);
        };
    }

    // findSession 계약상 미적재·검증 실패는 ISE — 지난 시각 분류에서만 empty(휴장 경계)로 낮춘다
    private static Optional<MarketSessionTimes> sessionOrBoundary(LocalDate tradeDateKst, MarketCalendarPort calendar) {
        try {
            return calendar.findSession(tradeDateKst);
        } catch (IllegalStateException e) {
            log.warn("지난 시각 거래일 판정 — 세션을 읽지 못해 04:30 KST 경계로 폴백합니다: {}", e.getMessage());
            return Optional.empty();
        }
    }

    // date부터 첫 개장 거래일(KST) — 연도 캘린더 미적재면 isMarketOpen이 계속 false라 범위를 넘으면 empty
    public static Optional<LocalDate> firstOpenOnOrAfter(LocalDate date, MarketCalendarPort calendar) {
        for (int i = 0; i < MAX_OPEN_SEARCH_DAYS; i++) {
            LocalDate candidate = date.plusDays(i);
            if (calendar.isMarketOpen(candidate)) return Optional.of(candidate);
        }
        return Optional.empty();
    }

    // startDate에 시작하는 사이클의 첫 매매 시각 = startDate 다음 첫 개장 거래일 세션의 개장 시각 — 개장 배치가 대상·입력을 확정하는 시각(06 D1).
    // 거래일 > startDate만 집행하므로(TradingService.filterScheduledStart) 시작일 저녁·주말·휴장일은 아직 첫 매매 전이다. 캘린더 미적재·검증 실패면 empty
    public static Optional<Instant> firstSessionOpenAfter(LocalDate startDate, MarketCalendarPort calendar) {
        try {
            return startDate.plusDays(1).datesUntil(startDate.plusDays(1 + MAX_OPEN_SEARCH_DAYS))
                    .map(calendar::findSession).flatMap(Optional::stream).findFirst()
                    .map(MarketSessionTimes::openAt);
        } catch (IllegalStateException e) {
            log.warn("첫 매매 시각 판정 — 세션을 읽지 못했습니다(시작일 {}): {}", startDate, e.getMessage());
            return Optional.empty();
        }
    }

    // date 이전(당일 포함) 마지막 개장 거래일(KST) — 비거래일 마감일을 그 직전 거래일로 당길 때 쓴다(VR 롤오버).
    // 캘린더가 적재되지 않은 연도에 닿으면 empty — 호출부가 원래 날짜로 폴백한다.
    // 미적재 연도는 isMarketOpen이 전부 false라, 그대로 걸어가면 연초 due일이 직전 연도 말 거래일로 잘못 당겨진다
    public static Optional<LocalDate> lastOpenOnOrBefore(LocalDate date, MarketCalendarPort calendar) {
        int checkedYear = 0; // 적재 여부를 이미 확인한 연도 — 연도가 바뀔 때만 다시 본다
        for (int i = 0; i < MAX_OPEN_SEARCH_DAYS; i++) {
            LocalDate candidate = date.minusDays(i);
            if (candidate.getYear() != checkedYear) {
                if (calendar.isCalendarMissing(candidate)) return Optional.empty();
                checkedYear = candidate.getYear();
            }
            if (calendar.isMarketOpen(candidate)) return Optional.of(candidate);
        }
        return Optional.empty();
    }

    // usSession 직전 미국 개장일 — 배치 전일종가와 DCA 일봉 신선도 검증이 같은 날을 기대하게 한다. 탐색 상한 안에 없으면(캘린더 미적재 등) empty
    public static Optional<LocalDate> previousUsSession(LocalDate usSession, MarketCalendarPort calendar) {
        for (int i = 1; i <= MAX_OPEN_SEARCH_DAYS; i++) {
            LocalDate candidate = usSession.minusDays(i);
            if (calendar.isUsSessionOpen(candidate)) return Optional.of(candidate);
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