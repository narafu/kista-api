package com.kista.tradingcore.stats.domain.backtest;

import com.kista.tradingcore.stats.domain.model.DailyCandle;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

// DCA 엔진 시장 입력 — 도메인 엔진은 I/O를 못 하므로 서비스가 미리 조달한다
public record DcaMarketInputs(
        List<DailyCandle> indicatorCandles,  // 지표용 배당 수정(ALL) 일봉 — 시작일 이전 워밍업 포함, 날짜 오름차순
        DailyCandle planOnlyCandle,          // 시작일 직전 세션(분할 수정) — 첫 세션 회차를 계획만 하는 캔들, 없으면 null
        Map<LocalDate, BigDecimal> fearGreed, // 계획일(US 세션 D) → 그 장 마감 뒤 다음 개장 배치 전 공포탐욕지수, 없으면 키 없음
        Predicate<LocalDate> isOpen          // US 세션 개장 여부 — 실행일 판정용(조회 구간 밖은 시장 캘린더)
) {
    public DcaMarketInputs {
        indicatorCandles = List.copyOf(indicatorCandles);
        fearGreed = Map.copyOf(fearGreed);
    }
}
