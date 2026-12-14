package com.kista.tradingcore.calendar.domain.model;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import org.springframework.modulith.NamedInterface;

// KST 거래일 계산 — 고정 04:30 KST 경계. 거래일 기본 경계는 실제 마감 30분 전(SessionTradeDates)이고, 이 고정값은 세션이 없는 휴장일 폴백과 개장 배치 재개 판정에만 쓴다.
// US 거래일 변환은 UsTradeDates(어댑터 전용)와 무관하다.
@NamedInterface("api")
public final class KstTradeDates {

    // 매매일 경계 기준 시각 — 04:30 이후면 당일 배치는 이미 계획 완료 → 다음 세션(익일)이 preview 대상
    public static final LocalTime SCHEDULER_RUN_TIME = LocalTime.of(4, 30);

    // 주어진 KST 시각 기준 거래일
    public static LocalDate nextTradeDate(ZonedDateTime nowKst) {
        return nextTradeDateAt(nowKst.toLocalDate(), nowKst.toLocalTime());
    }

    // 시각 주입식 판단 — nextTradeDate 공용
    public static LocalDate nextTradeDateAt(LocalDate today, LocalTime now) {
        return now.isBefore(SCHEDULER_RUN_TIME) ? today : today.plusDays(1);
    }

    private KstTradeDates() {}
}
