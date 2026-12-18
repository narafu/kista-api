package com.kista.tradingcore.stats.domain.model;

import com.kista.tradingcore.trading.domain.model.StrategyCycle;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;

// 그날 전략을 대표하는 "유효 사이클" — 자산 곡선과 투자 지수가 함께 쓰는 하나의 규칙(로드맵 N15 확인, 2026-12-18 사용자 결정, findings/25 5절 권고).
// 시작일이 지난 가장 나중 사이클(생성순)이 전략을 대표하고, 그 사이클에 아직 스냅샷이 없으면 그보다 앞선 사이클 중 스냅샷이 있는 가장 나중 것의 값을 이어 쓴다.
// 사이클이 끝난 뒤 전략을 언제까지 셀지(종료일·공백 기간)는 두 계산의 모델이 달라 각자 정한다(EquityCurveService, InvestmentIndexCalculator).
public final class EffectiveCycleRule {

    // 사이클 신구(생성순) — createdAt(null이면 가장 오래됨), 동률은 UUIDv7 id(시간순)로 깬다. 포트 조회 순서와 같다
    public static final Comparator<StrategyCycle> CYCLE_ORDER = Comparator
            .comparing(StrategyCycle::createdAt, Comparator.nullsFirst(Comparator.naturalOrder()))
            .thenComparing(StrategyCycle::id);

    private EffectiveCycleRule() {}

    // started: 시작일이 지난 가장 나중 사이클(없으면 null). source: 값을 읽을 사이클 — started 이하 생성순에서 스냅샷이 있는 가장 나중 것.
    // 시작한 사이클이 없으면(시작예정일 전 등록 스냅샷만 있다) source는 스냅샷이 있는 가장 나중 사이클이다 — 지수는 started가 없으면 전략을 빼므로 곡선만 쓴다
    public record Pick(StrategyCycle started, StrategyCycle source) {}

    // ordered: 전략 사이클 전체(생성순), seen: 그중 date까지 스냅샷이 들어온 사이클(생성순)
    public static Pick pick(List<StrategyCycle> ordered, List<StrategyCycle> seen, LocalDate date) {
        StrategyCycle started = null;
        for (StrategyCycle cycle : ordered) {
            if (!date.isBefore(cycle.startDate())) {
                started = cycle; // 생성순이라 뒤 사이클의 startDate가 더 이를 수 있다(시작예정일 전 재설정) — 끝까지 본다
            }
        }
        StrategyCycle source = null;
        for (StrategyCycle cycle : seen) {
            if (started == null || CYCLE_ORDER.compare(cycle, started) <= 0) {
                source = cycle;
            }
        }
        return new Pick(started, source);
    }
}
