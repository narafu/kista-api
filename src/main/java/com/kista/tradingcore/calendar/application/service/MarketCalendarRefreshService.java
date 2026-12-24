package com.kista.tradingcore.calendar.application.service;

import com.kista.tradingcore.calendar.adapter.out.alpaca.AlpacaCalendarAdapter;
import com.kista.tradingcore.calendar.adapter.out.persistence.MarketCalendarStore;
import com.kista.tradingcore.calendar.domain.model.MarketCalendarTradingDay;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.stream.IntStream;

// 시장 캘린더 갱신 — 외부 조회가 끝난 뒤에만 저장한다. 외부 HTTP가 끼므로 @Transactional을 붙이지 않고 트랜잭션은 Store가 연다
@Slf4j
@Service
@RequiredArgsConstructor
public class MarketCalendarRefreshService {

    private final AlpacaCalendarAdapter calendarAdapter;   // 거래일·시각 조회
    private final MarketCalendarStore marketCalendarStore; // 적재 여부 확인과 교체 저장

    // 이미 저장된 연도와 startYear부터 count년치가 모두 적재됐는지 — 기동 알림 생략 여부 판단용
    // DB 조회가 실패하면 false로 fail-open해 갱신 경로(호출부가 오류 알림 담당)로 넘긴다
    public boolean allYearsPresent(int startYear, int count) {
        try {
            for (int year : yearsToCheck(startYear, count)) {
                if (!yearPresent(year)) {
                    return false;
                }
            }
            return true;
        } catch (Exception e) {
            log.warn("캘린더 적재 여부 사전 확인 실패 — 기동 초기 적재로 진행: {}", e.getMessage());
            return false;
        }
    }

    // 연도별 데이터가 이미 있으면 스킵 — 재기동마다 불필요한 외부 API 재조회 방지
    public void refreshMissingYears(int startYear, int count) {
        refreshEach(yearsToCheck(startYear, count), year -> {
            if (!yearPresent(year)) refreshYear(year);
        });
    }

    // 적재 여부와 무관하게 startYear부터 count년치를 다시 받는다
    public void refreshYears(int startYear, int count) {
        refreshEach(IntStream.range(startYear, startYear + count).boxed().toList(), this::refreshYear);
    }

    // 적재 여부와 무관하게 해당 월만 다시 받는다
    public void refreshMonths(List<YearMonth> months) {
        refreshEach(months, this::refreshMonth);
    }

    private void refreshYear(int year) {
        log.info("{}년 시장 캘린더 갱신 시작 (Alpaca)", year);
        List<MarketCalendarTradingDay> tradingDays = calendarAdapter.fetchTradingDays(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31));
        marketCalendarStore.replaceSessionsByYear(year, tradingDays);
        log.info("{}년 시장 캘린더 갱신 완료: 거래일 {}일 적재", year, tradingDays.size());
    }

    private void refreshMonth(YearMonth month) {
        log.info("{}년 {}월 시장 캘린더 갱신 시작 (Alpaca)", month.getYear(), month.getMonthValue());
        List<MarketCalendarTradingDay> tradingDays = calendarAdapter.fetchTradingDays(month.atDay(1), month.atEndOfMonth());
        marketCalendarStore.replaceSessionsByMonth(month.getYear(), month.getMonthValue(), tradingDays);
        log.info("{}년 {}월 시장 캘린더 갱신 완료: 거래일 {}일 적재", month.getYear(), month.getMonthValue(), tradingDays.size());
    }

    // 한 연도·월의 실패가 나머지 갱신을 막지 않도록 끝까지 돌고, 실패한 대상을 모아 한 번에 던진다(관리자 알림 문구가 된다)
    private static <T> void refreshEach(Collection<T> targets, Consumer<T> refresh) {
        Map<T, RuntimeException> failures = new LinkedHashMap<>();
        for (T target : targets) {
            try {
                refresh.accept(target);
            } catch (RuntimeException e) {
                failures.put(target, e);
            }
        }
        if (failures.isEmpty()) return;
        IllegalStateException failure = new IllegalStateException("시장 캘린더 일부를 갱신하지 못했습니다. 실패 대상은 %s입니다.".formatted(failures));
        failures.values().forEach(failure::addSuppressed);
        throw failure;
    }

    private Set<Integer> yearsToCheck(int startYear, int count) {
        Set<Integer> years = new TreeSet<>(marketCalendarStore.findYearsWithHolidays());
        for (int i = 0; i < count; i++) {
            years.add(startYear + i);
        }
        return years;
    }

    private boolean yearPresent(int year) {
        return marketCalendarStore.countByYear(year) > 0
                && marketCalendarStore.hasCompleteSessionsForYear(year);
    }
}
