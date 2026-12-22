package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.matching.domain.strategy.DcaInput;
import java.util.NoSuchElementException;
import com.kista.tradingcore.broker.application.service.BrokerCallGuard;
import com.kista.shared.kernel.DcaIndicator;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.DailyCandleQuery;
import com.kista.tradingcore.broker.domain.model.BrokerCandle;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.DcaIndicators;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.DcaStrategyConfig;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.DcaCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.DcaSchedule;
import com.kista.tradingcore.trading.application.port.output.DcaExecutionPort;
import com.kista.tradingcore.trading.application.port.output.FearGreedIndexPort;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import com.kista.tradingcore.trading.application.port.output.StrategyDcaDetailPort;
import com.kista.tradingcore.trading.application.port.output.TradingBatchRunPort;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.Strategy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

// 주식 DCA plan() 입력 수집 — 규칙마다 판정 이력·기존 주문 복구·timing·실행일 확인 후 250봉 종가(신선도 검증·세션 캐시)·
// 원장 기준 매수·매도 상한·CNN 지수를 모은다(증권사 잔고 미조회). 부작용 없음(이력 기록 안 함) — 프리뷰도 이 경로를 타며, 복구 기록은 배치(TradingCandidatePlanner)가 한다
@Slf4j
@Component
@RequiredArgsConstructor
class DcaPlanInputCollector {

    private static final int PREVIOUS_SESSION_SCAN_DAYS = 10; // 직전 개장일 역탐색 상한 (연휴 여유)
    private static final Duration FEAR_GREED_TTL = Duration.ofMinutes(10); // 배치 1회를 덮는 길이 — 10분 안의 재계획은 같은 값

    private final MarketCalendarPort marketCalendarPort;
    private final MarketDataClient marketData;
    private final FearGreedIndexPort fearGreedIndexPort;    // FEAR_GREED 조건용 CNN 지수
    private final OrderPort orderPort;
    private final StrategyDcaDetailPort dcaDetailPort;
    private final DcaExecutionPort dcaExecutionPort;        // 판정 완료 여부 조회 전용(읽기)
    private final StrategyLedgerBudget ledgerBudget;        // 주식 BUY 가용 — 원장 예수금 − 체결 전 BUY 약정
    private final TradingBatchRunPort batchRunPort;         // 마감 리포트 여부 — 리포트 후엔 취소분 체결이 원장에 반영됨
    // (ticker, US 세션) → 검증된 종가 — 세션 이전 확정 봉은 불변이라 배치·전략 간 공유, 실패는 캐시하지 않음
    private final Map<CandleKey, List<BigDecimal>> closeCache = new ConcurrentHashMap<>();
    // timing별 CNN 지수 단기 메모 — 같은 배치의 전략들이 공유, TTL 경과·실패 시 재조회
    private final Map<OrderTiming, FearGreedMemo> fearGreedMemo = new ConcurrentHashMap<>();
    InstantSource clock = InstantSource.system(); // TTL 판정용 시계 — 테스트에서 고정 시계로 교체
    // 직전 US 개장일 세션 메모 — 일봉 신선도 검증에서 같은 세션의 전략들이 캘린더 스캔을 공유
    private final Map<LocalDate, LocalDate> previousOpenCache = new ConcurrentHashMap<>();

    private record CandleKey(StrategyTicker ticker, LocalDate usSession) {}

    private record FearGreedMemo(BigDecimal value, Instant fetchedAt) {}

    // currentPrice: 배치 시작 시점 현재가(null 허용) — BUY 기준가 max(전일 종가, 현재가) 산정용
    // ledger: 원장(최신 cycle_position) — AVG_PRICE 평단·SELL 보유 상한·보유 비율 기준
    // existingOrders: 같은 사이클·거래일 PLANNED/PLACED 주문 — 규칙 leg가 있으면 재판정 없이 복구 대상
    DcaCollected collect(BatchContext ctx, LocalDate tradeDate, Set<OrderTiming> creatableTimings,
                         List<Order> existingOrders, BigDecimal currentPrice, AccountBalance ledger) {
        return collect(ctx, tradeDate, creatableTimings, existingOrders, currentPrice, ledger, true);
    }

    // 미리보기용 — 공포탐욕 메모를 읽기만 한다. 개장 직전 미리보기가 남긴 값으로 개장 배치가 판정하지 않게 한다
    DcaCollected collectForPreview(BatchContext ctx, LocalDate tradeDate, Set<OrderTiming> creatableTimings,
                                   List<Order> existingOrders, AccountBalance ledger) {
        return collect(ctx, tradeDate, creatableTimings, existingOrders, null, ledger, false);
    }

