package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.SplitProbe;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.application.service.SessionTradeDates;
import com.kista.tradingcore.trading.adapter.out.persistence.StockSplitStore;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.application.service.support.TradingBatchGuard;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.StockSplit;
import com.kista.tradingcore.trading.domain.model.StockSplitSource;
import com.kista.tradingcore.trading.domain.model.StockSplitStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.Collection;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

// 주식분할 검사와 차단 — 틀린 원장이나 틀린 시세로 주문하지 않게 한다. 검사 자체가 실패하면 통과가 아니라 차단이다.
// 기동 리스너(adapter.in.event)가 restoreOnStartup을 부르므로 클래스만 public이다
@Slf4j
@Component
@RequiredArgsConstructor
public class SplitGuard {

    private static final String PENDING_MESSAGE = "주식분할 반영 전이라 주문을 내지 않았습니다.";
    private static final String UNVERIFIED_MESSAGE = "주식분할 여부를 확인하지 못해 주문을 내지 않았습니다. 관리자가 확인 중입니다.";

    private final StockSplitStore splitStore;             // 분할과 전략별 반영 기록
    private final MarketDataClient marketData;            // 분할 조정 검사용 종가와 비율 보정
    private final MarketCalendarPort calendar;            // KST 거래일 ↔ 미국 세션일
    private final SplitTimes times;                       // 분할 발효 시각
    private final TradingBatchGuard batchGuard;           // 사용자 알림
    private final ApplicationEventPublisher eventPublisher; // 관리자 알림
    private final Clock clock;                            // 발효 판정 기준 시각
    private final Map<StrategyTicker, AppliedOverride> overridden = new ConcurrentHashMap<>(); // 걸어 둔 보정 — 근거 분할이 바뀌면 풀 수 있게

    // 걸어 둔 보정 한 건
    private record AppliedOverride(LocalDate exDate, BigDecimal divisor) {
        // 이 보정의 근거가 되는 분할인지 — 해제했거나 날짜·비율이 바뀌었으면 아니다
        boolean isFor(StockSplit split) {
            return split.status() != StockSplitStatus.DISMISSED && split.exDate().equals(exDate)
                    && split.ratio() != null && split.ratio().multiply(BigDecimal.ONE).compareTo(divisor) == 0;
        }
    }

    // 시세를 다시 판정해 보정을 맞춘 뒤, 분할 반영 대기 전략과 확인하지 못한 종목의 전략을 뺀다
    List<BatchContext> excludeBlocked(List<BatchContext> contexts, LocalDate tradeDate, String batchLabel) {
        if (contexts.isEmpty()) return contexts;
        Set<StrategyTicker> tickers = contexts.stream().map(ctx -> ctx.strategy().ticker()).collect(Collectors.toCollection(() -> EnumSet.noneOf(StrategyTicker.class)));
        Set<StrategyTicker> blocked; // 통째로 빼는 종목
        Set<UUID> pending;
        try {
            Probes probes = probe(tickers, tradeDate);
            Map<StrategyTicker, List<StockSplit>> known = loadKnown(tickers); // HTTP 뒤에 읽는다 — 그 사이의 해제·수정을 옛 목록으로 덮지 않게
            blocked = judgePrices(tickers, probes, known, tradeDate);
            for (StrategyTicker ticker : tickers) {
                try {
                    ensurePendingInForce(known.getOrDefault(ticker, List.of()), tradeDate);
                } catch (RuntimeException e) {
                    blocked.add(ticker);
                    alertFailure(ticker + " 반영 대기 기록 실패", tradeDate, e);
                }
            }
            pending = splitStore.findPendingStrategyIds(contexts.stream().map(ctx -> ctx.strategy().id()).toList());
        } catch (RuntimeException e) {
            // 어느 전략이 대기 중인지 모르므로 전부 뺀다(fail-closed)
            alertFailure("전체 검사 실패", tradeDate, e);
            blocked = tickers;
            pending = Set.of();
        }
        return exclude(contexts, blocked, pending, tradeDate, batchLabel);
    }

