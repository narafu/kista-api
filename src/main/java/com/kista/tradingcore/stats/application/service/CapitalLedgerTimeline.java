package com.kista.tradingcore.stats.application.service;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.CyclePosition;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

// 투자금 추가·인출 이력으로 cycle_position 시계열·원금·장부가를 복원하는 순수 헬퍼
final class CapitalLedgerTimeline {

    private CapitalLedgerTimeline() {}

    // 이벤트가 걸린 행을 갱신 전 원본으로 되돌리고, 이벤트 시각마다 가상 스냅샷을 추가해 createdAt 오름차순으로 반환
    static List<CyclePosition> restore(List<CyclePosition> positions, List<CycleCapitalEvent> events) {
        Map<UUID, List<CycleCapitalEvent>> byRow = events.stream()
                .collect(Collectors.groupingBy(CycleCapitalEvent::cyclePositionId));
        List<CyclePosition> result = new ArrayList<>();
        for (CyclePosition row : positions) {
            List<CycleCapitalEvent> rowEvents = byRow.getOrDefault(row.id(), List.of()).stream()
                    .sorted(Comparator.comparing(CycleCapitalEvent::occurredAt)).toList();
            if (rowEvents.isEmpty()) {
                result.add(row);
                continue;
            }
            // 원본 = 현재값 − 모든 이벤트 증감
            result.add(withValues(row, row.createdAt(),
                    row.deposit().subtract(sum(rowEvents, 0, CycleCapitalEvent::depositDelta)),
                    row.holdings().subtract(sum(rowEvents, 0, CycleCapitalEvent::holdingsDelta))));
            // e_k 직후 스냅샷 = 현재값 − 이후 이벤트 증감 (avgPrice는 R 현재값 사용)
            // ponytail: 가상 스냅샷 avgPrice는 R 현재값 — 종가 없을 때 평단 대체 평가에만 쓰여 오차 허용
            for (int k = 0; k < rowEvents.size(); k++) {
                result.add(withValues(row, rowEvents.get(k).occurredAt(),
                        row.deposit().subtract(sum(rowEvents, k + 1, CycleCapitalEvent::depositDelta)),
                        row.holdings().subtract(sum(rowEvents, k + 1, CycleCapitalEvent::holdingsDelta))));
            }
        }
        result.sort(Comparator.comparing(CyclePosition::createdAt)); // 안정 정렬
        return result;
    }

    // KST 일자가 date 이후인 이벤트의 원금 증감 합
    static BigDecimal principalDeltaAfter(List<CycleCapitalEvent> cycleEvents, LocalDate date) {
        return cycleEvents.stream()
                .filter(e -> e.occurredAt().atZone(TimeZones.KST).toLocalDate().isAfter(date))
                .map(CycleCapitalEvent::principalDelta)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    static BigDecimal principalDeltaTotal(List<CycleCapitalEvent> cycleEvents) {
        return sum(cycleEvents, 0, CycleCapitalEvent::principalDelta);
    }

    // 장부가 = 예수금 + 보유수량 × 평단(없으면 0)
    static BigDecimal bookValue(CyclePosition p) {
        return p.toBalance().bookValue();
    }

    // 개장 시가 기준 장부 실현손익 — 개장 프리미엄 D(= 개장 평가 − 개장 장부가, 승계 보유분의 시가−평단 차)를 매도 비율만큼 줄이며 스냅샷을 재생한다.
    // 실현 = 마지막 장부가 + 남은 D + 주식 인출로 빠진 D − 개장 평가 − 전체 원금 증감 (주식 인출은 평단 원가로 원금을 줄이므로 손익이 생기지 않는다)
    // 분할 환산 행(conversionPositionIds)은 수량 기준만 바뀐 것이라 줄어든 보유를 매도로 세지 않는다
    static BigDecimal openBasisRealized(BigDecimal openAmount, List<CyclePosition> rawRows, List<CycleCapitalEvent> cycleEvents,
                                        Set<UUID> conversionPositionIds) {
        CyclePosition firstRaw = rawRows.getFirst();
        BigDecimal firstRowPrincipal = cycleEvents.stream()
                .filter(e -> e.cyclePositionId().equals(firstRaw.id()))
                .map(CycleCapitalEvent::principalDelta)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal premium = openAmount.subtract(bookValue(firstRaw).subtract(firstRowPrincipal));
        List<CyclePosition> timeline = restore(rawRows, cycleEvents);
        // 주식 인출 직후 가상 스냅샷 — 보유 감소가 매도가 아니라 평단 원가 인출이므로 해당 비율의 프리미엄은 실현이 아니라 함께 빠져나간 몫
        Set<String> shareWithdrawalSteps = cycleEvents.stream()
                .filter(e -> e.holdingsDelta().signum() < 0)
                .map(e -> stepKey(e.cyclePositionId(), e.occurredAt()))
                .collect(Collectors.toSet());
        BigDecimal withdrawnPremium = BigDecimal.ZERO;
        BigDecimal prevHoldings = timeline.getFirst().holdings();
        // ponytail: 스냅샷 순증감만 본다 — 같은 날 매수·매도가 함께 체결되면 순증감으로 근사. 개선 = orders의 일별 SELL 체결 재생
        // ponytail: 분할로 사라진 끝수(1주 미만)의 프리미엄은 남은 보유에 붙는다 — 그 주식을 팔 때 맞춰진다. 개선 = 분할 비율로 끝수 몫을 떼어 낸다
        // ponytail: 환산 평단의 센트 반올림만큼(1주당 최대 0.005) 실현과 미실현 사이에서 옮겨 잡힌다 — 총손익은 맞아 그대로 둔다(decisions.md)
        for (CyclePosition p : timeline.subList(1, timeline.size())) {
            BigDecimal holdings = p.holdings();
            boolean shareWithdrawal = shareWithdrawalSteps.contains(stepKey(p.id(), p.createdAt()))
                    && prevHoldings.signum() > 0 && holdings.compareTo(prevHoldings) < 0;
            if (shareWithdrawal) {
                BigDecimal kept = premium.multiply(holdings).divide(prevHoldings, 10, RoundingMode.HALF_UP);
                withdrawnPremium = withdrawnPremium.add(premium.subtract(kept)); // 인출분 프리미엄은 개장 평가에서 함께 빠진 것으로 본다
                premium = kept;
            } else if (holdings.signum() == 0 || prevHoldings.signum() == 0) {
                premium = BigDecimal.ZERO; // 전량 매도·무보유에서 재진입 — 승계 프리미엄 소멸
            } else if (holdings.compareTo(prevHoldings) < 0 && !conversionPositionIds.contains(p.id())) {
                premium = premium.multiply(holdings).divide(prevHoldings, 10, RoundingMode.HALF_UP); // 평균원가법 — 매도분만큼 프리미엄 실현
            }
            prevHoldings = holdings;
        }
        return bookValue(rawRows.getLast()).add(premium).add(withdrawnPremium)
                .subtract(openAmount)
                .subtract(principalDeltaTotal(cycleEvents));
    }

    private static String stepKey(UUID positionId, Instant at) {
        return positionId + "|" + at;
    }

    private static BigDecimal sum(List<CycleCapitalEvent> events, int from, Function<CycleCapitalEvent, BigDecimal> f) {
        return events.subList(from, events.size()).stream().map(f).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static CyclePosition withValues(CyclePosition r, Instant createdAt, BigDecimal deposit, BigDecimal holdings) {
        return new CyclePosition(r.id(), r.strategyCycleId(), deposit, r.closingPrice(), r.avgPrice(), holdings, createdAt);
    }
}
