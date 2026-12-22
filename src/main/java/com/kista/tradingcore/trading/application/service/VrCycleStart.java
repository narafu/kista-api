package com.kista.tradingcore.trading.application.service;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.application.service.SessionTradeDates;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

// VR 사이클이 그 시각에 이미 매매를 시작했는지 — 시작 전 현금 조정은 개장 pool에 그대로 두고(VrOpeningPool), 시작 전 재설정은 그 사이클에 바로 붙인다(VrReconfigureService)
// 최초 사이클: 첫 매매 거래일 세션의 개장 시각부터 시작(SessionTradeDates.firstSessionOpenAfter) — 시작일 저녁·주말·휴장일에 넣은 돈도 첫 사이클 한도에 들어간다
// 롤오버로 열린 사이클: 그 시각의 거래일이 시작일 뒤면 시작 — 롤오버 직후 조정·재설정은 다음 롤오버부터(기존 규칙 그대로)
// 최초 사이클의 첫 개장 시각을 읽지 못하면(캘린더 미적재) 롤오버 사이클 규칙으로 낮춘다 — 상세·목록·주문 계산을 막지 않는다
public final class VrCycleStart {

    private VrCycleStart() {
    }

    // tradeDateAt: 시각 → 그 시각의 거래일(SessionTradeDates.tradeDateResolver) — 시작일 당일 시각에만 부른다. 첫 개장 시각은 처음 물을 때 한 번만 읽는다
    public static Predicate<Instant> startedAt(StrategyCycle cycle, boolean firstCycle, MarketCalendarPort calendar,
                                               Function<Instant, LocalDate> tradeDateAt) {
        Predicate<Instant> byTradeDate = at -> byTradeDate(cycle, at, tradeDateAt);
        if (!firstCycle) return byTradeDate;
        return new Predicate<>() {
            private Optional<Instant> firstOpen; // 지연 조회 — 개장 행에 조정이 없으면 캘린더를 읽지 않는다

            @Override
            public boolean test(Instant at) {
                if (firstOpen == null) firstOpen = SessionTradeDates.firstSessionOpenAfter(cycle.startDate(), calendar);
                return firstOpen.map(openAt -> !at.isBefore(openAt)).orElseGet(() -> byTradeDate.test(at));
            }
        };
    }

    // 거래일은 그 시각의 KST 날짜이거나 다음 날이다 — KST 날짜가 시작일과 다르면 세션 조회 없이 판정되고(앞이면 시작 전, 뒤면 시작 후),
    // 시작일 당일만 실제 마감 경계로 갈린다
    private static boolean byTradeDate(StrategyCycle cycle, Instant at, Function<Instant, LocalDate> tradeDateAt) {
        LocalDate kstDate = at.atZone(TimeZones.KST).toLocalDate();
        if (!kstDate.equals(cycle.startDate())) {
            return kstDate.isAfter(cycle.startDate());
        }
        return cycle.hasStartedBy(tradeDateAt.apply(at));
    }
}
