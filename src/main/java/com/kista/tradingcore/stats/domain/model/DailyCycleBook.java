package com.kista.tradingcore.stats.domain.model;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

// 일별 사이클 장부 — 자산 곡선(EquityCurveService)과 투자 지수(InvestmentIndexCalculator)가 함께 쓰는 날짜별 스냅샷 정리.
// 사이클을 전략별 생성순으로 묶고, KST 일자마다 사이클당 마지막 스냅샷 하나만 남긴다.
// "그날 어느 사이클이 전략을 대표하나"는 EffectiveCycleRule 하나로 정한다.
public final class DailyCycleBook {

    private final Map<UUID, StrategyCycle> cycleById;
    private final Map<UUID, List<StrategyCycle>> cyclesByStrategy; // 전략별 생성순(EffectiveCycleRule.CYCLE_ORDER) 정렬
    private final Map<UUID, Integer> positionInStrategy; // 사이클 id → 전략 안 생성순 위치(앞뒤 조회용)
    private final NavigableMap<LocalDate, Map<UUID, CyclePosition>> lastByDate; // KST 일자 → 사이클별 그날 마지막 스냅샷
    private final Map<UUID, NavigableMap<LocalDate, CyclePosition>> lastByCycle; // 같은 내용을 사이클 → 일자로 뒤집은 것

    private DailyCycleBook(Map<UUID, StrategyCycle> cycleById, Map<UUID, List<StrategyCycle>> cyclesByStrategy,
                           NavigableMap<LocalDate, Map<UUID, CyclePosition>> lastByDate) {
        this.cycleById = cycleById;
        this.cyclesByStrategy = cyclesByStrategy;
        this.lastByDate = lastByDate;
        this.positionInStrategy = new HashMap<>();
        cyclesByStrategy.values().forEach(group -> {
            for (int index = 0; index < group.size(); index++) {
                positionInStrategy.put(group.get(index).id(), index);
            }
        });
        this.lastByCycle = new HashMap<>();
        lastByDate.forEach((date, byCycle) -> byCycle.forEach((cycleId, position) ->
                lastByCycle.computeIfAbsent(cycleId, _ -> new TreeMap<>()).put(date, position)));
    }

    // 같은 일자·사이클은 createdAt이 늦은 것, 같으면 입력에서 뒤의 것이 남는다.
    // 장부에 없는 사이클의 스냅샷도 일자는 남긴다(곡선은 그날 점을 찍는다) — 대표 사이클·체인에는 들어가지 않는다
    public static DailyCycleBook of(Collection<StrategyCycle> cycles, List<CyclePosition> positions) {
        Map<UUID, StrategyCycle> cycleById = cycles.stream()
                .collect(Collectors.toMap(StrategyCycle::id, Function.identity()));
        Map<UUID, List<StrategyCycle>> cyclesByStrategy = cycles.stream()
                .collect(Collectors.groupingBy(StrategyCycle::strategyId));
        cyclesByStrategy.replaceAll((_, group) -> group.stream().sorted(EffectiveCycleRule.CYCLE_ORDER).toList());

        NavigableMap<LocalDate, Map<UUID, CyclePosition>> lastByDate = new TreeMap<>();
        for (CyclePosition position : positions) {
            LocalDate date = position.createdAt().atZone(TimeZones.KST).toLocalDate();
            lastByDate.computeIfAbsent(date, _ -> new HashMap<>())
                    .merge(position.strategyCycleId(), position, DailyCycleBook::laterPosition);
        }
        return new DailyCycleBook(cycleById, cyclesByStrategy, lastByDate);
    }

    public StrategyCycle cycle(UUID cycleId) {
        return cycleById.get(cycleId);
    }

    // 전략 id → 그 전략 사이클(생성순)
    public Map<UUID, List<StrategyCycle>> cyclesByStrategy() {
        return Collections.unmodifiableMap(cyclesByStrategy);
    }

    // 스냅샷이 하나라도 있는 KST 일자(오름차순) — 장부에 없는 사이클 스냅샷의 일자 포함
    public NavigableSet<LocalDate> snapshotDates() {
        return Collections.unmodifiableNavigableSet(lastByDate.navigableKeySet());
    }

    // 한 사이클의 일자별 마지막 스냅샷
    public NavigableMap<LocalDate, CyclePosition> dailyLastOf(UUID cycleId) {
        return Collections.unmodifiableNavigableMap(lastByCycle.getOrDefault(cycleId, new TreeMap<>()));
    }

    // 전략에서 뒤 사이클이 없는(생성순 마지막) 사이클인지
    public boolean isLastOfStrategy(StrategyCycle cycle) {
        return nextOf(cycle) == null;
    }

