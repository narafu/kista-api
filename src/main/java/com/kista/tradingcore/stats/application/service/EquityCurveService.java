package com.kista.tradingcore.stats.application.service;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.time.KstDays;
import com.kista.tradingcore.stats.domain.model.DailyCycleBook;
import com.kista.tradingcore.stats.domain.model.EquityCurve;
import com.kista.tradingcore.stats.domain.model.EquityPoint;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

// 누적 자산 곡선 — 일별 전략 운용 자산·원금(MOCK 계좌 제외, 통화별)
@Service
public class EquityCurveService {

    private final CycleLedgerLoader ledgerLoader;
    private final CyclePositionPort cyclePositionPort;
    private final StatsResultCache resultCache;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    EquityCurveService(CycleLedgerLoader ledgerLoader, CyclePositionPort cyclePositionPort,
                       StatsResultCache resultCache, Clock clock) {
        this.ledgerLoader = ledgerLoader;
        this.cyclePositionPort = cyclePositionPort;
        this.resultCache = resultCache;
        this.clock = clock;
    }

    // 캐시 키 — 기간 시작과 무관하게 (사용자, 통화, 타입, 끝날) 단위로 전체 곡선 하나를 둔다. 사용자 단위로 StatsResultCache가 비운다
    private record EquityCurveKey(UUID userId, Currency currency, StrategyType type, LocalDate until)
            implements StatsResultCache.UserScopedKey {}

    // from/to null 허용 (null이면 전체/오늘). 각 날짜의 값은 그날까지의 스냅샷·사이클로만 정해지므로
    // 끝날(오늘, 미래 to면 그날)까지의 전체 곡선을 한 번 계산해 캐시하고 기간은 잘라서 돌려준다(기간 토글마다 같은 전체 계산을 되풀이하지 않는다)
    public EquityCurve getEquityCurve(UUID userId, Currency currency, StrategyType type, LocalDate from, LocalDate to) {
        LocalDate today = LocalDate.now(clock);
        LocalDate until = to != null && to.isAfter(today) ? to : today;
        EquityCurve full = resultCache.getOrCompute(new EquityCurveKey(userId, currency, type, until),
                () -> computeEquityCurve(userId, currency, type, until));
        if (from == null && to == null) return full;
        return new EquityCurve(full.points().stream()
                .filter(p -> from == null || !p.date().isBefore(from))
                .filter(p -> to == null || !p.date().isAfter(to))
                .toList());
    }

    private EquityCurve computeEquityCurve(UUID userId, Currency currency, StrategyType type, LocalDate to) {
        // PAUSED 전략처럼 스냅샷 갱신이 멈춘 사이클의 carry-forward 상태를 보장하기 위해
        // 전체 범위 조회 (사용자당 스냅샷 수천 건 규모라 허용)
        Instant fromInstant = Instant.EPOCH;
        Instant toInstant = KstDays.endExclusive(to); // KST 자정 경계 — 04:30 배치 스냅샷이 해당 KST 일자에 속함

        List<CycleView> cycles = ledgerLoader.loadExcludingMock(userId).stream()
                .filter(v -> v.currency() == currency)
                .filter(v -> type == null || v.strategy().type() == type)
                .toList();
        Set<UUID> cycleIds = cycles.stream().map(v -> v.cycle().id()).collect(Collectors.toSet());
        // userId 스코프는 CycleLedgerLoader.loadExcludingMock이 이미 보장 — DB 조회 자체를 cycleIds로 좁혀 불필요한 타입 전체 조회 방지
        List<CyclePosition> raw = cyclePositionPort.findByCycleIdsAndRange(cycleIds, fromInstant, toInstant);
        // 투자금 추가·인출로 덮어쓴 과거 스냅샷을 이력으로 복원
        List<CyclePosition> positions = CapitalLedgerTimeline.restore(raw,
                cycles.stream().flatMap(v -> v.events().stream()).toList());
        List<EquityPoint> points = buildPoints(cycles, positions, to, currency);
        return new EquityCurve(points);
    }

