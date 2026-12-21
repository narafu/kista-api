package com.kista.tradingcore.calendar.domain.model;

import com.kista.shared.platform.time.TimeZones;

import java.time.*;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.modulith.NamedInterface;

@NamedInterface("api")
public record DstInfo(
        boolean isDst,      // 미국 뉴욕 기준 일광절약시간(DST) 적용 여부
        Instant orderAt,    // 주문 시각 (KST): DST=04:30, 비DST=05:30
        Instant postClose,  // 시장 마감 20분 뒤 체결 확인 시각 (KST): DST=05:20, 비DST=06:20 — 공용 시세 SIP 일봉이 마감 16분 뒤 정산
        Instant marketOpen  // 미 정규장 개장 시각 (KST): DST=22:30, 비DST=23:30
) {

    private static final ZoneId KST = TimeZones.KST;

    // --- KST 시각표 SSOT: DST 여부에 따른 각 이벤트 시각 ---

    // 마감 배치 주문 시각
    private static LocalTime orderTime(boolean isDst)      { return isDst ? LocalTime.of(4, 30)  : LocalTime.of(5, 30); }
    // 장마감 후 체결 확인 시각
    private static LocalTime postCloseTime(boolean isDst)  { return isDst ? LocalTime.of(5, 20)  : LocalTime.of(6, 20); }
    // 미 정규장 개장 시각 (NY 09:30)
    private static LocalTime marketOpenTime(boolean isDst) { return isDst ? LocalTime.of(22, 30) : LocalTime.of(23, 30); }
    // 장마감 시각 — BLOCKED 구간 시작
    private static LocalTime marketCloseTime(boolean isDst)    { return isDst ? LocalTime.of(5, 0)  : LocalTime.of(6, 0); }
    // 프리마켓 시작 시각 — BLOCKED 구간 끝
    private static LocalTime premarketStartTime(boolean isDst) { return isDst ? LocalTime.of(17, 0) : LocalTime.of(18, 0); }

    private static boolean resolveDst(Instant instant) {
        return TimeZones.NY.getRules().isDaylightSavings(instant);
    }

    private static Instant atKst(LocalDate date, LocalTime time) {
        return date.atTime(time).atZone(KST).toInstant();
    }

    // 시각 주입식 판단 — 프리마켓+정규장(DIRECT)인지, 장마감~프리마켓 전(BLOCKED)인지
    MarketSession sessionAt(DayOfWeek day, LocalTime time) {
        if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) return MarketSession.BLOCKED;
        // blocked: [marketClose, premarketStart)
        if (!time.isBefore(marketCloseTime(isDst)) && time.isBefore(premarketStartTime(isDst))) {
            return MarketSession.BLOCKED;
        }
        return MarketSession.DIRECT;
    }

    // 주어진 KST 시각 기준 정규장 진행 중 여부
    public boolean isRegularSessionActiveAt(ZonedDateTime nowKst) {
        return isRegularSessionActiveAt(nowKst.getDayOfWeek(), nowKst.toLocalTime());
    }

    // 시각 주입식 판단 — isRegularSessionActiveAt 공용
    boolean isRegularSessionActiveAt(DayOfWeek day, LocalTime time) {
        if (sessionAt(day, time) == MarketSession.BLOCKED) return false;
        // marketOpen~자정~marketClose 래핑 구간만 정규장 진행 중 (그 외 DIRECT 구간은 프리마켓)
        return !time.isBefore(marketOpenTime(isDst)) || time.isBefore(marketCloseTime(isDst));
    }

    // 가장 최근에 실제로 개장한 정규장의 개장 시각 — marketOpen 필드는 "오늘 날짜" 고정이라
    // 자정~개장 전 사이에 호출하면 미래 시각(오늘 저녁 개장)을 가리키므로 전날로 롤백한다 (nextTradeDate와 동일 패턴)
    public Instant lastSessionOpenInstantAt(ZonedDateTime nowKst) {
        LocalDate date = nowKst.toLocalTime().isBefore(marketOpenTime(isDst))
                ? nowKst.toLocalDate().minusDays(1)
                : nowKst.toLocalDate();
        return atKst(date, marketOpenTime(isDst));
    }

    // 주어진 KST 시각 기준 당일 DstInfo 산출
    public static DstInfo calculate(ZonedDateTime nowKst) {
        boolean isDst = resolveDst(nowKst.toInstant());
        LocalDate date = nowKst.toLocalDate();
        return new DstInfo(isDst,
                atKst(date, orderTime(isDst)),
                atKst(date, postCloseTime(isDst)),
                atKst(date, marketOpenTime(isDst)));
    }

    // 주어진 KST 시각 기준 거래일 — 재기동 재개 등 시각을 이미 들고 있는 호출부용 (계산은 KstTradeDates SSOT)
    public static LocalDate nextTradeDate(ZonedDateTime nowKst) {
        return KstTradeDates.nextTradeDate(nowKst);
    }

    // 시각 주입식 판단 — nextTradeDate 공용
    static LocalDate nextTradeDateAt(LocalDate today, LocalTime now) {
        return KstTradeDates.nextTradeDateAt(today, now);
    }

    // 시각 주입식 판단 — 오늘 시작 전략을 그날 개장 배치(미 정규장 개장, DST 22:30·비DST 23:30 KST) 이후에 등록했는지
    // 개장 배치가 개장 시각에 대상 전략을 확정하므로(06 D1) 그 뒤 등록분은 그날 밤 AT_OPEN 주문(INFINITE 지정가 매도·VR 사다리)이 자동 생성되지 않는다
    public static boolean openBatchMissedAt(LocalDate scheduledStart, ZonedDateTime nowKst) {
        DayOfWeek day = nowKst.getDayOfWeek();
        return scheduledStart.equals(nowKst.toLocalDate())
                && day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY
                && !nowKst.toLocalTime().isBefore(marketOpenTime(resolveDst(nowKst.toInstant())));
    }

    // orderAt과 같은 KST 일자의 장마감 시각 — 재개 시 마감 접수 마감 판정용
    public Instant marketCloseAt() {
        return atKst(orderAt.atZone(KST).toLocalDate(), marketCloseTime(isDst));
    }
}
