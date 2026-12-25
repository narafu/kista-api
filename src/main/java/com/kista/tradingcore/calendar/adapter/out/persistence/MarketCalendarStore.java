package com.kista.tradingcore.calendar.adapter.out.persistence;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.domain.model.UsTradeDates;
import com.kista.tradingcore.calendar.application.event.MarketCalendarChangedEvent;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketCalendarTradingDay;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

// 시장 캘린더 애그리게이트(휴장일·세션)의 저장소 — Entity·JpaRepository는 이 클래스 뒤에 package-private으로 숨는다.
// 읽기는 MarketCalendarPort(모듈 공개 api)로, 갱신 쓰기는 같은 모듈 안에서 이 클래스를 직접 주입받아 쓴다.
@Slf4j
@Component
@RequiredArgsConstructor
public class MarketCalendarStore implements MarketCalendarPort {

    private static final int MAX_CHANGES_IN_ALERT = 10; // 알림에 적는 날짜 수 — 부분 응답이면 한꺼번에 많이 바뀐다

    private final UsMarketHolidayJpaRepository holidayRepository; // 기존 휴장일 저장소
    private final UsMarketSessionJpaRepository sessionRepository; // 수집 완료 날짜별 실제 세션
    private final ApplicationEventPublisher eventPublisher; // 캘린더 변경 알림
    private final Clock clock; // 지난 날짜 변경을 알림에서 뺀다

    @Override
    public Optional<MarketSessionTimes> findSession(LocalDate tradeDateKst) {
        LocalDate usDate = UsTradeDates.toUsTradeDate(tradeDateKst);
        UsMarketSessionEntity session = sessionRepository.findById(usDate)
                .orElseThrow(() -> new IllegalStateException("시장 세션 미적재: " + tradeDateKst));
        Instant openAt = session.getOpenAt();
        Instant closeAt = session.getCloseAt();
        if (!isValidSession(session)) {
            throw new IllegalStateException("잘못된 시장 세션: " + tradeDateKst);
        }
        if (openAt == null) {
            return Optional.empty();
        }
        return Optional.of(new MarketSessionTimes(openAt, closeAt));
    }

    @Override
    public boolean isMarketOpen(LocalDate date) {
        // date는 KST 거래일 — 휴장일 테이블은 US 달력 기준이므로 변환 필수
        return isUsSessionOpen(UsTradeDates.toUsTradeDate(date));
    }

    @Override
    public boolean isCalendarMissing(LocalDate date) {
        // 휴장일 테이블은 US 달력 기준이라 KST 거래일을 US 세션일로 바꿔 연도를 본다
        return holidayRepository.countByYear(UsTradeDates.toUsTradeDate(date).getYear()) == 0;
    }

    @Override
    public boolean isUsSessionOpen(LocalDate usDate) {
        if (usDate.getDayOfWeek() == DayOfWeek.SATURDAY || usDate.getDayOfWeek() == DayOfWeek.SUNDAY) {
            return false;
        }
        if (holidayRepository.countByYear(usDate.getYear()) == 0) {
            log.error("{}년 시장 캘린더 데이터 없음 — 폐장으로 폴백 (refreshCalendar 미실행 의심)", usDate.getYear());
            return false;
        }
        return !holidayRepository.existsByTradeDate(usDate);
    }

    @Override
    public LocalDate usSessionDateOf(LocalDate kstTradeDate) {
        return UsTradeDates.toUsTradeDate(kstTradeDate);
    }

    @Override
    public LocalDate kstTradeDateOf(LocalDate usSessionDate) {
        return UsTradeDates.toKstTradeDate(usSessionDate);
    }

    public long countByYear(int year) {
        return holidayRepository.countByYear(year);
    }

    public List<Integer> findYearsWithHolidays() {
        return holidayRepository.findYearsWithHolidays();
    }

    public boolean hasCompleteSessionsForYear(int year) {
        LocalDate start = LocalDate.of(year, 1, 1);
        LocalDate end = LocalDate.of(year, 12, 31);
        List<UsMarketSessionEntity> sessions = sessionRepository.findByTradeDateBetween(start, end);
        return sessions.size() == start.lengthOfYear() && sessions.stream().allMatch(MarketCalendarStore::isValidSession);
    }

    @Transactional
    public void replaceSessionsByYear(int year, List<MarketCalendarTradingDay> tradingDays) {
        LocalDate start = LocalDate.of(year, 1, 1);
        replaceSessions(start, LocalDate.of(year, 12, 31), tradingDays);
    }

    @Transactional
    public void replaceSessionsByMonth(int year, int month, List<MarketCalendarTradingDay> tradingDays) {
        LocalDate start = LocalDate.of(year, month, 1);
        replaceSessions(start, start.withDayOfMonth(start.lengthOfMonth()), tradingDays);
    }

