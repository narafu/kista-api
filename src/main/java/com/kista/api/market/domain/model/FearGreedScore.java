package com.kista.api.market.domain.model;

import java.math.BigDecimal;
import java.math.RoundingMode;

// 공포탐욕지수 점수(0~100) — 외부 응답을 받아들이기 전에 범위를 확인하는 단일 지점.
// 범위 밖·비유한 값은 단위 변경 등 응답 형식 변화로 보고 거부한다(그대로 저장·판정하면 조건이 엉뚱하게 참이 된다)
public record FearGreedScore(BigDecimal value) {

    private static final BigDecimal MAX = BigDecimal.valueOf(100);

    public FearGreedScore {
        if (value == null || value.signum() < 0 || value.compareTo(MAX) > 0) {
            throw new IllegalArgumentException("공포탐욕지수(%s)는 0~100이어야 합니다.".formatted(value));
        }
    }

    public static FearGreedScore of(double raw) {
        if (!Double.isFinite(raw)) {
            throw new IllegalArgumentException("공포탐욕지수(%s)가 숫자가 아닙니다.".formatted(raw));
        }
        return new FearGreedScore(BigDecimal.valueOf(raw));
    }

    // DB 스냅샷 저장용 정수(반올림)
    public int rounded() {
        return value.setScale(0, RoundingMode.HALF_UP).intValueExact();
    }
}
