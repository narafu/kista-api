package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.application.service.SessionTradeDates;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;

// VR 다음 롤오버 일정 — 롤오버 실행(VrCycleRolloverService)과 예정값 조회(VrStrategyDetailService)가 같은 규칙을 쓴다
// dueDate: 직전 롤오버일 + 주기, rolloverDate: due일 이전(당일 포함) 마지막 거래일, weeks: 현재 사이클 시작부터 due일까지 일정상 주수
record VrRolloverSchedule(LocalDate dueDate, LocalDate rolloverDate, long weeks) {

    // cycleDetail: 사이클이 열린 버전 — 첫 주기, activeDetail: 활성 버전 — 롤오버 뒤 열릴 사이클의 주기. 시작일이 없으면 null
    // 장기 정지·보류로 롤오버일이 여러 번 지났으면 가장 최근에 지난 것 하나로 넘긴다 — 하나씩 넘기면 재개 뒤 며칠 연속 롤오버하며 적립·인출이 밀린 횟수만큼 원장에 잡힌다
    // 지난 주기는 매번 롤오버했을 때처럼 직전 롤오버일(휴장으로 앞당겨진 실제 날짜)에서 이어 센다 — 시작일의 배수로 세면 새 사이클의 due일이 이미 지나 한 번 더 롤오버한다
    static @Nullable VrRolloverSchedule next(StrategyVrDetail cycleDetail, StrategyVrDetail activeDetail, @Nullable LocalDate cycleStart,
                                             LocalDate today, MarketCalendarPort calendar) {
        if (cycleStart == null) return null;
        // 지난 주기마다 캘린더를 조회한다 — 장기 정지 전략만 여러 번 돌아 따로 묶지 않는다
        VrRolloverSchedule latest = after(cycleStart, cycleDetail.intervalWeeks(), 0, calendar);
        while (!today.isBefore(latest.rolloverDate())) {
            VrRolloverSchedule following = after(latest.rolloverDate(), activeDetail.intervalWeeks(), latest.weeks(), calendar);
            // 아직 안 왔으면 여기까지. 앞으로 가지 않는 일정(긴 휴장)은 무한 반복을 막는다
            if (today.isBefore(following.rolloverDate()) || !following.rolloverDate().isAfter(latest.rolloverDate())) break;
            latest = following;
        }
        return latest;
    }

    // 탐색 범위 안에 개장일이 없으면(캘린더 미적재) 앞당기지 않고 due일 그대로 둔다
    private static VrRolloverSchedule after(LocalDate base, int intervalWeeks, long weeksBefore, MarketCalendarPort calendar) {
        LocalDate dueDate = base.plusWeeks(intervalWeeks);
        return new VrRolloverSchedule(dueDate, SessionTradeDates.lastOpenOnOrBefore(dueDate, calendar).orElse(dueDate), weeksBefore + intervalWeeks);
    }
}