    private void replaceSessions(LocalDate start, LocalDate end, List<MarketCalendarTradingDay> tradingDays) {
        if (tradingDays == null || tradingDays.isEmpty()) {
            throw new IllegalStateException("빈 시장 캘린더");
        }
        Map<LocalDate, UsMarketSessionEntity> openSessions = new HashMap<>();
        // 원본 전체를 검증한 뒤에만 기존 저장 데이터를 교체한다
        for (MarketCalendarTradingDay day : tradingDays) {
            if (day == null || day.date() == null || day.open() == null || day.close() == null
                    || day.date().isBefore(start) || day.date().isAfter(end) || isWeekend(day.date())
                    || !day.open().isBefore(day.close()) || openSessions.containsKey(day.date())) {
                throw new IllegalStateException("잘못된 시장 캘린더 항목: " + day);
            }
            LocalDateTime open = day.date().atTime(day.open());
            LocalDateTime close = day.date().atTime(day.close());
            if (TimeZones.NY.getRules().getValidOffsets(open).size() != 1
                    || TimeZones.NY.getRules().getValidOffsets(close).size() != 1) {
                throw new IllegalStateException("유효하지 않은 뉴욕 시각: " + day);
            }
            openSessions.put(day.date(), UsMarketSessionEntity.of(day.date(),
                    open.atZone(TimeZones.NY).toInstant(), close.atZone(TimeZones.NY).toInstant()));
        }

        // 수집된 범위의 모든 날짜를 기록해 휴장일과 미적재를 구분한다
        List<UsMarketSessionEntity> sessions = new ArrayList<>();
        List<UsMarketHolidayEntity> holidays = new ArrayList<>();
        start.datesUntil(end.plusDays(1)).forEach(date -> {
            UsMarketSessionEntity session = openSessions.get(date);
            if (session == null) {
                session = UsMarketSessionEntity.of(date, null, null);
                if (!isWeekend(date)) {
                    holidays.add(UsMarketHolidayEntity.of(date));
                }
            }
            sessions.add(session);
        });

        List<String> changes = findUpcomingChanges(start, end, sessions); // 지우기 전에 비교한다
        // 휴장일과 세션은 같은 트랜잭션에서 교체한다
        sessionRepository.deleteByTradeDateBetween(start, end);
        if (start.getMonthValue() == 1 && end.getMonthValue() == 12) {
            holidayRepository.deleteByYear(start.getYear());
        } else {
            holidayRepository.deleteByMonth(start.getYear(), start.getMonthValue());
        }
        holidayRepository.saveAll(holidays);
        sessionRepository.saveAll(sessions);
        if (!changes.isEmpty()) publishChanges(changes);
    }

    // 이미 적재된 오늘 이후 날짜 중 개장·마감 시각이 달라진 날 — 처음 적재하는 날짜는 변경이 아니다
    private List<String> findUpcomingChanges(LocalDate start, LocalDate end, List<UsMarketSessionEntity> sessions) {
        LocalDate today = LocalDate.now(clock); // 미국 today 세션은 KST로 오늘 밤에 열린다
        Map<LocalDate, UsMarketSessionEntity> before = sessionRepository.findByTradeDateBetween(start, end).stream()
                .collect(Collectors.toMap(UsMarketSessionEntity::getTradeDate, session -> session));
        return sessions.stream()
                .filter(after -> !after.getTradeDate().isBefore(today) && before.containsKey(after.getTradeDate()))
                .filter(after -> !sameTimes(before.get(after.getTradeDate()), after))
                .map(after -> "%s: %s에서 %s(으)로".formatted(after.getTradeDate(),
                        describe(before.get(after.getTradeDate())), describe(after)))
                .toList();
    }

    private void publishChanges(List<String> changes) {
        log.warn("시장 캘린더 변경 {}일: {}", changes.size(), changes);
        String days = changes.stream().limit(MAX_CHANGES_IN_ALERT).collect(Collectors.joining("\n"));
        String more = changes.size() > MAX_CHANGES_IN_ALERT ? "\n외 %d일".formatted(changes.size() - MAX_CHANGES_IN_ALERT) : "";
        eventPublisher.publishEvent(new MarketCalendarChangedEvent(
                "시장 캘린더가 바뀌어 매매 예약도 따라 바뀝니다. 미국 휴장 일정과 맞는지 확인하세요(미국 날짜, 뉴욕 시각).\n" + days + more));
    }

    private static boolean sameTimes(UsMarketSessionEntity a, UsMarketSessionEntity b) {
        return Objects.equals(a.getOpenAt(), b.getOpenAt()) && Objects.equals(a.getCloseAt(), b.getCloseAt());
    }

    private static String describe(UsMarketSessionEntity session) {
        if (session.getOpenAt() == null) return "휴장";
        return session.getOpenAt().atZone(TimeZones.NY).toLocalTime() + "~" + session.getCloseAt().atZone(TimeZones.NY).toLocalTime();
    }

    private static boolean isWeekend(LocalDate date) {
        return date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY;
    }

    private static boolean isValidSession(UsMarketSessionEntity session) {
        Instant open = session.getOpenAt();
        Instant close = session.getCloseAt();
        LocalDate date = session.getTradeDate();
        return open == null && close == null || open != null && close != null && open.isBefore(close)
                && !isWeekend(date) && open.atZone(TimeZones.NY).toLocalDate().equals(date)
                && close.atZone(TimeZones.NY).toLocalDate().equals(date);
    }

    @Override
    public List<LocalDate> findHolidaysForMonth(int year, int month) {
        // 해당 월의 첫날~마지막날 범위로 휴장일 조회
        LocalDate start = LocalDate.of(year, month, 1);
        LocalDate end = start.withDayOfMonth(start.lengthOfMonth());
        return holidayRepository.findTradeDatesBetween(start, end);
    }
}
