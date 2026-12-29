package com.kista.tradingcore.calendar.domain.model;

import com.kista.shared.platform.time.TimeZones;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.Optional;

public record MarketSessionTimes(Instant openAt, Instant closeAt) {

    // 마감 배치가 그날 주문을 넘겨받는 여유 — 마감 접수 시작 TradingBatchStep.ORDER_MARGIN(trading)과 같아야 한다.
    // calendar는 trading을 참조할 수 없어 값을 따로 두고 trading 쪽 CloseBatchTradeDateSwitchTest가 둘을 묶는다
    private static final Duration TRADE_DATE_SWITCH_MARGIN = Duration.ofMinutes(30);

    private static final LocalTime HOLIDAY_SWITCH_TIME = LocalTime.of(4, 30); // 세션이 없는 휴장일의 전환 시각(KST)

    // KST 거래일 전환은 오늘 세션 실제 마감 30분 전 — 휴장일(세션 없음)은 04:30 KST 경계로 폴백
    public static LocalDate nextTradeDate(ZonedDateTime now, Optional<MarketSessionTimes> todaySession) {
        ZonedDateTime nowKst = now.withZoneSameInstant(TimeZones.KST);
        LocalDate today = nowKst.toLocalDate();
        return todaySession
                .map(session -> nowKst.toInstant().isBefore(session.closeAt().minus(TRADE_DATE_SWITCH_MARGIN))
                        ? today : today.plusDays(1))
                .orElseGet(() -> nowKst.toLocalTime().isBefore(HOLIDAY_SWITCH_TIME) ? today : today.plusDays(1));
    }
}