    private List<BatchContext> exclude(List<BatchContext> contexts, Set<StrategyTicker> blocked, Set<UUID> pending,
                                       LocalDate tradeDate, String batchLabel) {
        Map<Boolean, List<BatchContext>> split = contexts.stream().collect(Collectors.partitioningBy(
                ctx -> pending.contains(ctx.strategy().id()) || blocked.contains(ctx.strategy().ticker())));
        List<BatchContext> excluded = split.get(true);
        if (excluded.isEmpty()) return contexts;
        List<String> names = excluded.stream().map(ctx -> ctx.account().nickname() + " " + ctx.strategy().ticker()).toList();
        log.warn("주식분할 차단 — 거래일 {} {} 계획 제외 {}", tradeDate, batchLabel, names);
        alertAdmin("[주식분할 차단] 거래일 " + tradeDate + " " + batchLabel + "에서 " + names.size() + "개 전략을 뺐습니다: " + names);
        excluded.forEach(ctx -> batchGuard.notifySkipped(ctx,
                pending.contains(ctx.strategy().id()) ? PENDING_MESSAGE : UNVERIFIED_MESSAGE));
        return split.get(false);
    }

    // 판정과 보정만 하고 제외하지 않는다. 실패는 알리고 넘어간다
    void refreshPrices(Collection<StrategyTicker> tickers, LocalDate tradeDate) {
        if (tickers.isEmpty()) return;
        try {
            Set<StrategyTicker> distinct = EnumSet.copyOf(tickers);
            Probes probes = probe(distinct, tradeDate);
            judgePrices(distinct, probes, loadKnown(distinct), tradeDate);
        } catch (RuntimeException e) {
            alertFailure("시세 보정 실패 " + tickers, tradeDate, e);
        }
    }

    // 보정은 메모리에만 있어 재시작하면 사라진다 — 최근 분할 종목만 다시 판정한다
    public void restoreOnStartup() {
        ZonedDateTime now = ZonedDateTime.now(clock);
        LocalDate today = LocalDate.ofInstant(now.toInstant(), TimeZones.KST);
        try {
            LocalDate tradeDate = SessionTradeDates.firstOpenOnOrAfter(SessionTradeDates.nextTradeDate(now, calendar), calendar)
                    .orElseThrow(() -> new IllegalStateException("다음 거래일을 찾지 못했습니다."));
            LocalDate session = calendar.usSessionDateOf(tradeDate);
            LocalDate lookbackStart = times.lookbackStart(session);
            Set<StrategyTicker> tickers = splitStore.findByTickersSince(List.of(StrategyTicker.values()), lookbackStart).stream()
                    .filter(split -> isRecent(split, lookbackStart, session)).map(StockSplit::ticker).collect(Collectors.toSet());
            refreshPrices(tickers, tradeDate);
        } catch (RuntimeException e) {
            alertFailure("기동 시 시세 보정 복구 실패", today, e);
        }
    }

    // 분할 반영을 기다리는 전략 — 발효한 분할의 대기 기록을 먼저 만든다. 실패는 그대로 던진다(호출부가 막도록)
    Set<UUID> pendingIds(Collection<UUID> strategyIds) {
        if (strategyIds.isEmpty()) return Set.of();
        LocalDate today = LocalDate.ofInstant(clock.instant(), TimeZones.KST);
        loadKnown(EnumSet.allOf(StrategyTicker.class)).values().forEach(splits -> ensurePendingInForce(splits, today));
        return splitStore.findPendingStrategyIds(strategyIds);
    }

    // 최근 10개 세션 안에 적용된 분할 — 해제한 것은 빼고, 여럿이면 가장 늦은 것
    Optional<StockSplit> recentSplit(StrategyTicker ticker, LocalDate tradeDate) {
        LocalDate session = calendar.usSessionDateOf(tradeDate);
        LocalDate lookbackStart = times.lookbackStart(session);
        return splitStore.findByTickersSince(List.of(ticker), lookbackStart).stream()
                .filter(split -> split.status() != StockSplitStatus.DISMISSED && isRecent(split, lookbackStart, session))
                .reduce((_, later) -> later); // 분할일 오름차순
    }