    private DcaCollected collect(BatchContext ctx, LocalDate tradeDate, Set<OrderTiming> creatableTimings,
                                 List<Order> existingOrders, BigDecimal currentPrice, AccountBalance ledger, boolean memoizeFearGreed) {
        Strategy strategy = ctx.strategy();
        DcaStrategyConfig config = dcaDetailPort.findActiveByStrategyId(strategy.id())
                .orElseThrow(() -> new NoSuchElementException("DCA 설정이 없습니다: " + strategy.id()));
        List<DcaCycleOrderStrategy.DcaRuleInputs> due = new ArrayList<>();
        Map<String, Order> recoveries = new LinkedHashMap<>();
        List<Order> todayOrders = null;          // 종결 주문 포함 당일 주문 — 처음 필요할 때 1회 조회
        // SELL 상한 = 원장 보유 − 같은 사이클·거래일 기존 SELL − 취소된 접수 SELL(체결분) — 취소분은 SELL 규칙이 처음 필요할 때 1회
        BigDecimal sellable = ledger == null ? null : ledger.holdings().subtract(reservedSell(existingOrders)).max(BigDecimal.ZERO);
        BigDecimal buyCash = null;               // 주식 BUY 가용 — 원장 예수금 잔여, BUY 규칙이 처음 필요할 때 1회
        boolean buyCashLoaded = false;
        boolean sellCapped = false;              // 취소 SELL 차감 적용 여부 — SELL 규칙이 처음 필요할 때 1회
        for (DcaRule rule : config.rules()) {
            String key = rule.ruleKey();
            if (dcaExecutionPort.find(strategy.id(), key, tradeDate).isPresent()) continue; // 이미 판정됨

            // 주문 저장 후 이력 기록 전 중단된 재개 — 기존 규칙 주문으로 ORDERED 복구 (다른 timing 배치에서도 복구되도록 timing 판정보다 먼저)
            Order existing = existingOrders.stream().filter(o -> rule.orderLeg().equals(o.orderLeg())).findFirst().orElse(null);
            if (existing != null) {
                recoveries.put(key, existing);
                continue;
            }

            if (!creatableTimings.contains(rule.timing())) continue;
            LocalDate usSession = marketCalendarPort.usSessionDateOf(tradeDate);
            if (!DcaSchedule.isExecutionDay(usSession, rule, marketCalendarPort::isUsSessionOpen)) continue;

            // PLANNED/PLACED 외 상태(FILLED 등)로 넘어간 당일 규칙 주문 — 이력만 누락된 경우 다시 접수하지 않고 복구
            if (todayOrders == null) todayOrders = orderPort.findByStrategyId(strategy.id(), tradeDate, tradeDate);
            Order terminal = todayOrders.stream().filter(o -> rule.orderLeg().equals(o.orderLeg())).findFirst().orElse(null);
            if (terminal != null) {
                recoveries.put(key, terminal);
                continue;
            }

            boolean sell = rule.direction() == OrderDirection.SELL;
            // 리포트 전 접수 후 취소된 당일 SELL의 체결분은 원장이 마감 리포트 전까지 줄지 않는다 — 기록된 체결분(모르면 주문 수량)을 차감
            if (sell && sellable != null && !sellCapped) {
                sellable = sellable.subtract(cancelledPlacedSell(todayOrders, strategy.id(), tradeDate)).max(BigDecimal.ZERO);
                sellCapped = true;
            }
            if (!sell && !buyCashLoaded) {
                // 원장 예수금 − 같은 날 PLANNED·SUBMITTING·PLACED BUY − 리포트 전 취소 BUY 체결분 (시드 전략과 같은 정의)
                buyCash = ledgerBudget.remaining(ctx.currentCycle(), tradeDate).max(BigDecimal.ZERO);
                buyCashLoaded = true;
            }
            due.add(new DcaCycleOrderStrategy.DcaRuleInputs(rule, ctx.account().brokerRef().broker().getCurrency(),
                    loadCloses(strategy.ticker(), usSession), ledger, sell ? sellable : null,
                    loadFearGreed(rule, memoizeFearGreed), currentPrice, sell ? null : buyCash));
        }
        return new DcaCollected(new DcaInput(List.copyOf(due)), Map.copyOf(recoveries));
    }

