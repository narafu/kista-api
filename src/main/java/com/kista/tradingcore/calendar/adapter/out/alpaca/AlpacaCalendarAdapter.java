package com.kista.tradingcore.calendar.adapter.out.alpaca;

import com.kista.shared.platform.alpaca.AlpacaProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.kista.tradingcore.calendar.domain.model.MarketCalendarTradingDay;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

// Alpaca 시장 캘린더 조회 — 저장은 MarketCalendarRefreshService가 한다
@Slf4j
@Component
@RequiredArgsConstructor
public class AlpacaCalendarAdapter {

    private static final String CALENDAR_PATH = "/v2/calendar";

    private final RestClient marketAlpacaRestClient;
    private final AlpacaProperties alpacaProperties;

    // [start, end] 구간의 거래일과 개장·마감 시각 — 빈 응답이나 잘못된 항목이 하나라도 있으면 예외
    public List<MarketCalendarTradingDay> fetchTradingDays(LocalDate start, LocalDate end) {
        String url = UriComponentsBuilder
                .fromPath(CALENDAR_PATH)
                .queryParam("start", start.toString())
                .queryParam("end", end.toString())
                .toUriString();

        List<CalendarEntry> entries = marketAlpacaRestClient.get()
                .uri(url)
                .header("APCA-API-KEY-ID", alpacaProperties.apiKey())
                .header("APCA-API-SECRET-KEY", alpacaProperties.apiSecret())
                .retrieve()
                .body(new ParameterizedTypeReference<List<CalendarEntry>>() {});
        log.info("{} ~ {} 거래일 {}건 수신", start, end, entries == null ? 0 : entries.size());
        if (entries == null || entries.isEmpty()) {
            throw new IllegalStateException("빈 시장 캘린더 응답: " + start + " ~ " + end);
        }
        Set<LocalDate> dates = new HashSet<>();
        return entries.stream().map(entry -> {
            try {
                if (entry == null || entry.date() == null || entry.open() == null || entry.close() == null) {
                    throw new IllegalStateException("시장 캘린더 일자 또는 시각 누락");
                }
                LocalDate date = LocalDate.parse(entry.date());
                LocalTime open = LocalTime.parse(entry.open());
                LocalTime close = LocalTime.parse(entry.close());
                if (date.isBefore(start) || date.isAfter(end) || date.getDayOfWeek() == DayOfWeek.SATURDAY
                        || date.getDayOfWeek() == DayOfWeek.SUNDAY || !dates.add(date) || !open.isBefore(close)) {
                    throw new IllegalStateException("잘못된 시장 캘린더 항목: " + entry);
                }
                return new MarketCalendarTradingDay(date, open, close);
            } catch (DateTimeParseException e) {
                throw new IllegalStateException("잘못된 시장 캘린더 일자 또는 시각: " + entry, e);
            }
        }).toList();
    }

    // Alpaca GET /v2/calendar 응답 단일 항목
    record CalendarEntry(@JsonProperty("date") String date,
                         @JsonProperty("open") String open,
                         @JsonProperty("close") String close) {}
}
