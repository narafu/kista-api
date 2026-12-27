package com.kista.tradingcore.trading.application.service.kind.infinite;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyDefaults;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.application.service.BrokerCallGuard;
import com.kista.tradingcore.broker.domain.model.BrokerCandle;
import com.kista.tradingcore.broker.domain.model.DailyCandleQuery;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.matching.domain.model.InfinitePosition;
import com.kista.tradingcore.matching.domain.strategy.InfiniteInput;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.matching.domain.strategy.ReverseInfiniteStrategy;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StockSplitStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.service.kind.CapitalAdjustment;
import com.kista.tradingcore.trading.application.service.kind.CreationDraft;
import com.kista.tradingcore.trading.application.service.kind.CreationSaved;
import com.kista.tradingcore.trading.application.service.kind.DetailRequest;
import com.kista.tradingcore.trading.application.service.kind.PlanRequest;
import com.kista.tradingcore.trading.application.service.kind.StrategyKind;
import com.kista.tradingcore.trading.domain.creation.ResolvedCreation;
import com.kista.tradingcore.trading.domain.creation.StrategyCreationRequest;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.CyclePositionInfiniteDetail;
import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import com.kista.tradingcore.trading.domain.model.KindDetail;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyInfiniteDetail;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

// INFINITE 종류 핸들러
@Slf4j
@Component
@RequiredArgsConstructor
public class InfiniteKind implements StrategyKind {

    // 리버스모드 별지점 계산에 사용할 최근 종가 개수
    private static final int STAR_POINT_WINDOW = 5;

    private final CyclePositionStore cyclePositionStore; // 별지점 대체 경로(원장 행 평균)
    private final StrategyStore strategyStore;
    private final OrderStore orderStore;                 // 같은 거래일에 저장된 리버스 LOC 매도가
    private final MarketDataClient alpaca;               // 별지점용 직전 5거래일 종가(공용 시세 일봉)
    private final StockSplitStore splitStore;            // 원장 대체 경로 — 환산 전 행의 종가를 나눌 비율
    private final MarketCalendarPort marketCalendarPort; // KST 거래일 → 미국 세션일

    @Override
    public StrategyType type() {
        return StrategyType.INFINITE;
    }

    // 오늘의 리버스모드 여부와 첫날 여부를 cycle_position 최근 2건으로 판단
    @Override
    public PlanInput loadPlanInput(PlanRequest request) {
        Strategy strategy = request.strategy();
        StrategyCycle currentCycle = request.cycle();
        Integer divisionCount = resolveDivisionCount(strategy, currentCycle);

        boolean isReverseMode = false;
        boolean isFirstReverseDay = false;
        BigDecimal starPointPrice = null;
        if (currentCycle != null) {
            List<CyclePositionInfiniteDetail> recent = cyclePositionStore.findLatestInfiniteDetails(currentCycle.id(), 2);
            isReverseMode = !recent.isEmpty() && recent.getFirst().isReverseMode();
            isFirstReverseDay = isReverseMode && (recent.size() < 2 || !recent.get(1).isReverseMode());
            // 별지점: 리버스모드 2일차+에서만 계산 (첫날은 MOC 즉시 청산이라 별지점 불필요)
            if (isReverseMode && !isFirstReverseDay) {
                starPointPrice = computeStarPointPrice(strategy, currentCycle.id(), request.tradeDate());
            }
        }

        return new InfiniteInput(divisionCount, request.prevClosePrice(), starPointPrice, isReverseMode, isFirstReverseDay);
    }

    // 분할 수 생략(null)은 설정 기본값으로 정한다
    @Override
    public ResolvedCreation resolveCreationFields(StrategyCreationRequest request, StrategyCreationSettings settings,
                                                  StrategyTicker ticker) {
        int divisionCount = FieldRejectedException.attribute("divisionCount", () -> settings.divisionCount().resolve(request.divisionCount()));
        return new ResolvedCreation(ticker, divisionCount, null, null, null);
    }

    // 버전 상세(분할 수)와 시작 포지션의 리버스모드 상세(false)
    @Override
    public void saveCreationDetail(CreationSaved saved, CreationDraft draft) {
        strategyStore.saveInfiniteDetail(new StrategyInfiniteDetail(saved.version().id(), draft.resolved().divisionCount()));
        cyclePositionStore.saveInfiniteDetail(new CyclePositionInfiniteDetail(saved.initialPosition().id(), false));
    }

