package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.PriceSnapshot;
import com.kista.tradingcore.broker.domain.model.SplitProbe;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.application.service.SessionTradeDates;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StockSplitStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.application.service.support.TradingBatchGuard;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import com.kista.tradingcore.trading.domain.model.StockSplit;
import com.kista.tradingcore.trading.domain.model.StockSplitSource;
import com.kista.tradingcore.trading.domain.model.StockSplitStatus;
import com.kista.tradingcore.trading.domain.model.Strategy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.Collection;
import java.util.Collections;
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
    private static final String UNSETTLED_MESSAGE = "주식분할일 장 마감 뒤에 처리할 수 있습니다.";

    // 증권사 현재가 ÷ 전일 종가가 이 범위를 벗어나면 분할로 본다. 과거 비분할 일의 범위는 0.609~1.589였다
    private static final BigDecimal ABNORMAL_BELOW = new BigDecimal("0.55");
    private static final BigDecimal ABNORMAL_ABOVE = new BigDecimal("1.75");
    // 막지는 않지만 위 기준을 조정할 근거로 로그에 남기는 구간의 안쪽 경계
    private static final BigDecimal NEAR_BELOW = new BigDecimal("0.65");
    private static final BigDecimal NEAR_ABOVE = new BigDecimal("1.50");
    private static final int BASE_LOOKBACK_DAYS = 30; // 분할 전 마지막 PRIVACY 기준표를 찾는 달력일 범위
    private static final int PRICE_RATIO_SCALE = 4; // 알림·로그에 적는 비율의 소수 자릿수

    private final StockSplitStore splitStore;             // 분할과 전략별 반영 기록
    private final CyclePositionStore positionStore;       // 전일 종가를 못 읽었을 때 대신 비교할 원장 종가
    private final TradingBatchRunStore batchRunStore;     // 원장 종가가 직전 세션 리포트에서 온 것인지
    private final MarketDataClient marketData;            // 분할 조정 검사용 종가와 비율 보정
    private final MarketCalendarPort calendar;            // KST 거래일 ↔ 미국 세션일
    private final SplitTimes times;                       // 분할 발효 시각
    private final PrivacyTradePort privacyTradePort;      // 분할 전 마지막 PRIVACY 기준표
    private final TradingBatchGuard batchGuard;           // 사용자 알림
    private final ApplicationEventPublisher eventPublisher; // 관리자 알림
    private final Clock clock;                            // 발효 판정 기준 시각
    private final Map<StrategyTicker, AppliedOverride> overridden = new ConcurrentHashMap<>(); // 걸어 둔 보정 — 근거 분할이 바뀌면 풀 수 있게

    // 걸어 둔 보정 한 건
    private record AppliedOverride(LocalDate exDate, BigDecimal divisor) {
        // 이 보정의 근거가 되는 분할인지 — 해제했거나 날짜·비율이 바뀌었으면 아니다
        boolean isFor(StockSplit split) {
            return split.status() != StockSplitStatus.DISMISSED && split.exDate().equals(exDate)
                    && split.ratio() != null && split.ratio().priceDivisor().compareTo(divisor) == 0;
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

    // 증권사 현재가가 전일 종가와 크게 다르면 비율 미정 분할로 등록하고 그 종목의 전략을 모두 뺀다 — 공시와 공용 시세가 함께 틀린 경우를 잡는다
    // 분할일인데 아직 분할 전 가격이거나, 분할일 직전 세션인데 이미 분할 뒤 가격이어도 뺀다 — 3:2처럼 작은 비율은 위 기준에 걸리지 않는다
    // 전일 종가를 현재가로 대체한 종목은 비율이 늘 1이라 이상이 가려진다 — 직전 세션에 리포트한 원장 종가로 판정한다
    // 현재가가 없으면 판정하지 않는다(기존 처리에 맡긴다)
    List<BatchContext> excludeAbnormalPrices(List<BatchContext> contexts, TradingPriceFetcher.PriceContext prices, LocalDate tradeDate) {
        Set<StrategyTicker> blocked = EnumSet.noneOf(StrategyTicker.class);
        Map<UUID, BigDecimal> ledger = ledgerCloses(contexts, prices, tradeDate, blocked);
        for (BatchContext ctx : contexts) {
            StrategyTicker ticker = ctx.strategy().ticker();
            PriceSnapshot price = prices.startPriceSnapshots().get(PriceKey.of(ctx));
            if (price == null || blocked.contains(ticker)) continue;
            if (prices.substitutedPrevCloses().contains(ticker)) {
                BigDecimal ledgerClose = ledger.get(ctx.currentCycle().id());
                if (ledgerClose == null) continue; // 같은 종목의 다른 전략으로 판정했거나 보유가 없다
                price = new PriceSnapshot(price.current(), ledgerClose);
            }
            PriceSnapshot compared = price; // 아래 람다에서 쓴다
            try {
                if (isOutside(price, ABNORMAL_BELOW, ABNORMAL_ABOVE)) {
                    if (isDismissed(ticker, tradeDate)) {
                        log.warn("[accountId={}] {} 현재가 ÷ 전일 종가 {} — 비율 미정으로 해제한 분할이라 통과시킵니다(거래일 {})",
                                ctx.account().id(), ticker, priceRatio(price), tradeDate);
                        continue;
                    }
                    blocked.add(ticker); // 기록에 실패해도 막는다
                    registerAbnormalPrice(ticker, price, tradeDate);
                    continue;
                }
                StockSplit today = splitOn(ticker, tradeDate).orElse(null);
                if (today != null && isStillPreSplit(today, price)) {
                    blocked.add(ticker);
                    alertAdmin("[주식분할 날짜 확인] 거래일 " + tradeDate + " " + ticker + " 분할일 " + today.exDate() + ", 현재가 ÷ 분할 뒤 기준 전일 종가 " + priceRatio(price)
                            + " — 현재가가 아직 분할 전 가격에 가까워 이 종목의 주문을 막습니다. 분할일이 잘못(보통 실제보다 이르게 등록) 적혔을 수 있으니 분할일을 확인하세요. 실제 가격 변동이면 이 배치만 건너뜁니다");
                } else if (splitsAfter(ticker, tradeDate).stream().anyMatch(next -> isAlreadyPostSplit(next, compared))) {
                    blocked.add(ticker);
                    alertAdmin("[주식분할 날짜 확인] 거래일 " + tradeDate + " " + ticker + " 다음 세션이 분할일로 등록돼 있는데 현재가 ÷ 전일 종가 " + priceRatio(price)
                            + " — 현재가가 이미 분할 뒤 가격에 가까워 이 종목의 주문을 막습니다. 분할일이 실제보다 늦게 등록됐을 수 있으니 분할일을 확인하세요. 실제 가격 변동이면 이 배치만 건너뜁니다");
                } else if (!isInside(price, NEAR_BELOW, NEAR_ABOVE)) {
                    log.warn("[accountId={}] {} 현재가 ÷ 전일 종가 {} — 분할 기준에 가깝습니다(거래일 {})",
                            ctx.account().id(), ticker, priceRatio(price), tradeDate);
                }
            } catch (RuntimeException e) {
                blocked.add(ticker);
                alertFailure(ticker + " 현재가 검사 실패", tradeDate, e);
            }
        }
        return exclude(contexts, blocked, Set.of(), tradeDate, "현재가 검사");
    }

    // 전일 종가를 대체한 종목의 사이클별 원장 종가 — 직전 세션을 리포트했고 그 마감 뒤에 적힌 행만 담는다. 보유가 있는데 비교할 종가를 가진 전략이 그 종목에 하나도 없으면 blocked에 넣는다
    // 오래된 종가는 쓰지 않는다 — 그 사이의 등락이 분할을 가리거나 분할처럼 보인다. 끝난 사이클의 재개는 옛 종가를 새 행에 적으므로 저장 시각만으로는 모자란다
    private Map<UUID, BigDecimal> ledgerCloses(List<BatchContext> contexts, TradingPriceFetcher.PriceContext prices, LocalDate tradeDate, Set<StrategyTicker> blocked) {
        List<BatchContext> targets = contexts.stream().filter(ctx -> prices.substitutedPrevCloses().contains(ctx.strategy().ticker())
                && prices.startPriceSnapshots().containsKey(PriceKey.of(ctx))).toList();
        if (targets.isEmpty()) return Map.of();
        try {
            LocalDate session = calendar.usSessionDateOf(tradeDate);
            Instant lastClose = times.effectiveAt(session); // 직전 세션의 마감
            LocalDate lastTradeDate = calendar.kstTradeDateOf(times.previousSession(session));
            Map<UUID, CyclePosition> latest = positionStore.findLatestByCycleIds(targets.stream().map(ctx -> ctx.currentCycle().id()).toList());
            Map<UUID, BigDecimal> closes = targets.stream()
                    .filter(ctx -> latest.containsKey(ctx.currentCycle().id()) && batchRunStore.isReported(lastTradeDate, ctx.strategy().id()))
                    .map(ctx -> latest.get(ctx.currentCycle().id()))
                    .filter(position -> position.closingPrice() != null && !position.createdAt().isBefore(lastClose))
                    .collect(Collectors.toMap(CyclePosition::strategyCycleId, CyclePosition::closingPrice));
            Set<StrategyTicker> comparable = targets.stream().filter(ctx -> closes.containsKey(ctx.currentCycle().id()))
                    .map(ctx -> ctx.strategy().ticker()).collect(Collectors.toSet());
            Set<StrategyTicker> unverified = targets.stream()
                    .filter(ctx -> !comparable.contains(ctx.strategy().ticker()))
                    .filter(ctx -> {
                        CyclePosition position = latest.get(ctx.currentCycle().id());
                        return position == null || position.holdings().signum() > 0; // 보유가 없으면 분할로 틀어질 수량이 없다
                    })
                    .map(ctx -> ctx.strategy().ticker()).collect(Collectors.toCollection(() -> EnumSet.noneOf(StrategyTicker.class)));
            if (!unverified.isEmpty()) {
                blocked.addAll(unverified);
                alertAdmin("[주식분할 검사 불가] 거래일 " + tradeDate + " " + unverified + " 전일 종가를 읽지 못했고 직전 세션의 원장 종가도 없어 이 배치에서 막습니다");
            }
            return closes;
        } catch (RuntimeException e) {
            targets.forEach(ctx -> blocked.add(ctx.strategy().ticker()));
            alertFailure("원장 종가 조회 실패", tradeDate, e);
            return Map.of();
        }
    }

    // 이번 세션의 분할을 관리자가 비율 미정으로 해제했는지 — 실제 가격 변동으로 확인한 것이다. 비율이 있으면 실제 분할을 잘못 해제했을 수 있어 해당하지 않는다
    private boolean isDismissed(StrategyTicker ticker, LocalDate tradeDate) {
        return splitOn(ticker, tradeDate).filter(split -> split.status() == StockSplitStatus.DISMISSED && split.ratio() == null).isPresent();
    }

    // 분할일이 이번 세션인 분할 — 해제한 것도 포함(종목·분할일마다 하나뿐이다)
    private Optional<StockSplit> splitOn(StrategyTicker ticker, LocalDate tradeDate) {
        LocalDate session = calendar.usSessionDateOf(tradeDate);
        return splitStore.findByTickersSince(List.of(ticker), session).stream().filter(split -> split.exDate().equals(session)).findFirst();
    }

    // 분할일이 이번 세션 바로 다음 세션인 분할 — 이번 세션 마감에 발효한다
    private List<StockSplit> splitsAfter(StrategyTicker ticker, LocalDate tradeDate) {
        LocalDate session = calendar.usSessionDateOf(tradeDate);
        return splitStore.findByTickersSince(List.of(ticker), session.plusDays(1)).stream()
                .filter(split -> times.isEffective(split.exDate(), times.settledAt(session))).toList();
    }

    // 현재가가 전일 종가보다 분할 뒤 종가(= 전일 종가 ÷ 비율)에 비율로 더 가까운지 — isStillPreSplit의 반대쪽. 전일 종가는 분할 전 기준이다(공급자가 먼저 조정했으면 excludeBlocked가 이미 뺐다. 그 시세 검사만 실패하고 전일 종가는 읽혔으면 비율이 1이라 잡지 못한다)
    // 분할일 직전 세션의 실제 등락이 이만큼 크면 잘못 막는다: 3:2는 -18.4%, 4:3은 -13.4%, 2:3 병합은 +22.5%를 넘을 때다. 그 배치의 주문만 빠진다
    private static boolean isAlreadyPostSplit(StockSplit split, PriceSnapshot price) {
        if (split.status() == StockSplitStatus.DISMISSED || split.ratio() == null) return false;
        SplitRatio ratio = split.ratio();
        int side = price.current().pow(2).multiply(ratio.to()).compareTo(price.prevClose().pow(2).multiply(ratio.from()));
        return ratio.isReverse() ? side > 0 : side < 0;
    }

    // 현재가가 분할 뒤 기준 전일 종가보다 분할 전 종가(= 전일 종가 × 비율)에 비율로 더 가까운지. 현재가 ÷ 전일 종가가 비율의 제곱근을 넘는지와 같아 제곱해 비교한다
    // 전일 종가는 언제나 분할 뒤 기준이다 — 공급자가 아직 조정하지 않았으면 excludeBlocked가 건 보정으로 나눈 값이고, 조정 여부를 모르면 그 종목은 이미 빠졌다
    // 분할일의 실제 등락이 이만큼 크면 잘못 막는다: 3:2는 +22.5%, 4:3은 +15.5%, 2:3 병합은 -18.4%를 넘을 때다. 그 배치의 주문만 빠지고 다음 배치가 다시 본다
    private static boolean isStillPreSplit(StockSplit split, PriceSnapshot price) {
        if (split.status() == StockSplitStatus.DISMISSED || split.ratio() == null) return false;
        SplitRatio ratio = split.ratio();
        int side = price.current().pow(2).multiply(ratio.from()).compareTo(price.prevClose().pow(2).multiply(ratio.to()));
        return ratio.isReverse() ? side < 0 : side > 0;
    }

    private void registerAbnormalPrice(StrategyTicker ticker, PriceSnapshot price, LocalDate tradeDate) {
        // 조정 전 전일 종가가 캐시에 남지 않게 비운다. 이번 배치가 걸어 둔 보정은 근거가 있으므로 풀지 않는다
        if (!overridden.containsKey(ticker)) clearOverride(ticker);
        registerDetected(ticker, calendar.usSessionDateOf(tradeDate), StockSplitSource.BROKER_PRICE,
                "현재가÷전일 종가 " + priceRatio(price), tradeDate);
    }

    // 현재가 ÷ 전일 종가가 below 미만이거나 above 초과 — 나누지 않고 곱해 비교한다
    private static boolean isOutside(PriceSnapshot price, BigDecimal below, BigDecimal above) {
        return price.current().compareTo(price.prevClose().multiply(below)) < 0 || price.current().compareTo(price.prevClose().multiply(above)) > 0;
    }

    // 현재가 ÷ 전일 종가가 below 초과, above 미만
    private static boolean isInside(PriceSnapshot price, BigDecimal below, BigDecimal above) {
        return price.current().compareTo(price.prevClose().multiply(below)) > 0 && price.current().compareTo(price.prevClose().multiply(above)) < 0;
    }

    private static String priceRatio(PriceSnapshot price) {
        return price.current().divide(price.prevClose(), PRICE_RATIO_SCALE, RoundingMode.HALF_UP).toPlainString();
    }

    // 최근 분할이 있으면 기준표가 분할 뒤 값인지 본다. 어긋나거나 판정할 수 없으면 null — 신규 PRIVACY 주문만 막힌다
    // prevClose: 기준표 종목의 실제 전일 종가(현재가로 대체한 값이면 null)
    @Nullable PrivacyTradeBase screenPrivacyBase(@Nullable PrivacyTradeBase base, LocalDate tradeDate, @Nullable BigDecimal prevClose) {
        if (base == null || base.trades().isEmpty()) return base; // 주문이 없는 표로는 신규 주문이 생기지 않는다
        StrategyTicker ticker = base.trades().getFirst().ticker();
        try {
            StockSplit split = recentSplit(ticker, tradeDate).orElse(null);
            if (split == null) return base;
            String reason;
            if (split.ratio() == null) {
                reason = "분할 비율이 정해지지 않아 기준표가 분할 뒤 값인지 확인할 수 없습니다. 비율을 확정하세요";
            } else if (prevClose == null) {
                reason = "전일 종가가 없어 기준표가 분할 뒤 값인지 확인할 수 없습니다";
            } else if (PrivacySplitBasisCheck.matches(base, lastBaseBefore(split), prevClose, split.ratio())) {
                return base;
            } else {
                reason = "기준표가 분할 전 값일 수 있습니다. 맞는 표일 수도 있으니 주문 가격·평단·보유를 확인하고, 분할 전 값일 때만 고치세요";
            }
            log.warn("[주식분할] {} PRIVACY 기준표 차단 — 거래일 {}: {}", ticker, tradeDate, reason);
            alertAdmin("[PRIVACY 기준표 분할 확인] 거래일 " + tradeDate + " " + ticker + " 분할일 " + split.exDate() + " — " + reason + ". 신규 PRIVACY 주문을 만들지 않습니다");
        } catch (RuntimeException e) {
            alertFailure(ticker + " PRIVACY 기준표 검사 실패", tradeDate, e);
        }
        return null;
    }

    // 분할 첫 거래일 전 BASE_LOOKBACK_DAYS일 안의 마지막 기준표 — 없으면 null
    private @Nullable PrivacyTradeBase lastBaseBefore(StockSplit split) {
        LocalDate firstTradeDate = times.firstTradeDate(split.exDate());
        return privacyTradePort.findTradesBetween(firstTradeDate.minusDays(BASE_LOOKBACK_DAYS), firstTradeDate.minusDays(1)).entrySet().stream()
                .max(Map.Entry.comparingByKey()).map(Map.Entry::getValue).orElse(null);
    }

    // 판정과 보정만 하고 제외하지 않는다. 실패는 알리고 넘어간다
    // 시세는 언제나 지금 세션 기준이라 날짜를 받지 않는다 — 지난 거래일로 판정하면 그 뒤의 등록된 분할이 안 보여, 조정이 끝난 시세를 새 분할로 잘못 등록한다
    // HTTP가 있어 트랜잭션 밖에서 돈다 — 커밋 직후(afterCommit)에 불려도 새로 감지한 분할이 끝난 트랜잭션에 묻혀 사라지지 않는다
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    void refreshPrices(Collection<StrategyTicker> tickers) {
        if (tickers.isEmpty()) return;
        try {
            LocalDate tradeDate = currentTradeDate();
            Set<StrategyTicker> distinct = EnumSet.copyOf(tickers);
            Probes probes = probe(distinct, tradeDate);
            judgePrices(distinct, probes, loadKnown(distinct), tradeDate);
        } catch (RuntimeException e) {
            alertFailure("시세 보정 실패 " + tickers, LocalDate.ofInstant(clock.instant(), TimeZones.KST), e);
        }
    }

    // 보정은 메모리에만 있어 재시작하면 사라진다 — 최근 분할 종목만 다시 판정한다
    public void restoreOnStartup() {
        try {
            LocalDate session = calendar.usSessionDateOf(currentTradeDate());
            LocalDate lookbackStart = times.lookbackStart(session);
            Set<StrategyTicker> tickers = splitStore.findByTickersSince(List.of(StrategyTicker.values()), lookbackStart).stream()
                    .filter(split -> isRecent(split, lookbackStart, session)).map(StockSplit::ticker).collect(Collectors.toSet());
            refreshPrices(tickers);
        } catch (RuntimeException e) {
            alertFailure("기동 시 시세 보정 복구 실패", LocalDate.ofInstant(clock.instant(), TimeZones.KST), e);
        }
    }

    // 진행 중이거나 다음에 열릴 세션의 KST 거래일
    private LocalDate currentTradeDate() {
        return SessionTradeDates.firstOpenOnOrAfter(SessionTradeDates.nextTradeDate(ZonedDateTime.now(clock), calendar), calendar)
                .orElseThrow(() -> new IllegalStateException("다음 거래일을 찾지 못했습니다."));
    }

    // tradeDate의 체결은 분할 전 기준인데 원장은 이미 그 뒤의 분할로 환산된 전략. 실패는 그대로 던진다
    Set<UUID> convertedAfter(Collection<UUID> strategyIds, LocalDate tradeDate) {
        return splitStore.findStrategyIdsAppliedAfter(strategyIds, calendar.usSessionDateOf(tradeDate));
    }

    // 분할 반영을 기다리는 전략(ticker 종목만) — 발효한 분할의 대기 기록을 먼저 만든다. 실패는 그대로 던진다(호출부가 막도록)
    Set<UUID> pendingIds(StrategyTicker ticker, Collection<UUID> strategyIds) {
        if (strategyIds.isEmpty()) return Set.of();
        LocalDate today = LocalDate.ofInstant(clock.instant(), TimeZones.KST);
        ensurePendingInForce(splitStore.findByTickersSince(List.of(ticker), LocalDate.EPOCH), today);
        return splitStore.findPendingStrategyIds(strategyIds);
    }

    // tradeDate의 체결은 분할 뒤 기준인데 원장은 아직 분할 전인 전략(ticker 종목만) — 분할일보다 앞선 거래일이면 대기 중이어도 들지 않는다
    // 실패는 그대로 던진다(호출부가 막도록)
    Set<UUID> pendingAsOf(StrategyTicker ticker, Collection<UUID> strategyIds, LocalDate tradeDate) {
        ensurePendingInForce(splitStore.findByTickersSince(List.of(ticker), LocalDate.EPOCH), tradeDate);
        return splitStore.findPendingStrategyIds(strategyIds, calendar.usSessionDateOf(tradeDate));
    }

    // ── 원장 편집 ── 사이클을 잠그는 경로는 잠근 뒤에 부른다(환산과 한 줄로 선다). DB와 캘린더만 읽는다. 확인하지 못하면 예외가 그대로 나가 편집을 거절한다

    // 반영을 기다리면 원장이 분할 전 기준이라 거절 — 재개, VR 재설정
    void requireNoPending(Strategy strategy) {
        rejectPending(pendingIds(strategy.ticker(), List.of(strategy.id())));
    }

    // 투자금 추가·인출, 시드 수정 — 환산한 뒤에도 분할일 체결이 정산될 때까지 거절
    void requireLedgerEditable(Strategy strategy) {
        requireNoPending(strategy);
        requireRegistrable(strategy.ticker());
    }

    // 검증 요청용 — 읽기 전용이라 대기 기록을 만들지 않고 있는 것만 본다(실제 요청이 다시 검사한다)
    void validateNoPending(Strategy strategy) {
        rejectPending(splitStore.findPendingStrategyIds(List.of(strategy.id())));
    }

    void validateLedgerEditable(Strategy strategy) {
        validateNoPending(strategy);
        requireRegistrable(strategy.ticker());
    }

    // 발효부터 분할일 마감까지는 입력한 수량·단가가 분할 전인지 뒤인지 알 수 없어 거절
    void requireRegistrable(StrategyTicker ticker) {
        Instant now = clock.instant();
        // 분할일이 뉴욕 날짜로 오늘보다 앞이면 이미 마감했다
        boolean unsettled = splitStore.findByTickersSince(List.of(ticker), LocalDate.ofInstant(now, TimeZones.NY)).stream()
                .filter(split -> split.status() != StockSplitStatus.DISMISSED)
                .anyMatch(split -> times.isEffective(split.exDate(), now) && now.isBefore(times.settledAt(split.exDate())));
        if (unsettled) throw new IllegalStateException(UNSETTLED_MESSAGE);
    }

    // 수동 체결 보정 — 체결과 원장이 같은 분할 기준이어야 한다. 대기 중이면 분할 첫 거래일 전만, 환산했으면 그날부터만 받는다
    void requireSameSplitBasis(Strategy strategy, Collection<LocalDate> tradeDates) {
        List<UUID> ids = List.of(strategy.id());
        if (!pendingAsOf(strategy.ticker(), ids, Collections.max(tradeDates)).isEmpty()) {
            throw new IllegalStateException("주식분할을 반영하기 전이라 분할일 이후 거래일의 체결은 보정할 수 없습니다.");
        }
        if (!convertedAfter(ids, Collections.min(tradeDates)).isEmpty()) {
            throw new IllegalStateException("주식분할을 이미 반영해 분할일 전 거래일의 체결은 보정할 수 없습니다.");
        }
    }

    private static void rejectPending(Set<UUID> pending) {
        if (!pending.isEmpty()) throw new IllegalStateException("주식분할 반영이 끝나지 않아 처리할 수 없습니다.");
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
                        registerDetected(ticker, unknown.exDate(), StockSplitSource.PRICE_CHECK,
                                "원주가÷조정가 " + unknown.observedRatio().toPlainString(), tradeDate);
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
                    + " — 최근 분할 종목 " + unread.stream().filter(blocked::contains).toList() + "만 막고 나머지는 현재가 검사로 넘깁니다");
        }
        return blocked;
    }

    // 분할로 등록하고 대기 기록을 만든다. 비율은 관측값에 센트 반올림이나 장중 등락이 섞여 미정으로 두고 관리자가 확정한다
    private void registerDetected(StrategyTicker ticker, LocalDate exDate, StockSplitSource source, String observed, LocalDate tradeDate) {
        boolean created = splitStore.insertIfAbsent(new StockSplit(null, ticker, exDate, null, source, null, StockSplitStatus.DETECTED));
        // 이미 있던 행(동시 배치·등록·해제)일 수 있어 저장된 값을 다시 읽는다
        StockSplit stored = splitStore.findByTickersSince(List.of(ticker), exDate).stream()
                .filter(split -> split.exDate().equals(exDate)).findFirst()
                .orElseThrow(() -> new IllegalStateException("등록한 주식분할을 다시 읽지 못했습니다."));
        String detail = "거래일 " + tradeDate + " " + ticker + " 분할일 " + exDate + ", 관측 비율(" + observed + ")";
        if (stored.status() == StockSplitStatus.DISMISSED) {
            // 해제 기록은 그대로 두고 배치마다 막는다
            alertAdmin("[주식분할 비율 확인] " + detail + " — 해제한 분할이 있는데 시세가 분할처럼 움직여 이 종목의 주문을 막습니다. 실제 분할이면 날짜와 비율을 다시 확정하고 전략별 반영까지 마쳐야 주문이 나갑니다");
            return;
        }
        ensurePending(stored);
        // 현재가만 보고 감지한 것은 급등락일 수 있다
        String realMove = source == StockSplitSource.BROKER_PRICE && stored.ratio() == null ? ". 실제 가격 변동이면 이 분할을 해제하세요" : "";
        alertAdmin("[주식분할 감지] " + detail + (created
                ? " — 등록된 분할로 설명되지 않아 이 종목의 주문을 막습니다. 날짜와 비율을 확인하세요"
                : " — 이미 등록된 분할과 시세의 기준이 달라 이 종목의 주문을 막습니다. 등록한 분할일·비율과 시세를 확인하세요") + realMove);
    }

    private void clearOverride(StrategyTicker ticker) {
        overridden.remove(ticker);
        marketData.overrideUnadjusted(ticker, null, null);
    }

    // 발효한 분할마다 대기 기록을 만든다 — 직전 세션이 마감했거나 분할일 이후 거래일이면 발효다
    private void ensurePendingInForce(List<StockSplit> splits, LocalDate tradeDate) {
        splits.stream()
                .filter(split -> split.status() != StockSplitStatus.DISMISSED)
                .filter(split -> !tradeDate.isBefore(times.firstTradeDate(split.exDate())) || times.isEffective(split.exDate(), clock.instant()))
                .forEach(this::ensurePending);
    }

    // 대상은 분할일 뉴욕 0시 전에 만든 전략이다
    void ensurePending(StockSplit split) {
        splitStore.ensurePending(split, createdBefore(split));
    }

    // 아직 반영하지 않은 대상 전략 수
    int countUnapplied(StockSplit split) {
        return splitStore.countUnapplied(split, createdBefore(split));
    }

    private static Instant createdBefore(StockSplit split) {
        return split.exDate().atStartOfDay(TimeZones.NY).toInstant();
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