    // 날짜(KST)별 사이클 최신 스냅샷 carry-forward 합산. 전략마다 EffectiveCycleRule의 값 출처(source) 사이클 하나만 더한다.
    // 시작일이 지난 사이클이 대표하고, 그 사이클 스냅샷이 아직 없으면(지연 롤오버) 앞 사이클 마지막 값을 이어 쓴다. 시작예정일 전 재설정은 시작일까지 앞 사이클을 쓴다.
    // 후속 없이 끝난 전략은 종료일 다음 날부터 자산에서 빠져도 체인 전체 손익을 원금에서 계속 빼 둔다(CQ-70).
    // 후속이 있는 종료 사이클은 후속이 시작해 스냅샷이 나타날 때까지 마지막 값을 이어 쓴다(공백 기간 포함).
    // 교체된 앞선 사이클의 손익이 사라지지 않도록 체인 보정(ChainAdjustment)을 값 출처 사이클에 더한다.
    // 체인은 그날까지 스냅샷이 들어온 같은 전략 사이클 중 값 출처 이하(positions는 전체 범위 조회라 과거 스냅샷이 모두 있다)이고, 사이클 메타는 cycleById(전체 사이클)에서 읽는다.
    private List<EquityPoint> buildPoints(List<CycleView> cycles, List<CyclePosition> positions,
                                          LocalDate to, Currency currency) {
        Map<UUID, CycleView> cycleById = cycles.stream()
                .collect(Collectors.toMap(v -> v.cycle().id(), Function.identity()));
        DailyCycleBook book = DailyCycleBook.of(cycles.stream().map(CycleView::cycle).toList(), positions);
        DailyCycleBook.Cursor cursor = book.cursor(); // carry-forward 상태와 전략별 체인(스냅샷이 들어온 사이클)
        Map<UUID, ChainAdjustment> adjustments = new HashMap<>(); // 전략별 체인 보정 합계 — 체인이 바뀔 때만 재계산
        List<EquityPoint> points = new ArrayList<>();
        for (LocalDate date : book.snapshotDates()) {
            cursor.advanceTo(date);
            if (date.isAfter(to)) break;

            BigDecimal asset = BigDecimal.ZERO;
            BigDecimal principal = BigDecimal.ZERO;
            // 전략별로 값 출처 사이클 하나만 합산 — 교체(청산 회전·VR 롤오버·재설정)일의 이중 합산 방지
            for (DailyCycleBook.Slot slot : cursor.slots(date)) {
                if (slot.source() == null) continue; // 스냅샷이 아직 없는 전략
                CycleView view = cycleById.get(slot.source().id());
                List<StrategyCycle> chain = chainUpTo(cursor.seen(slot.strategyId()), slot.source());
                ChainAdjustment adj = adjustments.compute(slot.strategyId(),
                        (_, cached) -> chainAdjustment(chain, cached, cycleById));
                LocalDate endDate = view.cycle().endDate();
                if (endDate != null && date.isAfter(endDate) && book.isLastOfStrategy(view.cycle())) {
                    // 후속 없이 끝난 전략(자동 시작 꺼짐 등) — 자산에서는 빠지고 체인 전체 손익만 원금에서 계속 뺀다(곡선 손익 = summary 총손익, CQ-70)
                    if (view.closed()) {
                        principal = principal.subtract(view.periodPnl());
                        if (adj != null) principal = principal.subtract(adj.realized());
                    }
                    continue;
                }
                asset = asset.add(slot.position().totalAssetWithAvgPriceFallback());
                principal = principal.add(view.principalOn(date));
                if (adj != null) { // 앞선 종료 사이클의 손익은 유지하고 전략 밖으로 빠진 금액(surplus)만 자산·원금에 더한다
                    asset = asset.add(adj.surplus());
                    principal = principal.subtract(adj.realized()).add(adj.surplus());
                }
            }
            points.add(new EquityPoint(date,
                    currency.round(asset), currency.round(principal)));
        }
        return points;
    }

    // 체인 보정 합계 — 마지막 사이클 앞의 종료 사이클 i마다 realized_i = end-start, surplus_i = max(0, end_i - open_{i+1}). lastId·chainSize는 재계산 여부 판단용
    private record ChainAdjustment(UUID lastId, int chainSize, BigDecimal realized, BigDecimal surplus) {}

    // 스냅샷이 들어온 사이클(생성순) 중 값 출처 사이클까지 — 아직 시작하지 않은 뒤 사이클(시작예정일 전 재설정)은 빠진다
    private static List<StrategyCycle> chainUpTo(List<StrategyCycle> seen, StrategyCycle source) {
        int end = 0;
        while (end < seen.size() && !seen.get(end).id().equals(source.id())) end++;
        return seen.subList(0, Math.min(end + 1, seen.size()));
    }

    // 체인이 하나뿐이면 보정 없음(null). 체인이 그대로면(같은 마지막·길이) 이전 계산을 쓴다
    private static ChainAdjustment chainAdjustment(List<StrategyCycle> chain, ChainAdjustment cached,
                                                   Map<UUID, CycleView> cycleById) {
        if (chain.size() < 2) return null;
        UUID lastId = chain.getLast().id();
        if (cached != null && cached.chainSize() == chain.size() && cached.lastId().equals(lastId)) return cached;
        BigDecimal realized = BigDecimal.ZERO;
        BigDecimal surplus = BigDecimal.ZERO;
        for (int i = 0; i < chain.size() - 1; i++) {
            CycleView prev = cycleById.get(chain.get(i).id());
            if (!prev.closed()) continue;
            realized = realized.add(prev.periodPnl());
            surplus = surplus.add(prev.cycle().endAmount().subtract(cycleById.get(chain.get(i + 1).id()).cycle().openAmount()).max(BigDecimal.ZERO));
        }
        return new ChainAdjustment(lastId, chain.size(), realized, surplus);
    }
}
