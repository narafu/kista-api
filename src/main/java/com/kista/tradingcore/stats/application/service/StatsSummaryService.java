package com.kista.tradingcore.stats.application.service;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.time.KstDays;
import com.kista.tradingcore.stats.domain.model.EffectiveCycleRule;
import com.kista.tradingcore.stats.domain.model.StatsSummary;
import com.kista.tradingcore.stats.domain.model.StrategyTypeStats;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

// 수익 통계 요약 — 실현·미실현 손익과 전략 타입별 사이클 성과 집계(MOCK 계좌 제외, 통화별)
@Service
public class StatsSummaryService {

    private final CycleLedgerLoader ledgerLoader;
    private final CyclePositionPort cyclePositionPort;
    private final StatsResultCache resultCache;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    StatsSummaryService(CycleLedgerLoader ledgerLoader, CyclePositionPort cyclePositionPort,
                        StatsResultCache resultCache, Clock clock) {
        this.ledgerLoader = ledgerLoader;
        this.cyclePositionPort = cyclePositionPort;
        this.resultCache = resultCache;
        this.clock = clock;
    }

    // 캐시 키 — 사용자 단위로 StatsResultCache가 비운다
    private record SummaryKey(UUID userId, Currency currency) implements StatsResultCache.UserScopedKey {}

    public StatsSummary getSummary(UUID userId, Currency currency) {
        return resultCache.getOrCompute(new SummaryKey(userId, currency), () -> computeSummary(userId, currency));
    }

    private StatsSummary computeSummary(UUID userId, Currency currency) {
        List<CycleView> all = ledgerLoader.loadExcludingMock(userId);
        // 사용 통화 목록 — 요청 통화와 무관하게 MOCK 제외 전체 기준(enum 선언 순서)
        List<Currency> availableCurrencies = all.stream().map(CycleView::currency).distinct().sorted().toList();
        List<CycleView> cycles = all.stream().filter(v -> v.currency() == currency).toList();
        Map<UUID, BigDecimal> unrealizedByCycle = unrealizedByCycle(cycles);

        Map<StrategyType, List<CycleView>> byType = cycles.stream()
                .collect(Collectors.groupingBy(v -> v.strategy().type(),
                        () -> new EnumMap<>(StrategyType.class), Collectors.toList()));

        // 개장 시가 기준 실현손익 계산용 전체 포지션 행 — 종료·진행 중 사이클 모두(CQ-68), 사이클이 없으면 조회 생략
        Set<UUID> cycleIds = cycles.stream().map(v -> v.cycle().id()).collect(Collectors.toSet());
        Map<UUID, List<CyclePosition>> positionsByCycle = cycleIds.isEmpty() ? Map.of()
                : cyclePositionPort.findByCycleIdsAndRange(cycleIds, Instant.EPOCH, KstDays.endExclusive(LocalDate.now(clock))).stream()
                        .sorted(Comparator.comparing(CyclePosition::createdAt).thenComparing(CyclePosition::id)) // 동시각은 UUIDv7 id로 고정 — V17 백필의 첫 행 선택과 같은 순서
                        .collect(Collectors.groupingBy(CyclePosition::strategyCycleId));

        List<StrategyTypeStats> typeStats = byType.entrySet().stream()
                .map(e -> toTypeStats(e.getKey(), e.getValue(), unrealizedByCycle, positionsByCycle, currency))
                .toList();

        BigDecimal totalRealized = sum(typeStats.stream().map(StrategyTypeStats::realizedPnl), currency);
        BigDecimal totalUnrealized = sum(typeStats.stream().map(StrategyTypeStats::unrealizedPnl), currency);
        BigDecimal activePrincipal = sum(cycles.stream()
                .filter(v -> !v.closed()).map(CycleView::principal), currency);

        return new StatsSummary(totalRealized, totalUnrealized, activePrincipal, typeStats, availableCurrencies);
    }

    // 진행 중 사이클의 미실현 = 최신 스냅샷 자산 - 원금 (스냅샷 없으면 제외)
    private Map<UUID, BigDecimal> unrealizedByCycle(List<CycleView> cycles) {
        List<CycleView> open = cycles.stream().filter(v -> !v.closed()).toList();
        Set<UUID> openCycleIds = open.stream().map(v -> v.cycle().id()).collect(Collectors.toSet());
        Map<UUID, CyclePosition> latestPositions = openCycleIds.isEmpty()
                ? Map.of() : cyclePositionPort.findLatestByCycleIds(openCycleIds);
        Map<UUID, BigDecimal> result = new HashMap<>();
        for (CycleView v : open) {
            CyclePosition pos = latestPositions.get(v.cycle().id());
            if (pos != null) {
                result.put(v.cycle().id(), pos.totalAssetWithAvgPriceFallback().subtract(v.principal()));
            }
        }
        return result;
    }

