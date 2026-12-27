package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.Quantities;
import com.kista.tradingcore.broker.domain.model.SplitProbe;
import com.kista.tradingcore.trading.domain.model.StockSplit;
import com.kista.tradingcore.trading.domain.model.StockSplitStatus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.TreeMap;

// 최근 세션들의 RAW÷SPLIT 종가 비율이 등록된 분할로 설명되는지 판정한다(순수 계산)
final class SplitPriceCheck {

    private static final BigDecimal TOLERANCE = new BigDecimal("0.01"); // 기대 비율 대비 허용 오차 1%
    private static final int RATIO_SCALE = 10;                          // 비율 나눗셈 자릿수

    private SplitPriceCheck() {}

    sealed interface Verdict {}

    // 시세와 등록된 분할이 맞는다
    record Normal() implements Verdict {}

    // 등록된 분할을 공급자가 아직 조정하지 않았다 — exDate 전 종가를 divisor로 나누면 맞는다
    record NotAdjustedYet(LocalDate exDate, BigDecimal divisor) implements Verdict {}

    // 등록된 분할로 설명되지 않는다 — observedRatio는 exDate 경계에서 관측한 RAW÷SPLIT 비율
    record Unknown(LocalDate exDate, BigDecimal observedRatio) implements Verdict {}

    // 비교할 종가가 없거나, 최근 분할의 분할일 전 종가가 없어 조정 여부를 알 수 없다
    record NoData() implements Verdict {}

    // known: 그 종목의 분할(DISMISSED 포함). 이번 세션 뒤의 분할은 보지 않는다. lookbackStart: 이보다 뒤의 분할일이 최근 분할이다
    static Verdict check(SplitProbe probe, List<StockSplit> known, LocalDate usSessionDate, LocalDate lookbackStart) {
        // 같은 세션끼리만 비교한다
        NavigableMap<LocalDate, BigDecimal> observed = new TreeMap<>();
        probe.raw().forEach((date, raw) -> {
            BigDecimal split = probe.split().get(date);
            if (split != null) observed.put(date, raw.divide(split, RATIO_SCALE, RoundingMode.HALF_UP));
        });
        if (observed.isEmpty()) return new NoData();

        List<StockSplit> all = known.stream().filter(split -> !split.exDate().isAfter(usSessionDate)).toList();
        List<StockSplit> registered = all.stream().filter(split -> split.status() != StockSplitStatus.DISMISSED).toList();
        // 분할일 전 세션이 하나도 없으면 조정됐는지 볼 근거가 없다
        if (registered.stream().anyMatch(split -> split.exDate().isAfter(lookbackStart) && !observed.firstKey().isBefore(split.exDate()))) {
            return new NoData();
        }
        // 해제한 분할은 시세에 있을 수도 없을 수도 있다 — 뺀 것과 넣은 것 중 하나와 맞으면 된다
        for (List<StockSplit> candidate : List.of(registered, all)) {
            if (explains(observed, candidate, usSessionDate)) return new Normal();
            // 한 건만 빼서 맞으면 그 분할의 조정이 늦은 것이다. 둘 이상이면 보정을 하나만 걸 수 있어 미확인으로 막는다
            for (StockSplit late : registered) {
                if (late.ratio() == null) continue;
                if (explains(observed, candidate.stream().filter(split -> split != late).toList(), usSessionDate)) {
                    return new NotAdjustedYet(late.exDate(), Quantities.normalize(divisor(late)));
                }
            }
        }
        Unknown unknown = locate(observed, registered, usSessionDate);
        // 해제한 분할의 경계를 짚었으면 그 분할까지 설명에 넣고 다시 찾는다 — 새로 빠진 분할이 해제한 분할 뒤에 숨지 않게
        boolean onDismissed = all.stream().anyMatch(split -> split.status() == StockSplitStatus.DISMISSED && split.exDate().equals(unknown.exDate()));
        return onDismissed ? locate(observed, all, usSessionDate) : unknown;
    }

    // 모든 세션의 관측 비율이 기대값과 맞는지 — 최근 세션부터 거슬러 가며, 비율 미정 분할의 경계에서만 기준 비율이 바뀔 수 있다
    private static boolean explains(NavigableMap<LocalDate, BigDecimal> observed, List<StockSplit> splits, LocalDate usSessionDate) {
        BigDecimal base = BigDecimal.ONE;
        LocalDate next = usSessionDate;
        for (Map.Entry<LocalDate, BigDecimal> entry : observed.descendingMap().entrySet()) {
            BigDecimal residual = residual(entry, splits);
            if (hasUndeterminedBetween(splits, entry.getKey(), next)) base = residual;
            if (!isClose(residual, base)) return false;
            next = entry.getKey();
        }
        return true;
    }

    // 설명되지 않는 비율이 바뀐 첫 세션 — 바뀐 세션이 없으면 이번 세션
    private static Unknown locate(NavigableMap<LocalDate, BigDecimal> observed, List<StockSplit> splits, LocalDate usSessionDate) {
        Map.Entry<LocalDate, BigDecimal> prev = observed.firstEntry();
        for (Map.Entry<LocalDate, BigDecimal> entry : observed.tailMap(prev.getKey(), false).entrySet()) {
            if (!isClose(residual(prev, splits), residual(entry, splits)) && !hasUndeterminedBetween(splits, prev.getKey(), entry.getKey())) {
                return new Unknown(entry.getKey(), Quantities.normalize(prev.getValue().divide(entry.getValue(), RATIO_SCALE, RoundingMode.HALF_UP)));
            }
            prev = entry;
        }
        return new Unknown(usSessionDate, Quantities.normalize(prev.getValue()));
    }

    // 관측 비율 ÷ 기대 비율(그 세션보다 뒤인 분할들의 곱). 1이면 설명된다
    private static BigDecimal residual(Map.Entry<LocalDate, BigDecimal> session, List<StockSplit> splits) {
        BigDecimal expected = splits.stream()
                .filter(split -> split.ratio() != null && split.exDate().isAfter(session.getKey()))
                .map(SplitPriceCheck::divisor)
                .reduce(BigDecimal.ONE, BigDecimal::multiply);
        return session.getValue().divide(expected, RATIO_SCALE, RoundingMode.HALF_UP);
    }

    // 비율 미정 분할의 분할일이 prev 뒤, next 이하에 있는지
    private static boolean hasUndeterminedBetween(List<StockSplit> splits, LocalDate prev, LocalDate next) {
        return splits.stream().anyMatch(split -> split.ratio() == null && split.exDate().isAfter(prev) && !split.exDate().isAfter(next));
    }

    // 분할 전 가격을 나눌 값(분할 후 ÷ 분할 전 주식 수)
    private static BigDecimal divisor(StockSplit split) {
        return split.ratio().multiply(BigDecimal.ONE);
    }

    private static boolean isClose(BigDecimal actual, BigDecimal expected) {
        return actual.subtract(expected).abs().compareTo(expected.multiply(TOLERANCE)) <= 0;
    }
}