    // 별지점 계산 — 직전 5거래일 종가 평균(공용 시세 분할 조정 일봉 — 분할 전 종가도 지금 주가 기준이다). 조회 실패·5개 미만이면 원장 행 평균으로 대체하고 warn
    // 미리보기 경로는 readOnly 트랜잭션 안에서 부른다 — 전일종가 조회와 같은 기존 구조, 어댑터 캐시(CANDLES_TTL)로 반복 호출을 줄인다
    private BigDecimal computeStarPointPrice(Strategy strategy, UUID cycleId, LocalDate tradeDate) {
        // 같은 거래일에 이미 저장된 리버스 LOC 매도가 있으면 그 가격이 그날의 별지점이다 — 누락된 매수 leg만 뒤에 계산될 때 출처(일봉/원장 대체)가 달라 매수가가 매도가 위로 가는 것을 막는다
        // 매수 leg는 가격 캡으로 낮아졌을 수 있어 쓰지 않는다
        Optional<BigDecimal> storedSellPrice = orderStore.findPlannedOrPlacedByCycleAndDate(cycleId, tradeDate).stream()
                .filter(o -> ReverseInfiniteStrategy.LOC_SELL_LEG.equals(o.orderLeg()) && o.price() != null)
                .map(Order::price).findFirst();
        if (storedSellPrice.isPresent()) return storedSellPrice.get();
        LocalDate usSessionDate = marketCalendarPort.usSessionDateOf(tradeDate); // KST 거래일 → 미국 세션일
        Optional<List<BrokerCandle>> fetched = BrokerCallGuard.tryGet("strategyId=" + strategy.id(), () -> alpaca.dailyCandles(
                strategy.ticker().name(), DailyCandleQuery.lastBefore(usSessionDate, STAR_POINT_WINDOW, DailyCandleQuery.Adjustment.SPLIT)));
        List<BrokerCandle> candles = fetched.orElse(List.of());
        if (candles.size() >= STAR_POINT_WINDOW) {
            return average(candles.stream().map(BrokerCandle::close).toList());
        }
        // 조회 실패는 tryGet이 이미 warn — 성공했는데 모자랄 때만 따로 남긴다
        if (fetched.isPresent()) {
            log.warn("[strategyId={}] 별지점 일봉 {}개(필요 {}개) — 원장 행 평균으로 대체합니다", strategy.id(), candles.size(), STAR_POINT_WINDOW);
        }
        return starPointFromLedger(strategy.id(), cycleId);
    }

    // 대체 경로: INFINITE 상세가 있는 최신 STAR_POINT_WINDOW(5)건(리포트·개장 행)의 종가 평균
    // 수동 체결 보정 행은 체결가가 closingPrice에 들어가므로 상세 유무로 제외한다
    // 포지션이 없으면(첫날) null 반환 — 호출측에서 첫날 분기 처리
    private BigDecimal starPointFromLedger(UUID strategyId, UUID cycleId) {
        Map<CyclePosition, SplitRatio> conversions = loadConversions(strategyId);
        Set<UUID> conversionIds = conversions.keySet().stream().map(CyclePosition::id).collect(Collectors.toSet());
        // 환산 행에 상세가 붙었으면(투자금 조정) 직전 리포트 행과 같은 날의 종가가 두 번 들어간다 — 그만큼 더 읽고 뺀다
        List<CyclePosition> recentPositions = cyclePositionStore.findLatestWithInfiniteDetailByCycleId(cycleId, STAR_POINT_WINDOW + conversions.size()).stream()
                .filter(p -> !conversionIds.contains(p.id())).limit(STAR_POINT_WINDOW).toList();
        List<BigDecimal> closingPrices = recentPositions.stream()
                .filter(p -> p.closingPrice() != null && p.closingPrice().compareTo(BigDecimal.ZERO) > 0)
                .map(p -> convertedClose(p, conversions))
                .toList();
        return closingPrices.isEmpty() ? null : average(closingPrices);
    }

    // 주식분할 환산 행별 비율 — 앞뒤는 행의 생성 시각으로 가린다. 반영 시각(appliedAt)은 앱 시계라 원장 행의 DB 시각과 비교하지 않는다
    // 보유 0·종가 없음으로 반영했으면 환산 행이 없다. 그때 최신 행은 종가 없는 개장 행이라 나눌 앞선 종가도 없다
    private Map<CyclePosition, SplitRatio> loadConversions(UUID strategyId) {
        Map<UUID, SplitRatio> ratios = new HashMap<>();
        splitStore.findAppliedByStrategyId(strategyId).forEach((split, application) -> {
            if (application.cyclePositionId() != null) ratios.put(application.cyclePositionId(), split.ratio());
        });
        if (ratios.isEmpty()) return Map.of();
        return cyclePositionStore.findByIds(List.copyOf(ratios.keySet())).stream()
                .collect(Collectors.toMap(Function.identity(), p -> ratios.get(p.id())));
    }

    // 환산 행보다 먼저 만든 행의 종가를 그 분할 비율로 나눈다 — 환산이 여러 번이면 이어서
    private static BigDecimal convertedClose(CyclePosition position, Map<CyclePosition, SplitRatio> conversions) {
        BigDecimal close = position.closingPrice();
        for (Map.Entry<CyclePosition, SplitRatio> conversion : conversions.entrySet()) {
            if (position.createdAt().isBefore(conversion.getKey().createdAt())) close = conversion.getValue().divide(close);
        }
        return close;
    }

