package com.kista.tradingcore.stats.application;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.stats.domain.model.DailyCycleBook;
import com.kista.tradingcore.stats.domain.model.InvestmentPoint;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.UUID;

public final class InvestmentIndexCalculator {

    private static final int SCALE = 10; // 수익률과 투자지수 계산 정밀도
    private static final RoundingMode ROUNDING_MODE = RoundingMode.HALF_UP; // 통계 반올림 기준
    private static final BigDecimal INITIAL_INDEX = new BigDecimal("100.0000000000"); // 최초 투자지수

    public List<InvestmentPoint> calculate(List<StrategyCycle> cycles, List<CyclePosition> positions,
                                           List<CycleCapitalEvent> events, LocalDate from, LocalDate to) {
        if (cycles.isEmpty() || from.isAfter(to)) {
            return List.of();
        }

        DailyCycleBook book = DailyCycleBook.of(cycles, positions);
        Map<LocalDate, BigDecimal> flows = buildExternalFlows(book, positions, events);
        // 일별 USD 평가액과 외부 현금흐름을 분리한 뒤 시간가중수익률을 계산한다.
        List<DailyValuation> valuations = buildDailyValuations(book, from, to, flows);
        return compoundDailyReturns(valuations, flows);
    }

    private List<DailyValuation> buildDailyValuations(DailyCycleBook book, LocalDate from, LocalDate to,
                                                      Map<LocalDate, BigDecimal> flows) {
        DailyCycleBook.Cursor cursor = book.cursor();
        List<DailyValuation> valuations = new ArrayList<>();
        boolean hasPreviousValuation = false;
        for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1)) {
            cursor.advanceTo(date);
            // 같은 전략은 교체일의 신규 사이클을 선택하고, 최종 종료일에는 포트폴리오에서 제외한다.
            // 공백 뒤 재시작한 사이클의 첫 스냅샷 전은 그 전략을 빼고, 진입 흐름은 첫 스냅샷일에 둔다(switchDate)
            List<DailyCycleBook.Slot> slots = new ArrayList<>();
            for (DailyCycleBook.Slot slot : cursor.slots(date)) {
                List<StrategyCycle> ordered = book.cyclesByStrategy().get(slot.strategyId());
                if (slot.started() != null && representsOn(ordered, slot.started(), date)
                        && !notEnteredYet(ordered, slot)) {
                    slots.add(slot);
                }
            }

            BigDecimal value = BigDecimal.ZERO;
            boolean complete = !slots.isEmpty();
            for (DailyCycleBook.Slot slot : slots) {
                CyclePosition position = valuationPosition(book.cyclesByStrategy().get(slot.strategyId()), slot);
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
            } else if (slots.isEmpty()
                    && hasPreviousValuation
                    && flows.getOrDefault(date, BigDecimal.ZERO).signum() < 0) {
                // 활성 전략이 모두 종료되는 음수 흐름일만 0인 교체 후 평가액을 허용한다.
                valuations.add(new DailyValuation(date, BigDecimal.ZERO));
            }
        }
        return valuations;
    }

    // 시작일이 지난 가장 나중 사이클이 그날 포트폴리오에 들어가는지 — 종료 사이클은 연속 교체면 종료일까지, 아니면 종료일 전날까지만 대표한다
    private static boolean representsOn(List<StrategyCycle> ordered, StrategyCycle started, LocalDate date) {
        if (!started.isEnded()) {
            return true;
        }
        int index = ordered.indexOf(started);
        boolean contiguousReplacement = index + 1 < ordered.size()
                && DailyCycleBook.isContiguousTransition(started, ordered.get(index + 1));
        return contiguousReplacement ? !date.isAfter(started.endDate()) : date.isBefore(started.endDate());
    }

    // 대표 사이클 스냅샷이 아직 없고 앞 사이클이 공백 교체(종료 흐름)로 이미 빠졌다 — 그날 포트폴리오에서 빼서 다른 전략의 점을 지킨다.
    // 첫 사이클은 빼지 않는다: 모든 활성 사이클의 첫 완전평가가 모일 때까지 포트폴리오를 내보내지 않는 기존 규칙(그날은 불완전 평가)
    private static boolean notEnteredYet(List<StrategyCycle> ordered, DailyCycleBook.Slot slot) {
        if (slot.source() != null && !slot.carried()) {
            return false; // 대표 사이클 자신의 스냅샷이 있다
        }
        int index = ordered.indexOf(slot.started());
        if (index == 0) {
            return false;
        }
        // 공백 교체(앞 사이클이 시작일 전에 끝남)만 뺀다 — 겹치는 사이클은 앞 사이클 종료 흐름이 아직 없어 빼면 일수익률이 왜곡된다
        StrategyCycle previous = ordered.get(index - 1);
        return previous.isEnded() && previous.endDate().isBefore(slot.started().startDate());
    }

    // 평가에 쓸 스냅샷 — 대표 사이클 자신의 것, 대표 사이클 스냅샷이 아직 없으면 연속 교체한 바로 앞 사이클의 이어 쓴 값(지연 롤오버).
    // 연속 교체인데 바로 앞 사이클 스냅샷도 없으면(중간 사이클 스냅샷 전무) null — 그날은 불완전 평가로 건너뛴다
    private static CyclePosition valuationPosition(List<StrategyCycle> ordered, DailyCycleBook.Slot slot) {
        if (!slot.carried()) {
            return slot.source() == null ? null : slot.position();
        }
        int index = ordered.indexOf(slot.started());
        boolean fromContiguousPredecessor = index > 0
                && ordered.get(index - 1).id().equals(slot.source().id())
                && DailyCycleBook.isContiguousTransition(slot.source(), slot.started());
        return fromContiguousPredecessor ? slot.position() : null;
    }

    private Map<LocalDate, BigDecimal> buildExternalFlows(
            DailyCycleBook book, List<CyclePosition> positions, List<CycleCapitalEvent> events) {
        Map<LocalDate, BigDecimal> flows = new HashMap<>();
        Map<UUID, NavigableMap<LocalDate, BigDecimal>> valuesByCycle = buildCompleteValuesByCycle(book);
        addCapitalEventFlows(flows, book, valuesByCycle, positions, events);

        // 전략 최초 진입, 내부 사이클 교체, 최종 종료를 하나의 연속된 외부흐름으로 기록한다.
        for (List<StrategyCycle> ordered : book.cyclesByStrategy().values()) {
            addEntryFlow(flows, book, ordered.getFirst(), valuesByCycle.get(ordered.getFirst().id()));

            for (int index = 1; index < ordered.size(); index++) {
                StrategyCycle previous = ordered.get(index - 1);
                StrategyCycle next = ordered.get(index);
                if (DailyCycleBook.isContiguousTransition(previous, next)) {
                    // 교체 흐름은 다음 사이클 값을 처음 쓰는 날에 둔다 — 다음 사이클 스냅샷이 늦으면(지연 롤오버) 그때까지 앞 사이클 값을 이어 쓰기 때문
                    LocalDate switchDate = switchDate(book, next);
                    BigDecimal previousValue = lastCompleteValue(valuesByCycle.get(previous.id()),
                            switchDate.equals(next.startDate()) ? switchDate : switchDate.minusDays(1));
                    BigDecimal nextValue = entryValue(valuesByCycle.get(next.id()), next.startDate());
                    if (previousValue != null && nextValue != null) {
                        flows.merge(switchDate, nextValue.subtract(previousValue), BigDecimal::add);
                    }
                } else {
                    addExitFlow(flows, previous, valuesByCycle.get(previous.id()));
                    addEntryFlow(flows, book, next, valuesByCycle.get(next.id()));
                }
            }

            StrategyCycle last = ordered.getLast();
            addExitFlow(flows, last, valuesByCycle.get(last.id()));
        }
        return flows;
    }

    // 사이클 값을 처음 쓰는 날 — 시작일과 첫 스냅샷일 중 늦은 날(스냅샷이 없으면 시작일)
    private static LocalDate switchDate(DailyCycleBook book, StrategyCycle next) {
        NavigableMap<LocalDate, CyclePosition> snapshots = book.dailyLastOf(next.id());
        if (snapshots.isEmpty() || !snapshots.firstKey().isAfter(next.startDate())) {
            return next.startDate();
        }
        return snapshots.firstKey();
    }

    // 투자금 추가·인출 흐름 규칙: ① 금액은 시장가 변화(예수금 증감 + 보유 증감 × 행 종가) — 복원 가상 스냅샷의 평가와 같은 가격이라 당일 수익이 0이 된다
    // ② 날짜는 KST 일자 ③ 진입 평가일 이하 이벤트는 진입 흐름(entryValue)에 이미 포함돼 제외한다
    // ④ 행 종가가 없으면(종가 전 등록 행) 보유 증감은 이벤트 이후 같은 사이클의 첫 종가로 평가한다 — 그 종가일이 다음 완전평가라 흐름이 그 평가에 맞물린다
    private static void addCapitalEventFlows(
            Map<LocalDate, BigDecimal> flows, DailyCycleBook book,
            Map<UUID, NavigableMap<LocalDate, BigDecimal>> valuesByCycle,
            List<CyclePosition> positions, List<CycleCapitalEvent> events) {
        Map<UUID, CyclePosition> positionById = new HashMap<>();
        positions.forEach(position -> positionById.putIfAbsent(position.id(), position));
        Map<UUID, NavigableMap<Instant, BigDecimal>> closesByCycle = buildClosesByCycle(positions);
        for (CycleCapitalEvent event : events) {
            StrategyCycle cycle = book.cycle(event.strategyCycleId());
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

    // 진입 흐름은 사이클 값을 처음 쓰는 날(시작일, 스냅샷이 늦으면 첫 스냅샷일)에 둔다 — 공백 재시작은 그 전에 평가에서 빠지고(notEnteredYet),
    // 첫 사이클은 그 전이 불완전 평가라 어느 날에 두어도 다음 평가에 같이 합쳐진다
    private static void addEntryFlow(Map<LocalDate, BigDecimal> flows, DailyCycleBook book, StrategyCycle cycle,
                                     NavigableMap<LocalDate, BigDecimal> values) {
        BigDecimal value = entryValue(values, cycle.startDate());
        if (value != null) {
            flows.merge(switchDate(book, cycle), value, BigDecimal::add);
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

    // 같은 날의 마지막 스냅샷이 완전한 경우에만 전략 흐름의 전체 평가값 후보로 사용한다.
    // 시작일 이전 스냅샷(시작예정일 전략의 등록 스냅샷)도 포함한다 — 시작일 평가가 그 값을 쓰기 때문이다.
    private Map<UUID, NavigableMap<LocalDate, BigDecimal>> buildCompleteValuesByCycle(DailyCycleBook book) {
        Map<UUID, NavigableMap<LocalDate, BigDecimal>> valuesByCycle = new HashMap<>();
        for (List<StrategyCycle> ordered : book.cyclesByStrategy().values()) {
            for (StrategyCycle cycle : ordered) {
                for (var dailyPosition : book.dailyLastOf(cycle.id()).entrySet()) {
                    BigDecimal value = dailyPosition.getValue().totalAssetAtCloseOrNull();
                    if (value != null) {
                        valuesByCycle.computeIfAbsent(cycle.id(), _ -> new TreeMap<>())
                                .put(dailyPosition.getKey(), value);
                    }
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

    private record DailyValuation(LocalDate date, BigDecimal value) {}
}
