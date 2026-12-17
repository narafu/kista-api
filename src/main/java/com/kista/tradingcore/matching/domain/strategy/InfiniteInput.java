package com.kista.tradingcore.matching.domain.strategy;

import java.math.BigDecimal;

// INFINITE 전략 전용 입력
// divisionCount: 전략 버전 상세값 (없으면 기본 분할 수)
// prevClosePrice: 전일종가 (0회차 진입 방향 판단용)
// starPointPrice: 리버스모드 별지점 (직전 5거래일 종가 평균, 리버스모드 2일차+에서만 non-null)
// isReverseMode: 오늘의 리버스모드 여부 (cycle_position 최신 행에서 판단)
// isFirstReverseDay: 리버스모드 진입 첫날 여부 (직전 행이 일반모드였음)
public record InfiniteInput(
        Integer divisionCount,
        BigDecimal prevClosePrice,
        BigDecimal starPointPrice,
        boolean isReverseMode,
        boolean isFirstReverseDay
) implements PlanInput {}