    private StrategyTypeStats toTypeStats(StrategyType type, List<CycleView> views,
                                          Map<UUID, BigDecimal> unrealizedByCycle,
                                          Map<UUID, List<CyclePosition>> positionsByCycle, Currency currency) {
        List<CycleView> closed = views.stream().filter(CycleView::closed).toList();
        List<CycleView> active = views.stream().filter(v -> !v.closed()).toList();

        // 총 손익 = 종료 구간 손익 + 진행 중 평가손익 — 실현(매도 확정분, 진행 중 사이클 포함)만 장부가로 갈라내고 나머지는 미실현으로 둬 합을 보존한다
        // 응답 금액은 통화 자릿수로 반올림한다 — 총손익을 원값 합으로 한 번 반올림하고 미실현 = 총손익 − 실현이라 한 응답 안의 합이 맞는다
        BigDecimal totalPnl = sum(Stream.concat(closed.stream().map(CycleView::periodPnl),
                active.stream().map(v -> unrealizedByCycle.getOrDefault(v.cycle().id(), BigDecimal.ZERO))), currency);
        BigDecimal realizedPnl = sum(settledByCycle(views, positionsByCycle).values().stream(), currency);
        BigDecimal unrealizedPnl = totalPnl.subtract(realizedPnl);

        BigDecimal avgReturnRate = null;
        BigDecimal avgDurationDays = null;
        if (!closed.isEmpty()) {
            // 원금이 0 이하인 사이클(VR 적립식 등)은 수익률 계산에서 제외한다.
            List<CycleView> returnable = closed.stream()
                    .filter(v -> v.principal().signum() > 0)
                    .toList();
            if (!returnable.isEmpty()) {
                avgReturnRate = returnable.stream()
                        .map(v -> v.periodPnl().divide(v.principal(), 6, RoundingMode.HALF_UP))
                        .reduce(BigDecimal.ZERO, BigDecimal::add)
                        .divide(BigDecimal.valueOf(returnable.size()), 4, RoundingMode.HALF_UP);
            }
            // 종료일이 시작예정일보다 앞선 사이클(시작 전 관리자 수동 체결 보정으로 청산)은 음수 대신 0일로 센다
            long totalDays = closed.stream()
                    .mapToLong(v -> Math.max(0, ChronoUnit.DAYS.between(v.cycle().startDate(), v.cycle().endDate())))
                    .sum();
            avgDurationDays = BigDecimal.valueOf(totalDays)
                    .divide(BigDecimal.valueOf(closed.size()), 1, RoundingMode.HALF_UP);
        }
        return new StrategyTypeStats(type, closed.size(), active.size(),
                avgReturnRate, avgDurationDays, realizedPnl, unrealizedPnl);
    }

    // 사이클별 실현손익 — 전략마다 생성순으로 이어 잰다. 보유를 넘기고 끝난 사이클(VR 롤오버·재설정)이 실현으로 잡지 않은 몫(승계 평가익)은
    // 다음 사이클로 넘겨, 그 사이클이 승계분을 팔 때 실현으로 옮긴다 (2026-12-20 결정, 등록 전 이익은 첫 사이클이라 넘길 몫이 없다)
    private static Map<UUID, BigDecimal> settledByCycle(List<CycleView> views, Map<UUID, List<CyclePosition>> positionsByCycle) {
        Map<UUID, BigDecimal> result = new HashMap<>();
        Map<UUID, List<CycleView>> byStrategy = views.stream().collect(Collectors.groupingBy(v -> v.cycle().strategyId()));
        for (List<CycleView> chain : byStrategy.values()) {
            BigDecimal carried = BigDecimal.ZERO;
            for (CycleView v : chain.stream().sorted(Comparator.comparing(CycleView::cycle, EffectiveCycleRule.CYCLE_ORDER)).toList()) {
                List<CyclePosition> rows = positionsByCycle.getOrDefault(v.cycle().id(), List.of());
                BigDecimal settled = settledPnl(v, rows, carried);
                result.put(v.cycle().id(), settled);
                boolean handsOverHoldings = v.closed() && !rows.isEmpty() && rows.getLast().holdings().signum() > 0;
                carried = handsOverHoldings ? v.periodPnl().add(carried).subtract(settled) : BigDecimal.ZERO;
            }
        }
        return result;
    }

    // 사이클의 실현손익(매도 확정분) — carried = 직전 사이클에서 넘겨받은 승계 평가익.
    // 종료 사이클이 보유 0으로 끝났으면 종료 − 원금 + 승계분, 보유가 남은 종료 사이클(VR 롤오버·재설정)과 진행 중 사이클(쿼터매도·PRIVACY 매도·DCA SELL)은
    // (개장 시가 − 승계분) 기준 장부가 실현분. 진행 중인데 스냅샷이 없으면 0
    private static BigDecimal settledPnl(CycleView v, List<CyclePosition> rows, BigDecimal carried) {
        if (v.closed() && (rows.isEmpty() || rows.getLast().holdings().signum() == 0)) return v.periodPnl().add(carried);
        if (rows.isEmpty()) return BigDecimal.ZERO;
        return CapitalLedgerTimeline.openBasisRealized(v.cycle().openAmount().subtract(carried), rows, v.events());
    }

    // 금액 합계를 통화 자릿수로 반올림
    private static BigDecimal sum(Stream<BigDecimal> stream, Currency currency) {
        return currency.round(stream.reduce(BigDecimal.ZERO, BigDecimal::add));
    }
}
