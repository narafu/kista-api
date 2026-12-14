package com.kista.tradingcore.stats.application;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.stats.domain.model.InvestmentPoint;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

public final class InvestmentIndexCalculator {

    private static final int SCALE = 10; // 수익률과 투자지수 계산 정밀도
    private static final RoundingMode ROUNDING_MODE = RoundingMode.HALF_UP; // 통계 반올림 기준
    private static final BigDecimal INITIAL_INDEX = new BigDecimal("100.0000000000"); // 최초 투자지수

    public List<InvestmentPoint> calculate(List<StrategyCycle> cycles, List<CyclePosition> positions,
                                           List<CycleCapitalEvent> events, LocalDate from, LocalDate to) {
        if (cycles.isEmpty() || from.isAfter(to)) {
            return List.of();
        }

        Map<UUID, StrategyCycle> cycleById = cycles.stream()
                .collect(Collectors.toMap(StrategyCycle::id, Function.identity()));
        // 전략별 사이클을 생성순으로 한 번만 정렬해 흐름·평가 계산이 공유한다
        Map<UUID, List<StrategyCycle>> cyclesByStrategy = cycles.stream()
                .collect(Collectors.groupingBy(StrategyCycle::strategyId));
        cyclesByStrategy.replaceAll((strategyId, strategyCycles) -> strategyCycles.stream()
                .sorted(InvestmentIndexCalculator::compareCycles)
                .toList());

        Map<LocalDate, BigDecimal> flows = buildExternalFlows(cyclesByStrategy, cycleById, positions, events);
        // 일별 USD 평가액과 외부 현금흐름을 분리한 뒤 시간가중수익률을 계산한다.
        List<DailyValuation> valuations = buildDailyValuations(cycleById, cyclesByStrategy, positions, from, to, flows);
        return compoundDailyReturns(valuations, flows);
    }