    // 종목별 분할 전체 — 오래된 분할도 읽는다. 대기 기록을 만들지 못한 채 지나간 분할을 놓치지 않는다(분할은 해마다 몇 건뿐이다)
    private Map<StrategyTicker, List<StockSplit>> loadKnown(Set<StrategyTicker> tickers) {
        return splitStore.findByTickersSince(tickers, LocalDate.EPOCH).stream().collect(Collectors.groupingBy(StockSplit::ticker));
    }

    // 분할 검사용 종가 — failure는 조회 자체가 실패했을 때의 원인
    private record Probes(Map<StrategyTicker, SplitProbe> byTicker, @Nullable String failure) {}

    private Probes probe(Set<StrategyTicker> tickers, LocalDate tradeDate) {
        LocalDate session = calendar.usSessionDateOf(tradeDate);
        try {
            return new Probes(marketData.probeSplits(tickers, session), null);
        } catch (RuntimeException e) {
            // 한 번에 묶어 부르므로 실패하면 모든 종목이 값 없음이다
            log.warn("[주식분할] 분할 검사용 시세 조회 실패: {}", e.getMessage());
            return new Probes(Map.of(), e.getMessage());
        }
    }

    // 종목별로 판정하고 보정을 맞춘다. 반환은 이번 배치에서 통째로 빼야 하는 종목
    private Set<StrategyTicker> judgePrices(Set<StrategyTicker> tickers, Probes probes, Map<StrategyTicker, List<StockSplit>> known, LocalDate tradeDate) {
        LocalDate session = calendar.usSessionDateOf(tradeDate);
        LocalDate lookbackStart = times.lookbackStart(session);
        Set<StrategyTicker> blocked = EnumSet.noneOf(StrategyTicker.class);
        Set<StrategyTicker> unread = EnumSet.noneOf(StrategyTicker.class);
        for (StrategyTicker ticker : tickers) {
            List<StockSplit> splits = known.getOrDefault(ticker, List.of());
            // 해제하지 않은 최근 분할
            List<StockSplit> active = splits.stream()
                    .filter(split -> split.status() != StockSplitStatus.DISMISSED && isRecent(split, lookbackStart, session)).toList();
            SplitProbe probe = probes.byTicker().get(ticker);
            try {
                // 시세를 읽었는지와 관계없이 근거가 사라진 보정부터 푼다
                AppliedOverride override = overridden.get(ticker);
                if (override != null && splits.stream().noneMatch(split -> override.isFor(split) && !split.exDate().isAfter(session))) {
                    clearOverride(ticker);
                }
                switch (probe == null ? new SplitPriceCheck.NoData() : SplitPriceCheck.check(probe, splits, session, lookbackStart)) {
                    case SplitPriceCheck.Normal _ -> {
                        // 걸어 둔 보정을 모르는 재시작 뒤에도, 해제한 분할이어도 부른다 — 조정 전 값이 캐시에 최대 24시간 남는다
                        if (splits.stream().anyMatch(split -> isRecent(split, lookbackStart, session))) clearOverride(ticker);
                    }
                    case SplitPriceCheck.NotAdjustedYet(LocalDate exDate, BigDecimal divisor) -> {
                        log.warn("[주식분할] {} 시세 조정 지연 — {} 전 종가를 {}로 나눠 씁니다", ticker, exDate, divisor.toPlainString());
                        // 정리 조건: 10세션 안에 조정이 끝난다고 본다 — 그때까지 안 끝나면 보정이 재시작 전까지 남는다
                        overridden.put(ticker, new AppliedOverride(exDate, divisor));
                        marketData.overrideUnadjusted(ticker, exDate, divisor);
                    }
                    case SplitPriceCheck.Unknown unknown -> {
                        clearOverride(ticker); // 이상이 보인 캐시와 반쪽 보정을 버린다
                        blocked.add(ticker);
                        registerUnknown(ticker, unknown, tradeDate);
                    }
                    case SplitPriceCheck.NoData _ -> {
                        unread.add(ticker);
                        // 최근 분할이 있으면 조정됐는지 모른 채 주문하지 않는다 — 재시작 뒤라 보정이 없을 수도 있다
                        if (!active.isEmpty()) blocked.add(ticker);
                    }
                }
                // 비율 미정이면 시세가 조정됐는지 알 수 없다 — 분할일 뒤에 만들어 대기 기록이 없는 전략까지 막는다
                if (active.stream().anyMatch(split -> split.ratio() == null)) blocked.add(ticker);
            } catch (RuntimeException e) {
                blocked.add(ticker);
                alertFailure(ticker + " 판정 실패", tradeDate, e);
            }
        }
        if (!unread.isEmpty()) {
            alertAdmin("[주식분할 검사 불가] 거래일 " + tradeDate + " " + unread + " "
                    + (probes.failure() != null ? "시세 조회 실패: " + probes.failure() : "비교할 확정 종가 없음")
                    + " — 최근 분할 종목 " + unread.stream().filter(blocked::contains).toList() + "만 막고 나머지는 통과시킵니다");
        }
        return blocked;
    }

