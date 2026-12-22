package com.kista.shared.platform.time;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

// 미국 일봉 확정 시각 규칙 — 정규 마감 16:00 + 통합 시세 지연 15분 뒤(뉴욕 16:16)라야 그날 봉이 완결된다
public final class DailyBarSettlement {

    private static final LocalTime SETTLED_AT = LocalTime.of(16, 16); // 뉴욕 시각

    // usSessionDate 봉이 확정되는 시각 — 캐시 만료처럼 시각 자체가 필요할 때
    public static Instant settledAt(LocalDate usSessionDate) {
        return usSessionDate.atTime(SETTLED_AT).atZone(TimeZones.NY).toInstant();
    }

    // usSessionDate 봉이 now 시점에 확정됐는지
    public static boolean isSettled(LocalDate usSessionDate, Instant now) {
        return !now.isBefore(settledAt(usSessionDate));
    }

    // now 시점에 확정 봉이 있을 수 있는 마지막 뉴욕 날짜 — 정산 뒤면 뉴욕 오늘, 전이면 어제(휴장일이면 그날 봉은 없다)
    public static LocalDate lastSettledDate(Instant now) {
        LocalDate nyToday = LocalDate.ofInstant(now, TimeZones.NY);
        return isSettled(nyToday, now) ? nyToday : nyToday.minusDays(1);
    }

    // 날짜를 now 시점의 마지막 확정 날짜 이하로 자른다 — 백테스트 종료일·조회 구간 끝 클램프
    public static LocalDate clampToSettled(LocalDate date, Instant now) {
        LocalDate lastSettled = lastSettledDate(now);
        return date.isAfter(lastSettled) ? lastSettled : date;
    }

    private DailyBarSettlement() {}
}