    private static BigDecimal average(List<BigDecimal> prices) {
        BigDecimal sum = prices.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        return sum.divide(BigDecimal.valueOf(prices.size()), Currency.USD.amountScale(), RoundingMode.HALF_UP);
    }

    // 사이클 버전의 분할 수, 사이클이 없으면 활성 버전 — 상세가 없으면 기본값
    private Integer resolveDivisionCount(Strategy strategy, StrategyCycle currentCycle) {
        if (currentCycle != null && currentCycle.strategyVersionId() != null) {
            return strategyStore.findInfiniteDetail(currentCycle.strategyVersionId())
                    .map(StrategyInfiniteDetail::divisionCount)
                    .orElse(StrategyDefaults.DEFAULT_DIVISION_COUNT);
        }
        return strategyStore.findActiveInfiniteDetail(strategy.id())
                .map(StrategyInfiniteDetail::divisionCount)
                .orElse(StrategyDefaults.DEFAULT_DIVISION_COUNT);
    }

    // 분할 수(활성 버전)·리버스모드·현재 회차
    @Override
    public Map<UUID, KindDetail> loadDetails(List<DetailRequest> requests) {
        Map<UUID, StrategyInfiniteDetail> versionDetails = strategyStore.findInfiniteDetails(
                requests.stream().map(DetailRequest::activeVersionId).filter(Objects::nonNull).toList());
        // 리버스모드는 최신 INFINITE 상세 기준 — 수동 보정 행(상세 없음)이 최신 포지션이어도 유지된다
        Map<UUID, CyclePositionInfiniteDetail> positionDetails = cyclePositionStore.findLatestInfiniteDetailsByCycleIds(
                requests.stream().map(DetailRequest::latestCycle).filter(Objects::nonNull).map(StrategyCycle::id).toList());
        return requests.stream().collect(Collectors.toMap(r -> r.strategy().id(), r -> {
            int divisionCount = Optional.ofNullable(r.activeVersionId()).map(versionDetails::get)
                    .map(StrategyInfiniteDetail::divisionCount).orElse(StrategyDefaults.DEFAULT_DIVISION_COUNT);
            boolean isReverseMode = Optional.ofNullable(r.latestCycle()).map(cycle -> positionDetails.get(cycle.id()))
                    .map(CyclePositionInfiniteDetail::isReverseMode).orElse(false);
            Double currentRound = Optional.ofNullable(r.latestPosition()).map(pos -> InfinitePosition.calcCurrentRound(
                    pos.avgPrice(), pos.toBalance().wholeShares(), pos.deposit(), divisionCount)).orElse(null);
            return new KindDetail.Infinite(divisionCount, isReverseMode, currentRound);
        }));
    }

    // 무한매수 0주 인출 — 보유를 모두 빼면 CapitalLedgerService가 같은 트랜잭션에서 사이클을 끝내므로 주문 계산에는 영향이 없다.
    // 끝난 사이클의 마지막 행을 리버스로 남기지 않도록(조회·통계) 일반 모드로 덮어쓰는 정리만 한다(PK=포지션 행 upsert)
    @Override
    public void beforeCapitalWithdrawn(CapitalAdjustment adjustment) {
        if (adjustment.after().holdings().signum() != 0) return;
        releaseReverseMode(adjustment);
    }

    // 리버스 중 투자금 추가 — 추가 뒤 원장으로 더 이상 최종회차(소진)가 아니면 일반모드로 돌린다. 리버스로 두면 쿼터매수(예수금/4)가 1회분의 몇 배로 커진다
    // 추가액 크기는 보지 않는다. 오늘 이미 만든 리버스 주문은 취소하지 않고 다음 계획부터 일반모드다
    @Override
    public void afterCapitalInjected(CapitalAdjustment adjustment) {
        // 전일종가는 보유 0일 때만 쓰인다 — 리버스는 보유가 있는 사이클이라 최신 행 종가로 충분하다
        InfinitePosition position = new InfinitePosition(adjustment.after(), adjustment.strategy().ticker(),
                adjustment.latest().closingPrice(), resolveDivisionCount(adjustment.strategy(), adjustment.cycle()));
        if (position.holdings() == 0 || position.isFinalRound()) return;
        releaseReverseMode(adjustment);
    }

    // 최신 행의 리버스모드 해제 — 리버스가 아니면 아무것도 하지 않는다
    private void releaseReverseMode(CapitalAdjustment adjustment) {
        List<CyclePositionInfiniteDetail> recent = cyclePositionStore.findLatestInfiniteDetails(adjustment.cycle().id(), 1);
        if (!recent.isEmpty() && recent.getFirst().isReverseMode()) {
            cyclePositionStore.saveInfiniteDetail(new CyclePositionInfiniteDetail(adjustment.latest().id(), false));
            log.info("[strategyId={}] 투자금 조정으로 리버스모드 해제", adjustment.strategy().id());
        }
    }
}