    // 같은 전략에서 생성순 바로 앞 사이클 — 첫 사이클이면 null
    public StrategyCycle previousOf(StrategyCycle cycle) {
        return neighborOf(cycle, -1);
    }

    // 같은 전략에서 생성순 바로 뒤 사이클 — 마지막 사이클이면 null
    public StrategyCycle nextOf(StrategyCycle cycle) {
        return neighborOf(cycle, 1);
    }

    private StrategyCycle neighborOf(StrategyCycle cycle, int offset) {
        List<StrategyCycle> group = cyclesByStrategy.get(cycle.strategyId());
        int index = positionInStrategy.get(cycle.id()) + offset;
        return index < 0 || index >= group.size() ? null : group.get(index);
    }

    // 앞 사이클 종료일 = 다음 사이클 시작일인 연속 교체(청산 회전·VR 롤오버)
    public static boolean isContiguousTransition(StrategyCycle previous, StrategyCycle next) {
        return previous.isEnded() && previous.endDate().equals(next.startDate());
    }

    public Cursor cursor() {
        return new Cursor();
    }

    // 날짜를 앞으로만 옮기며 그때까지의 스냅샷을 이어 쓰는(carry-forward) 읽기 위치
    public final class Cursor {

        private final Iterator<Map.Entry<LocalDate, Map<UUID, CyclePosition>>> days = lastByDate.entrySet().iterator();
        private Map.Entry<LocalDate, Map<UUID, CyclePosition>> pending; // 아직 반영하지 않은 다음 스냅샷 일자
        private final Map<UUID, CyclePosition> latestByCycle = new HashMap<>();
        private final Map<UUID, List<StrategyCycle>> seenByStrategy = new HashMap<>(); // 스냅샷이 들어온 사이클(생성순)

        private Cursor() {}

        // date(포함)까지의 스냅샷 일자를 모두 반영한다
        public void advanceTo(LocalDate date) {
            while (true) {
                if (pending == null) {
                    if (!days.hasNext()) return;
                    pending = days.next();
                }
                if (pending.getKey().isAfter(date)) return;
                apply(pending.getValue());
                pending = null;
            }
        }

        private void apply(Map<UUID, CyclePosition> dayPositions) {
            latestByCycle.putAll(dayPositions);
            for (UUID cycleId : dayPositions.keySet()) {
                StrategyCycle cycle = cycleById.get(cycleId);
                if (cycle == null) continue;
                List<StrategyCycle> seen = seenByStrategy.getOrDefault(cycle.strategyId(), List.of());
                if (seen.stream().anyMatch(c -> c.id().equals(cycleId))) continue;
                List<StrategyCycle> grown = new ArrayList<>(seen);
                grown.add(cycle);
                grown.sort(EffectiveCycleRule.CYCLE_ORDER);
                seenByStrategy.put(cycle.strategyId(), List.copyOf(grown)); // 사본 교체 — 넘겨준 목록은 바뀌지 않는다
            }
        }

        // 지금까지 가장 최근 스냅샷 — 없으면 null
        public CyclePosition latest(UUID cycleId) {
            return latestByCycle.get(cycleId);
        }

        // 스냅샷이 들어온 같은 전략 사이클(생성순) — 체인
        public List<StrategyCycle> seen(UUID strategyId) {
            return seenByStrategy.getOrDefault(strategyId, List.of());
        }

        // 전략마다 EffectiveCycleRule이 고른 대표 사이클과 값 출처 — 둘 다 없는 전략은 빠진다
        public List<Slot> slots(LocalDate date) {
            List<Slot> slots = new ArrayList<>();
            for (var entry : cyclesByStrategy.entrySet()) {
                EffectiveCycleRule.Pick pick = EffectiveCycleRule.pick(entry.getValue(), seen(entry.getKey()), date);
                if (pick.started() == null && pick.source() == null) continue;
                CyclePosition position = pick.source() == null ? null : latestByCycle.get(pick.source().id());
                slots.add(new Slot(entry.getKey(), pick.started(), pick.source(), position));
            }
            return slots;
        }
    }

    // started: 시작일이 지난 가장 나중 사이클(없으면 null), source: 값을 읽은 사이클(스냅샷이 없으면 null), position: source의 이어 쓴 스냅샷
    public record Slot(UUID strategyId, StrategyCycle started, StrategyCycle source, CyclePosition position) {

        // 대표 사이클 자신의 값이 아니라 앞 사이클 값을 이어 쓰는 중인지
        public boolean carried() {
            return source != null && started != null && !source.id().equals(started.id());
        }
    }

    private static CyclePosition laterPosition(CyclePosition first, CyclePosition second) {
        return first.createdAt().isAfter(second.createdAt()) ? first : second;
    }
}