    private List<DailyValuation> buildDailyValuations(
            Map<UUID, StrategyCycle> cycleById, Map<UUID, List<StrategyCycle>> cyclesByStrategy,
            List<CyclePosition> positions, LocalDate from, LocalDate to, Map<LocalDate, BigDecimal> flows) {
        NavigableMap<LocalDate, Map<UUID, CyclePosition>> positionsByDate = new TreeMap<>();

        // 입력 순서와 무관하게 같은 KST 일자의 사이클별 마지막 스냅샷만 남긴다.
        for (CyclePosition position : positions) {
            if (!cycleById.containsKey(position.strategyCycleId())) {
                continue;
            }
            LocalDate date = position.createdAt().atZone(TimeZones.KST).toLocalDate();
            if (date.isAfter(to)) {
                continue;
            }
            positionsByDate.computeIfAbsent(date, _ -> new HashMap<>())
                    .merge(position.strategyCycleId(), position, InvestmentIndexCalculator::laterPosition);
        }

        Map<UUID, CyclePosition> latestByCycle = new HashMap<>();
        positionsByDate.headMap(from, false).values().forEach(latestByCycle::putAll);

        List<DailyValuation> valuations = new ArrayList<>();
        boolean hasPreviousValuation = false;
        for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1)) {
            Map<UUID, CyclePosition> dailyPositions = positionsByDate.get(date);
            if (dailyPositions != null) {
                latestByCycle.putAll(dailyPositions);
            }

            // 같은 전략은 교체일의 신규 사이클을 선택하고, 최종 종료일에는 포트폴리오에서 제외한다.
            Map<UUID, StrategyCycle> activeByStrategy = new HashMap<>();
            for (var entry : cyclesByStrategy.entrySet()) {
                StrategyCycle active = activeCycleOn(entry.getValue(), date);
                if (active != null) {
                    activeByStrategy.put(entry.getKey(), active);
                }
            }

            BigDecimal value = BigDecimal.ZERO;
            boolean complete = !activeByStrategy.isEmpty();
            for (StrategyCycle cycle : activeByStrategy.values()) {
                CyclePosition position = latestByCycle.get(cycle.id());
                BigDecimal cycleValue = position == null ? null : position.totalAssetAtCloseOrNull();
                if (cycleValue == null) {
                    complete = false;
                    break;
                }
                value = value.add(cycleValue);
            }
            if (complete) {
                valuations.add(new DailyValuation(date, value));
                hasPreviousValuation = true;
            } else if (activeByStrategy.isEmpty()
                    && hasPreviousValuation
                    && flows.getOrDefault(date, BigDecimal.ZERO).signum() < 0) {
                // 활성 전략이 모두 종료되는 음수 흐름일만 0인 교체 후 평가액을 허용한다.
                valuations.add(new DailyValuation(date, BigDecimal.ZERO));
            }
        }
        return valuations;
    }

    private Map<LocalDate, BigDecimal> buildExternalFlows(
            Map<UUID, List<StrategyCycle>> cyclesByStrategy, Map<UUID, StrategyCycle> cycleById,
            List<CyclePosition> positions, List<CycleCapitalEvent> events) {
        Map<LocalDate, BigDecimal> flows = new HashMap<>();
        Map<UUID, NavigableMap<LocalDate, BigDecimal>> valuesByCycle =
                buildCompleteValuesByCycle(cycleById, positions);
        addCapitalEventFlows(flows, cycleById, valuesByCycle, positions, events);

        // 전략 최초 진입, 내부 사이클 교체, 최종 종료를 하나의 연속된 외부흐름으로 기록한다.
        for (List<StrategyCycle> ordered : cyclesByStrategy.values()) {
            addEntryFlow(flows, ordered.getFirst(), valuesByCycle.get(ordered.getFirst().id()));

            for (int index = 1; index < ordered.size(); index++) {
                StrategyCycle previous = ordered.get(index - 1);
                StrategyCycle next = ordered.get(index);
                if (isContiguousTransition(previous, next)) {
                    BigDecimal previousValue = lastCompleteValue(
                            valuesByCycle.get(previous.id()), next.startDate());
                    BigDecimal nextValue = entryValue(valuesByCycle.get(next.id()), next.startDate());
                    if (previousValue != null && nextValue != null) {
                        flows.merge(next.startDate(), nextValue.subtract(previousValue), BigDecimal::add);
                    }
                } else {
                    addExitFlow(flows, previous, valuesByCycle.get(previous.id()));
                    addEntryFlow(flows, next, valuesByCycle.get(next.id()));
                }
            }

            StrategyCycle last = ordered.getLast();
            addExitFlow(flows, last, valuesByCycle.get(last.id()));
        }
        return flows;
    }

    // 투자금 추가·인출 흐름 규칙: ① 금액은 시장가 변화(예수금 증감 + 보유 증감 × 행 종가) — 복원 가상 스냅샷의 평가와 같은 가격이라 당일 수익이 0이 된다
    // ② 날짜는 KST 일자 ③ 진입 평가일 이하 이벤트는 진입 흐름(entryValue)에 이미 포함돼 제외한다
    // ④ 행 종가가 없으면(종가 전 등록 행) 보유 증감은 이벤트 이후 같은 사이클의 첫 종가로 평가한다 — 그 종가일이 다음 완전평가라 흐름이 그 평가에 맞물린다
    private static void addCapitalEventFlows(
            Map<LocalDate, BigDecimal> flows, Map<UUID, StrategyCycle> cycleById,
            Map<UUID, NavigableMap<LocalDate, BigDecimal>> valuesByCycle,
            List<CyclePosition> positions, List<CycleCapitalEvent> events) {
        Map<UUID, CyclePosition> positionById = new HashMap<>();
        positions.forEach(position -> positionById.putIfAbsent(position.id(), position));
        Map<UUID, NavigableMap<Instant, BigDecimal>> closesByCycle = buildClosesByCycle(positions);
        for (CycleCapitalEvent event : events) {
            StrategyCycle cycle = cycleById.get(event.strategyCycleId());
            CyclePosition row = positionById.get(event.cyclePositionId());
            NavigableMap<LocalDate, BigDecimal> values = valuesByCycle.get(event.strategyCycleId());
            if (cycle == null || row == null || values == null || values.isEmpty()) {
                continue;
            }
            LocalDate date = event.occurredAt().atZone(TimeZones.KST).toLocalDate();
            if (!date.isAfter(entryDate(values, cycle.startDate()))) {
                continue;
            }
            BigDecimal flow = event.depositDelta();
            if (event.holdingsDelta().signum() != 0) {
                BigDecimal price = row.closingPrice() != null
                        ? row.closingPrice()
                        : firstCloseAtOrAfter(closesByCycle.get(cycle.id()), event.occurredAt());
                // 이후 종가도 없으면 그 뒤 평가가 모두 불완전해 주식분 흐름은 쓰이지 않는다 — 예수금분만 남긴다
                if (price != null) {
                    flow = flow.add(event.holdingsDelta().multiply(price));
                }
            }
            flows.merge(date, flow, BigDecimal::add);
        }
    }

    // 사이클별 종가가 있는 스냅샷의 시각 → 종가
    private static Map<UUID, NavigableMap<Instant, BigDecimal>> buildClosesByCycle(List<CyclePosition> positions) {
        Map<UUID, NavigableMap<Instant, BigDecimal>> closesByCycle = new HashMap<>();
        for (CyclePosition position : positions) {
            if (position.closingPrice() != null) {
                closesByCycle.computeIfAbsent(position.strategyCycleId(), _ -> new TreeMap<>())
                        .put(position.createdAt(), position.closingPrice());
            }
        }
        return closesByCycle;
    }

    // 이벤트 시각 이후(같은 시각 포함) 첫 종가 — 없으면 null
    private static BigDecimal firstCloseAtOrAfter(NavigableMap<Instant, BigDecimal> closes, Instant occurredAt) {
        if (closes == null) {
            return null;
        }
        Map.Entry<Instant, BigDecimal> entry = closes.ceilingEntry(occurredAt);
        return entry == null ? null : entry.getValue();
    }

    private static void addEntryFlow(Map<LocalDate, BigDecimal> flows, StrategyCycle cycle,
                                     NavigableMap<LocalDate, BigDecimal> values) {
        BigDecimal value = entryValue(values, cycle.startDate());
        if (value != null) {
            flows.merge(cycle.startDate(), value, BigDecimal::add);
        }
    }

    private static void addExitFlow(Map<LocalDate, BigDecimal> flows, StrategyCycle cycle,
                                    NavigableMap<LocalDate, BigDecimal> values) {
        if (!cycle.isEnded()) {
            return;
        }
        BigDecimal value = lastCompleteValue(values, cycle.endDate());
        if (value != null) {
            flows.merge(cycle.endDate(), value.negate(), BigDecimal::add);
        }
    }

    private Map<UUID, NavigableMap<LocalDate, BigDecimal>> buildCompleteValuesByCycle(
            Map<UUID, StrategyCycle> cycleById, List<CyclePosition> positions) {
        Map<UUID, NavigableMap<LocalDate, CyclePosition>> dailyPositionsByCycle = new HashMap<>();

        // 같은 날의 마지막 스냅샷이 완전한 경우에만 전략 흐름의 전체 평가값 후보로 사용한다.
        // 시작일 이전 스냅샷(시작예정일 전략의 등록 스냅샷)도 포함한다 — 시작일 평가가 그 값을 쓰기 때문이다.
        for (CyclePosition position : positions) {
            StrategyCycle cycle = cycleById.get(position.strategyCycleId());
            if (cycle == null) {
                continue;
            }
            LocalDate date = position.createdAt().atZone(TimeZones.KST).toLocalDate();
            dailyPositionsByCycle.computeIfAbsent(cycle.id(), _ -> new TreeMap<>())
                    .merge(date, position, InvestmentIndexCalculator::laterPosition);
        }

        Map<UUID, NavigableMap<LocalDate, BigDecimal>> valuesByCycle = new HashMap<>();
        for (var entry : dailyPositionsByCycle.entrySet()) {
            for (var dailyPosition : entry.getValue().entrySet()) {
                BigDecimal value = dailyPosition.getValue().totalAssetAtCloseOrNull();
                if (value != null) {
                    valuesByCycle.computeIfAbsent(entry.getKey(), _ -> new TreeMap<>())
                            .put(dailyPosition.getKey(), value);
                }
            }
        }
        return valuesByCycle;
    }

    // 유효 평가일마다 1포인트를 방출한다(투자지수 = 일별 factor 누적 복리).
    private List<InvestmentPoint> compoundDailyReturns(
            List<DailyValuation> valuations, Map<LocalDate, BigDecimal> flows) {
        NavigableMap<LocalDate, BigDecimal> orderedFlows = new TreeMap<>(flows);
        List<InvestmentPoint> dailyPoints = new ArrayList<>();
        BigDecimal investmentIndex = INITIAL_INDEX;
        BigDecimal previousValue = null;
        LocalDate previousDate = null;

        for (DailyValuation valuation : valuations) {
            BigDecimal dailyFactor = BigDecimal.ONE.setScale(SCALE, ROUNDING_MODE);

            boolean validIndex = previousValue == null;
            if (previousValue != null) {
                BigDecimal flow = sumFlows(orderedFlows, previousDate, valuation.date());
                if (previousValue.signum() > 0) {
                    BigDecimal valueBeforeEndOfDayFlow = valuation.value().subtract(flow);
                    dailyFactor = valueBeforeEndOfDayFlow.divide(previousValue, SCALE, ROUNDING_MODE);
                    investmentIndex = investmentIndex.multiply(dailyFactor).setScale(SCALE, ROUNDING_MODE);
                    validIndex = true;
                }
            }

            // 분모가 유효하지 않은 날도 현재 평가액은 다음 날 비교 기준으로 이어간다.
            previousValue = valuation.value();
            previousDate = valuation.date();
            if (validIndex) {
                dailyPoints.add(new InvestmentPoint(
                        valuation.date(),
                        investmentIndex.setScale(SCALE, ROUNDING_MODE),
                        dailyFactor.subtract(BigDecimal.ONE).setScale(SCALE, ROUNDING_MODE)));
            }
        }
        return List.copyOf(dailyPoints);
    }

    private static BigDecimal sumFlows(NavigableMap<LocalDate, BigDecimal> flows,
                                       LocalDate previousDate, LocalDate currentDate) {
        return flows.subMap(previousDate, false, currentDate, true).values().stream()
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static StrategyCycle activeCycleOn(List<StrategyCycle> ordered, LocalDate date) {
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
                && isContiguousTransition(candidate, ordered.get(candidateIndex + 1));
        if (!contiguousReplacement) {
            return date.isBefore(candidate.endDate()) ? candidate : null;
        }
        return !date.isAfter(candidate.endDate()) ? candidate : null;
    }

    private static boolean isContiguousTransition(StrategyCycle previous, StrategyCycle next) {
        return previous.isEnded() && previous.endDate().equals(next.startDate());
    }

    // 진입 흐름 = 시작일 평가가 실제로 쓰는 값(시작일 이하 최근 완전평가) — 없으면 시작 후 첫 완전평가
    private static BigDecimal entryValue(NavigableMap<LocalDate, BigDecimal> values, LocalDate startDate) {
        if (values == null || values.isEmpty()) {
            return null;
        }
        return values.get(entryDate(values, startDate));
    }

    // 진입 평가일 — entryValue가 읽는 값의 날짜
    private static LocalDate entryDate(NavigableMap<LocalDate, BigDecimal> values, LocalDate startDate) {
        LocalDate asOfStart = values.floorKey(startDate);
        return asOfStart != null ? asOfStart : values.firstKey();
    }

    private static BigDecimal lastCompleteValue(
            NavigableMap<LocalDate, BigDecimal> values, LocalDate date) {
        if (values == null) {
            return null;
        }
        Map.Entry<LocalDate, BigDecimal> entry = values.floorEntry(date);
        return entry == null ? null : entry.getValue();
    }

    private static int compareCycles(StrategyCycle first, StrategyCycle second) {
        // 사이클 순서는 포트 조회·곡선과 같은 생성순 — 시작예정일 전 재설정 시 startDate 역전
        Comparator<Instant> instantComparator = Comparator.nullsFirst(Comparator.naturalOrder());
        int byCreatedAt = instantComparator.compare(first.createdAt(), second.createdAt());
        if (byCreatedAt != 0) {
            return byCreatedAt;
        }
        return first.id().compareTo(second.id());
    }

    private static CyclePosition laterPosition(CyclePosition first, CyclePosition second) {
        return first.createdAt().isAfter(second.createdAt()) ? first : second;
    }

    private record DailyValuation(LocalDate date, BigDecimal value) {}
}