    // 조회 US 세션 이전 확정 종가 250봉 — 실패·피드 지연(마지막 봉 ≠ 직전 개장일)이면 null(DATA_UNAVAILABLE)
    private List<BigDecimal> loadCloses(StrategyTicker ticker, LocalDate usSession) {
        closeCache.keySet().removeIf(k -> !k.usSession().equals(usSession)); // 지난 세션 제거 — 맵 크기 ≤ 티커 수
        // computeIfAbsent — 병렬 그룹이 같은 키를 동시에 조회해도 피드 호출 1회, null(실패)은 저장되지 않는다
        return closeCache.computeIfAbsent(new CandleKey(ticker, usSession), k -> fetchCloses(ticker, usSession));
    }

    private List<BigDecimal> fetchCloses(StrategyTicker ticker, LocalDate usSession) {
        return BrokerCallGuard.tryGet("DCA 일봉 조회: ticker=" + ticker + ", usSession=" + usSession, () -> {
            List<BrokerCandle> candles = marketData.dailyCandles(ticker.name(),
                    DailyCandleQuery.lastBefore(usSession, DcaIndicators.CLOSE_WINDOW, DailyCandleQuery.Adjustment.ALL));
            LocalDate expected = previousOpenSession(usSession);
            if (candles.isEmpty() || expected == null || !candles.getLast().date().equals(expected)) {
                log.warn("[DCA] 일봉 피드 지연·부족: ticker={}, usSession={}, 기대={}, 마지막={}",
                        ticker, usSession, expected, candles.isEmpty() ? null : candles.getLast().date());
                return null;
            }
            return candles.stream().map(BrokerCandle::close).toList();
        }).orElse(null);
    }

    // usSession 직전 US 개장일 — 휴장 데이터 미존재 등으로 못 찾으면 null
    private LocalDate previousOpenSession(LocalDate usSession) {
        previousOpenCache.keySet().removeIf(k -> !k.equals(usSession)); // 지난 세션 제거 — 맵 크기 ≤ 1
        return previousOpenCache.computeIfAbsent(usSession, this::scanPreviousOpen);
    }

    private LocalDate scanPreviousOpen(LocalDate usSession) {
        for (int i = 1; i <= PREVIOUS_SESSION_SCAN_DAYS; i++) {
            LocalDate d = usSession.minusDays(i);
            if (marketCalendarPort.isUsSessionOpen(d)) return d;
        }
        return null;
    }

    // FEAR_GREED 조건이 있을 때만 CNN 지수 — AT_OPEN은 배치 시점 최신값, AT_CLOSE는 직전 장 마감 뒤 스냅샷(백테스트와 같은 값, 사용자 결정 2026-12-21).
    // timing별 TTL 메모, 실패면 null(DATA_UNAVAILABLE)·캐시 안 함
    // ponytail: 병렬 그룹이 동시에 만료를 보면 CNN을 중복 호출할 수 있다 — 호출 수가 문제되면 락으로 감쌀 것
    private BigDecimal loadFearGreed(DcaRule rule, boolean memoize) {
        if (!rule.hasIndicator(DcaIndicator.FEAR_GREED)) return null;
        OrderTiming timing = rule.timing();
        FearGreedMemo memo = fearGreedMemo.get(timing);
        Instant now = clock.instant();
        if (memo != null && memo.fetchedAt().plus(FEAR_GREED_TTL).isAfter(now)) return memo.value();
        BigDecimal value = (timing == OrderTiming.AT_CLOSE ? fearGreedIndexPort.afterLastClose() : fearGreedIndexPort.latest()).orElse(null);
        if (memoize && value != null) fearGreedMemo.put(timing, new FearGreedMemo(value, now));
        return value;
    }

    // 같은 사이클·거래일 기존 PLANNED/PLACED SELL 수량 합 — 커널이 같은 배치 앞 규칙 계획분을 따로 빼므로 이전 배치 분만
    // 마감 리포트 전 증권사 접수(externalOrderId) 후 CANCELLED된 SELL의 체결분 합 — 기록된 체결량, 모름(null)이면 주문 수량 전체를 상한으로 본다
    // (StrategyLedgerBudget.pendingCancelledFill과 같은 정의, 리포트 후엔 체결분이 이미 원장에 반영돼 0)
    private BigDecimal cancelledPlacedSell(List<Order> todayOrders, UUID strategyId, LocalDate tradeDate) {
        if (batchRunPort.isReported(tradeDate, strategyId)) return BigDecimal.ZERO;
        return todayOrders.stream()
                .filter(o -> o.direction() == OrderDirection.SELL && o.status() == OrderStatus.CANCELLED && o.isBrokerSubmitted())
                .map(o -> o.filledQuantity() == null ? o.quantity() : o.filledQuantity())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal reservedSell(List<Order> existingOrders) {
        return existingOrders.stream().filter(o -> o.direction() == OrderDirection.SELL)
                .map(Order::quantity).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