    // 설명되지 않는 비율을 분할로 등록하고 대기 기록을 만든다. 비율은 관측값에 센트 반올림이 섞여 미정으로 두고 관리자가 확정한다
    private void registerUnknown(StrategyTicker ticker, SplitPriceCheck.Unknown unknown, LocalDate tradeDate) {
        splitStore.insertIfAbsent(new StockSplit(null, ticker, unknown.exDate(), null,
                StockSplitSource.PRICE_CHECK, null, StockSplitStatus.DETECTED));
        // 이미 있던 행(동시 배치·등록·해제)일 수 있어 저장된 값을 다시 읽는다
        StockSplit stored = splitStore.findByTickersSince(List.of(ticker), unknown.exDate()).stream()
                .filter(split -> split.exDate().equals(unknown.exDate())).findFirst()
                .orElseThrow(() -> new IllegalStateException("등록한 주식분할을 다시 읽지 못했습니다."));
        String detail = "거래일 " + tradeDate + " " + ticker + " 분할일 " + unknown.exDate()
                + ", 관측 비율(원주가÷조정가) " + unknown.observedRatio().toPlainString();
        if (stored.status() == StockSplitStatus.DISMISSED) {
            // 해제한 분할의 비율로 설명되지 않는다 — 해제 기록은 그대로 두고 배치마다 막는다
            alertAdmin("[주식분할 비율 확인] " + detail + " — 해제한 분할과 비율이 달라 이 종목의 주문을 막습니다. 그 분할의 날짜와 비율을 바로잡으면 풀립니다");
            return;
        }
        ensurePending(stored);
        alertAdmin("[주식분할 감지] " + detail + " — 등록된 분할로 설명되지 않아 이 종목의 주문을 막습니다. 날짜와 비율을 확인하세요");
    }

    private void clearOverride(StrategyTicker ticker) {
        overridden.remove(ticker);
        marketData.overrideUnadjusted(ticker, null, null);
    }

    // 발효한 분할마다 대기 기록을 만든다 — 직전 세션이 마감했거나 분할일 이후 거래일이면 발효다
    private void ensurePendingInForce(List<StockSplit> splits, LocalDate tradeDate) {
        splits.stream()
                .filter(split -> split.status() != StockSplitStatus.DISMISSED)
                .filter(split -> !tradeDate.isBefore(times.firstTradeDate(split.exDate())) || !clock.instant().isBefore(times.effectiveAt(split.exDate())))
                .forEach(this::ensurePending);
    }

    // 대상은 분할일 뉴욕 0시 전에 만든 전략이다
    private void ensurePending(StockSplit split) {
        splitStore.ensurePending(split, split.exDate().atStartOfDay(TimeZones.NY).toInstant());
    }

    private static boolean isRecent(StockSplit split, LocalDate lookbackStart, LocalDate session) {
        return split.exDate().isAfter(lookbackStart) && !split.exDate().isAfter(session);
    }

    private void alertFailure(String what, LocalDate tradeDate, RuntimeException e) {
        log.error("[주식분할] {} — 거래일 {}", what, tradeDate, e);
        alertAdmin("[주식분할 검사 오류] 거래일 " + tradeDate + " " + what + ": " + e.getMessage());
    }

    // 알림 실패가 판정을 바꾸지 않게 삼킨다
    private void alertAdmin(String message) {
        try {
            eventPublisher.publishEvent(new TradingErrorEvent(message));
        } catch (RuntimeException e) {
            log.warn("[주식분할] 관리자 알림 실패: {}", e.getMessage());
        }
    }
}
