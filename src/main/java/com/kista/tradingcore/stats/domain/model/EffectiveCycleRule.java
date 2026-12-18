package com.kista.tradingcore.stats.domain.model;

import com.kista.tradingcore.trading.domain.model.StrategyCycle;

import java.time.LocalDate;
import java.util.List;

// 그날 전략을 대표하는 "유효 사이클"을 고르는 규칙. 곡선과 지수가 일부 전환 경우에 서로 다르게 고른다(findings/25 갈림 2b·4·5).
// 규칙을 하나로 합칠지는 사용자 결정 대기(로드맵 N15 확인 1건)라, 지금은 두 규칙을 그대로 둔다.
public enum EffectiveCycleRule {

    // 자산 곡선 — 스냅샷이 들어온 사이클 중 가장 나중 것. 다음 사이클 스냅샷이 오기 전까지 앞 사이클 값을 이어 쓴다
    LATEST_WITH_SNAPSHOT {
        @Override
        StrategyCycle pick(List<StrategyCycle> ordered, List<StrategyCycle> seen, LocalDate date) {
            return seen.isEmpty() ? null : seen.getLast();
        }
    },

    // 투자 지수 — 시작일이 지난 가장 나중 사이클. 종료 사이클은 연속 교체면 종료일까지, 아니면 종료일 전날까지만 대표한다
    STARTED_BY_DATE {
        @Override
        StrategyCycle pick(List<StrategyCycle> ordered, List<StrategyCycle> seen, LocalDate date) {
            StrategyCycle candidate = null;
            int candidateIndex = -1;
            for (int index = 0; index < ordered.size(); index++) {
                StrategyCycle cycle = ordered.get(index);
                if (date.isBefore(cycle.startDate())) {
                    continue; // 생성순이라 뒤 사이클의 startDate가 더 이를 수 있다(시작예정일 전 재설정)
                }
                candidate = cycle;
                candidateIndex = index;
            }
            if (candidate == null) {
                return null;
            }
            if (!candidate.isEnded()) {
                return candidate;
            }
            boolean contiguousReplacement = candidateIndex + 1 < ordered.size()
                    && DailyCycleBook.isContiguousTransition(candidate, ordered.get(candidateIndex + 1));
            if (!contiguousReplacement) {
                return date.isBefore(candidate.endDate()) ? candidate : null;
            }
            return !date.isAfter(candidate.endDate()) ? candidate : null;
        }
    };

    // ordered: 전략 사이클 전체(생성순), seen: 그중 date까지 스냅샷이 들어온 사이클(생성순).
    // 규칙마다 쓰는 인자가 다르다 — LATEST_WITH_SNAPSHOT은 seen만, STARTED_BY_DATE는 ordered·date만 본다
    abstract StrategyCycle pick(List<StrategyCycle> ordered, List<StrategyCycle> seen, LocalDate date);
}
