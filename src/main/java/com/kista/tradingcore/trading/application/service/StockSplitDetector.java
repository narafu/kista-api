package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.Quantities;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.persistence.UuidV7;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.CorporateSplit;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.trading.adapter.out.persistence.StockSplitStore;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.domain.model.SplitApplicationStatus;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import com.kista.tradingcore.trading.domain.model.StockSplit;
import com.kista.tradingcore.trading.domain.model.StockSplitSource;
import com.kista.tradingcore.trading.domain.model.StockSplitStatus;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;

// 분할 공시를 읽어 등록·갱신하고 관리자에게 알린다. 증권사가 분할 수량을 언제 반영하는지 보는 로그도 여기서 부른다
// 시세·증권사 조회는 트랜잭션 밖에서 하고, 쓰기는 분할 한 건마다 짧은 트랜잭션이다
@Slf4j
@Component
@RequiredArgsConstructor
public class StockSplitDetector {

    private static final Set<StrategyTicker> TICKERS = Set.of(StrategyTicker.values());
    private static final int LOOKBACK_DAYS = 10;          // 늦게 올라온 공시를 받는 범위
    private static final int LOOKAHEAD_DAYS = 60;         // 예정 공시를 받는 범위
    private static final int QUERY_MARGIN_DAYS = 7;       // 공급자가 분할일이 아닌 처리일로 거를 수 있어 넓게 묻고 분할일로 다시 거른다
    private static final LocalTime MORNING_END = LocalTime.NOON;         // 이 전이면 09:30 실행
    private static final LocalTime EVENING_START = LocalTime.of(18, 0);  // 이 뒤면 19:30 실행
    private static final int OBSERVED_TRADE_DATES = 5;    // 보유수량을 관찰하는 거래일 수
    private static final int OBSERVED_LOOKBACK_DAYS = 14; // 그 거래일 수가 연휴에도 드는 달력일 범위
    private static final int NEAR_CALENDAR_DAYS = 14;     // 10개 세션에 해당하는 달력일 수
    private static final int SOON_DAYS = 2;               // 저장하지 않는 알림도 실행마다 보내는 분할일 범위(앞으로)
    private static final int JUST_PASSED_DAYS = 4;        // 같은 범위(지난 날) — 금요일 분할을 월요일에 처음 봐도 그날 밤 개장 전에 알린다

    private final StockSplitStore splitStore;
    private final MarketDataClient marketData;            // 분할 공시
    private final MarketCalendarPort calendar;
    private final SplitTimes times;
    private final SplitGuard splitGuard;                  // 대기 기록과 시세 판정
    private final StockSplitService stockSplitService;    // 증권사 보유수량 관찰 로그
    private final TransactionOperations transactionOperations;
    private final ApplicationEventPublisher eventPublisher; // 관리자 알림
    private final Clock clock;

    // 조회한 공시와 조회에 성공한 종목
    private record Announcements(List<CorporateSplit> splits, Set<StrategyTicker> loaded) {}

    // 공시 한 건을 맞춘 결과. 바꾼 것도 알릴 것도 없으면 결과 자체가 null이다
    private sealed interface Outcome {}

    // 새로 저장했거나(before = null) 고쳤다
    private record Stored(@Nullable StockSplit before, StockSplit after) implements Outcome {}

    // 저장하지 않고 알리기만 한다. 다음 실행도 같은 결과라 urgent가 아니면 09:30에만 알린다
    private record Conflict(String message, boolean urgent) implements Outcome {}

    // today: KST 날짜. 09:30·14:30·19:30 실행의 차이는 현재 시각으로 가른다
    public void detect(LocalDate today) {
        LocalTime now = LocalTime.now(clock.withZone(TimeZones.KST));
        boolean morning = now.isBefore(MORNING_END);
        boolean evening = !now.isBefore(EVENING_START);

        Announcements announcements = load(today);
        Set<StrategyTicker> changed = EnumSet.noneOf(StrategyTicker.class);
        for (CorporateSplit announced : announcements.splits()) {
            isolated(announced.ticker() + " 분할일 " + announced.exDate() + " 공시 처리 실패", () -> {
                switch (reconcile(announced, announcements.splits(), today)) {
                    case null -> {}
                    case Stored stored -> {
                        changed.add(announced.ticker());
                        alertStored(stored);
                    }
                    case Conflict conflict -> {
                        log.warn("[주식분할] {}", conflict.message());
                        if (morning || conflict.urgent()) alertAdmin(conflict.message());
                    }
                }
            });
        }
        List<StockSplit> active = new ArrayList<>(); // 해제하지 않은 최근·예정 분할
        for (StrategyTicker ticker : StrategyTicker.values()) {
            isolated(ticker + " 등록된 분할 조회 실패", () -> splitStore.findByTickersSince(List.of(ticker), today.minusDays(OBSERVED_LOOKBACK_DAYS)).stream()
                    .filter(split -> split.status() != StockSplitStatus.DISMISSED).forEach(active::add));
        }
        for (StockSplit split : active) {
            isolated(split.ticker() + " 반영 대기 기록 실패", () -> {
                if (times.isEffective(split.exDate(), clock.instant())) splitGuard.ensurePending(split);
            });
            // 하루 한 번만 알리려고 아침 실행에서만 본다
            if (morning && announcements.loaded().contains(split.ticker())) {
                isolated(split.ticker() + " 사라진 공시 확인 실패", () -> alertDisappeared(split, announcements.splits(), today));
            }
            if (evening) isolated(split.ticker() + " 반영 재알림 실패", () -> remind(split, today));
        }
        // 공시를 저장한 뒤에 시세를 판정한다 — 공시로 설명되는 비율을 새 분할로 등록하지 않게. 실패는 그 안에서 알린다
        splitGuard.refreshPrices(evening ? TICKERS : changed);
        // 증권사가 분할 수량을 언제 반영하는지 본다 — 19:30 값이 개장 전 상태다
        for (StockSplit split : active) {
            isolated(split.ticker() + " 보유수량 확인 실패", () -> {
                if (isObserved(split.exDate(), today)) stockSplitService.logBrokerHoldings(split);
            });
        }
    }

    // 한 단계의 실패가 다른 종목과 다음 단계를 막지 않게 한다
    private void isolated(String failureLabel, Runnable step) {
        try {
            step.run();
        } catch (RuntimeException e) {
            log.error("[주식분할] {}", failureLabel, e);
            alertAdmin("[주식분할 점검 오류] " + failureLabel + ": " + e.getMessage());
        }
    }

    // ── 공시 ──

    // 한 번에 묻고, 실패하면 종목마다 다시 물어 형식이 깨진 공시 하나가 다른 종목을 막지 않게 한다
    private Announcements load(LocalDate today) {
        LocalDate from = today.minusDays(LOOKBACK_DAYS + QUERY_MARGIN_DAYS);
        LocalDate to = today.plusDays(LOOKAHEAD_DAYS + QUERY_MARGIN_DAYS);
        try {
            return new Announcements(marketData.corporateSplits(TICKERS, from, to), TICKERS);
        } catch (RuntimeException e) {
            log.warn("[주식분할] 공시 일괄 조회 실패 — 종목별로 다시 조회합니다: {}", e.getMessage());
        }
        List<CorporateSplit> splits = new ArrayList<>();
        Set<StrategyTicker> loaded = EnumSet.noneOf(StrategyTicker.class);
        List<String> failures = new ArrayList<>();
        for (StrategyTicker ticker : StrategyTicker.values()) {
            try {
                splits.addAll(marketData.corporateSplits(List.of(ticker), from, to));
                loaded.add(ticker);
            } catch (RuntimeException e) {
                failures.add(ticker + "(" + e.getMessage() + ")");
            }
        }
        if (!failures.isEmpty()) {
            alertAdmin("[주식분할 공시 조회 실패] " + String.join(", ", failures) + " — 분할이 없다는 뜻이 아닙니다. 계속되면 예정된 분할을 직접 확인해 등록하세요");
        }
        return new Announcements(splits, loaded);
    }

    private @Nullable Outcome reconcile(CorporateSplit announced, List<CorporateSplit> response, LocalDate today) {
        StockSplit matched = findMatch(announced).orElse(null);
        // 잠근 뒤 다시 읽어 판정한다 — 관리자의 확정·해제·반영과 한 줄로 선다
        if (matched != null) {
            return transactionOperations.execute(_ -> splitStore.lockForUpdate(matched.id())
                    .map(stored -> update(stored, announced, response, today)).orElse(null));
        }
        LocalDate exDate = announced.exDate();
        if (exDate.isBefore(today.minusDays(LOOKBACK_DAYS)) || exDate.isAfter(today.plusDays(LOOKAHEAD_DAYS))) return null;
        String problem = sessionProblem(exDate);
        if (problem != null) {
            return new Conflict("[주식분할 공시 저장 불가] " + announced.ticker() + " 분할일 " + exDate + " — " + problem + " 실제 분할일을 확인해 직접 등록하세요", isSoon(exDate, today));
        }
        StockSplit created = new StockSplit(UuidV7.next(), announced.ticker(), exDate, ratioOf(announced),
                StockSplitSource.CORPORATE_ACTION, announced.externalId(), StockSplitStatus.DETECTED);
        // 그 사이 같은 날짜의 행이 생겼으면 다음 실행이 그 행과 맞춘다
        return splitStore.insertIfAbsent(created) ? new Stored(null, created) : null;
    }

    // stored: 잠그고 읽은 행, response: 이번 조회의 공시 전체
    private @Nullable Outcome update(StockSplit stored, CorporateSplit announced, List<CorporateSplit> response, LocalDate today) {
        SplitRatio ratio = ratioOf(announced);
        boolean same = hasValuesOf(stored, announced);
        boolean soon = isSoon(stored.exDate(), today) || isSoon(announced.exDate(), today);
        String mismatch = "등록 값은 " + describe(stored) + "인데 공시는 분할일 " + announced.exDate() + ", 비율 " + ratioText(ratio) + "입니다 — ";
        // 관리자가 해제했거나 정한 행은 어느 값도 고치지 않는다
        if (stored.status() == StockSplitStatus.DISMISSED) {
            // 둘 다 비율 미정이면 같은 분할인지 알 수 없다
            return same && ratio != null ? null : new Conflict("[해제한 분할과 다른 공시] " + mismatch + "해제한 분할이라 등록하지 않았습니다. 실제 분할이면 날짜와 비율을 확정하세요", soon);
        }
        if (stored.source() == StockSplitSource.ADMIN) {
            return same ? null : new Conflict("[관리자 분할과 다른 공시] " + mismatch + "관리자가 정한 값을 그대로 씁니다. 공시가 맞으면 날짜와 비율을 다시 확정하세요", soon);
        }
        boolean sameId = announced.externalId().equals(stored.externalId());
        // 등록 값의 근거인 공시가 응답에 그대로 있으면 다른 공시로 덮지 않는다 — 실행마다 값이 오가지 않게
        boolean backed = response.stream().anyMatch(other -> other.externalId().equals(stored.externalId()) && (!sameId || hasValuesOf(stored, other)));
        if (backed) {
            return same ? null : new Conflict("[주식분할 공시 충돌] " + mismatch + "서로 다른 공시가 함께 있어 고치지 않았습니다. 맞는 날짜와 비율을 확정하세요", soon);
        }
        if (splitStore.findApplications(stored.id()).stream().anyMatch(application -> application.status() == SplitApplicationStatus.APPLIED)) {
            return same ? null : new Conflict("[주식분할 공시 불일치] " + mismatch + "이미 반영한 전략이 있어 고치지 않았습니다. 증권사 보유수량과 원장을 확인하세요", soon);
        }
        StockSplit updated = new StockSplit(stored.id(), stored.ticker(), announced.exDate(), ratio,
                StockSplitSource.CORPORATE_ACTION, announced.externalId(), StockSplitStatus.DETECTED);
        if (same && stored.source() == StockSplitSource.CORPORATE_ACTION) {
            splitStore.save(updated); // 같은 분할의 공시 ID만 바뀌었다
            return null;
        }
        boolean moved = !stored.exDate().equals(announced.exDate());
        if (moved) {
            // 이미 발효해 막고 있는 분할을 미래로 옮기면 대기 기록이 사라져 환산하지 않은 원장으로 주문이 나간다
            if (times.isEffective(stored.exDate(), clock.instant()) && !times.isEffective(announced.exDate(), clock.instant())) {
                return new Conflict("[주식분할 날짜 확인 필요] " + mismatch + "이미 발효한 분할이라 옮기지 않고 주문을 계속 막습니다. 벌써 분할됐으면 등록된 날짜로, 아직이면 공시 날짜로 비율과 함께 확정하세요", true);
            }
            String problem = sessionProblem(announced.exDate());
            if (problem != null) return new Conflict("[주식분할 공시 저장 불가] " + mismatch + problem + " 실제 분할일을 확인해 확정하세요", soon);
            boolean duplicate = splitStore.findByTickersSince(List.of(stored.ticker()), announced.exDate()).stream()
                    .anyMatch(other -> !other.id().equals(stored.id()) && other.exDate().equals(announced.exDate()));
            if (duplicate) return new Conflict("[주식분할 공시 충돌] " + mismatch + "그 날짜에 다른 분할이 이미 있습니다. 그 분할을 확정하고 " + stored.exDate() + " 분할을 해제하세요", soon);
        }
        StockSplit saved = splitStore.save(updated);
        // 대상 전략은 분할일로 정해진다 — 옛 날짜의 대기 기록만 지우고 새 기록은 다른 트랜잭션에서 만든다
        if (moved) splitStore.deletePending(stored.id());
        return new Stored(stored, saved);
    }

    // 관리자가 정한 분할 → 공시 ID → 같은 분할일 → 가까운 가격 감지 → 가까운 해제 순. 같은 순위에서는 분할일이 가장 가까운 것
    private Optional<StockSplit> findMatch(CorporateSplit announced) {
        List<StockSplit> stored = splitStore.findByTickersSince(List.of(announced.ticker()), LocalDate.EPOCH).stream()
                .sorted(Comparator.comparingLong(split -> daysBetween(split.exDate(), announced.exDate()))).toList();
        Predicate<StockSplit> dismissed = split -> split.status() == StockSplitStatus.DISMISSED;
        Predicate<StockSplit> sameId = split -> announced.externalId().equals(split.externalId());
        Predicate<StockSplit> sameDate = split -> split.exDate().equals(announced.exDate());
        Predicate<StockSplit> near = split -> isNear(split.exDate(), announced.exDate());
        Predicate<StockSplit> byPrice = split -> split.source() == StockSplitSource.PRICE_CHECK || split.source() == StockSplitSource.BROKER_PRICE;
        Predicate<StockSplit> byAdmin = split -> split.source() == StockSplitSource.ADMIN;
        return Stream.of(dismissed.negate().and(byAdmin).and(sameId.or(near)), sameId, sameDate,
                        dismissed.negate().and(byPrice).and(near), dismissed.and(near))
                .flatMap(rule -> stored.stream().filter(rule).limit(1)).findFirst();
    }

    private static boolean hasValuesOf(StockSplit stored, CorporateSplit announced) {
        SplitRatio ratio = ratioOf(announced);
        boolean sameRatio = stored.ratio() == null || ratio == null ? stored.ratio() == ratio : stored.ratio().isSameAs(ratio);
        return stored.exDate().equals(announced.exDate()) && sameRatio;
    }

    // 10개 세션 안인지. 캘린더가 없는 해가 끼면 달력일로 어림한다 — 공시 등록을 막지 않는다
    private boolean isNear(LocalDate one, LocalDate other) {
        if (one.equals(other)) return true;
        try {
            return times.isNear(one, other);
        } catch (IllegalStateException e) {
            return daysBetween(one, other) <= NEAR_CALENDAR_DAYS;
        }
    }

    private static long daysBetween(LocalDate one, LocalDate other) {
        return Math.abs(ChronoUnit.DAYS.between(one, other));
    }

    // 나흘 전부터 이틀 뒤까지 — 다음 아침까지 미루지 않고 실행마다 알린다
    private static boolean isSoon(LocalDate exDate, LocalDate today) {
        return !exDate.isBefore(today.minusDays(JUST_PASSED_DAYS)) && !exDate.isAfter(today.plusDays(SOON_DAYS));
    }

    // 비율로 쓸 수 없는 공시(1:1, 소수 다섯째 자리 이하)는 비율 미정이다 — 관리자가 확정한다
    private static @Nullable SplitRatio ratioOf(CorporateSplit announced) {
        try {
            return new SplitRatio(Quantities.normalize(announced.oldRate()), Quantities.normalize(announced.newRate()));
        } catch (IllegalArgumentException e) {
            log.warn("[주식분할] {} 공시 비율 {}:{} 사용 불가: {}", announced.ticker(), announced.oldRate(), announced.newRate(), e.getMessage());
            return null;
        }
    }

    // 휴장일을 분할일로 저장하면 그 종목의 배치 검사가 전부 막힌다. 아직 적재되지 않은 해는 확인할 수 없어 그대로 받는다
    private @Nullable String sessionProblem(LocalDate exDate) {
        if (calendar.isCalendarMissing(calendar.kstTradeDateOf(exDate))) return null;
        try {
            times.settledAt(exDate);
            times.effectiveAt(exDate);
            return null;
        } catch (IllegalStateException e) {
            return e.getMessage();
        }
    }

    // ── 알림 ──

    private void alertStored(Stored stored) {
        StockSplit after = stored.after();
        alertAdmin((stored.before() == null ? "[주식분할 공시] " : "[주식분할 공시 변경] " + describe(stored.before()) + " → ") + describe(after)
                + ", 대상 전략 " + targetCount(after) + "개 — " + nextStep(after) + twinNotice(after));
    }

    private static String nextStep(StockSplit split) {
        return split.ratio() == null
                ? "공시 비율을 쓸 수 없습니다. 날짜와 비율을 확정하세요"
                : "분할일 직전 거래일의 장 마감 뒤부터 분할일 개장 전까지 전략별로 반영하세요. 반영 전에는 주문을 내지 않습니다";
    }

    // 가까운 날짜에 다른 분할이 있으면 둘 다 반영할 수 없다 — 확인하지 못해도 알림은 보낸다
    private String twinNotice(StockSplit split) {
        try {
            return splitStore.findByTickersSince(List.of(split.ticker()), LocalDate.EPOCH).stream()
                    .filter(other -> !other.id().equals(split.id()) && other.status() != StockSplitStatus.DISMISSED && isNear(other.exDate(), split.exDate()))
                    .findFirst().map(other -> ". 가까운 날짜(" + other.exDate() + ")의 분할이 하나 더 있으니 잘못된 쪽을 먼저 해제하세요").orElse("");
        } catch (RuntimeException e) {
            log.warn("[주식분할] {} 가까운 분할 확인 실패: {}", split.ticker(), e.getMessage());
            return "";
        }
    }

    private String targetCount(StockSplit split) {
        try {
            return String.valueOf(splitGuard.countUnapplied(split));
        } catch (RuntimeException e) {
            log.warn("[주식분할] {} 대상 전략 수 조회 실패: {}", split.ticker(), e.getMessage());
            return "?"; // 새 공시 알림은 다시 나가지 않으므로 수를 몰라도 보낸다
        }
    }

    // 앞으로의 분할이 공시에서 사라졌으면 알리기만 한다 — ID가 바뀌었어도 같은 날짜의 공시가 있으면 사라진 것이 아니다
    private void alertDisappeared(StockSplit split, List<CorporateSplit> announced, LocalDate today) {
        if (split.source() != StockSplitSource.CORPORATE_ACTION || split.exDate().isBefore(today) || split.exDate().isAfter(today.plusDays(LOOKAHEAD_DAYS))) return;
        boolean present = announced.stream().anyMatch(a -> a.externalId().equals(split.externalId())
                || a.ticker() == split.ticker() && a.exDate().equals(split.exDate()));
        if (!present) alertAdmin("[주식분할 공시 사라짐] " + describe(split) + " — 등록은 그대로 두었습니다. 취소된 분할이면 해제하세요");
    }

    // 분할일(미국 날짜)과 KST 날짜를 그대로 비교한다 — 19:30 KST는 같은 날짜의 미국 장이 열리기 전이다
    private void remind(StockSplit split, LocalDate today) {
        if (!split.exDate().equals(today) && !split.exDate().equals(today.plusDays(1))) return;
        String day = split.exDate().equals(today) ? "오늘" : "내일";
        if (split.ratio() == null) {
            alertAdmin("[주식분할 비율 미정] " + day + " 밤 " + describe(split) + ", 대상 전략 " + targetCount(split) + "개 — 날짜와 비율을 확정해야 반영할 수 있습니다");
            return;
        }
        int unapplied = splitGuard.countUnapplied(split);
        if (unapplied > 0) {
            alertAdmin("[주식분할 반영 대기] " + day + " 밤 " + describe(split) + ", 반영하지 않은 전략 " + unapplied + "개 — " + nextStep(split));
        }
    }

    private static String describe(StockSplit split) {
        return split.ticker() + " 분할일 " + split.exDate() + ", 비율 " + ratioText(split.ratio());
    }

    private static String ratioText(@Nullable SplitRatio ratio) {
        if (ratio == null) return "미정";
        return ratio.from().toPlainString() + ":" + ratio.to().toPlainString() + (ratio.isReverse() ? "(병합)" : "");
    }

    // 알림 실패가 나머지 점검을 막지 않게 삼킨다
    private void alertAdmin(String message) {
        try {
            eventPublisher.publishEvent(new TradingErrorEvent(message));
        } catch (RuntimeException e) {
            log.warn("[주식분할] 관리자 알림 실패: {}", e.getMessage());
        }
    }

    // 분할일부터 5번째 KST 거래일까지 — 분할일 당일은 첫 거래일(다음 날) 전이지만 개장 전 상태를 보려고 넣고, 그 뒤 휴장일은 뺀다
    private boolean isObserved(LocalDate exDate, LocalDate today) {
        if (today.equals(exDate)) return true;
        LocalDate first = times.firstTradeDate(exDate);
        return !today.isBefore(first) && calendar.isMarketOpen(today)
                && first.datesUntil(today.plusDays(1)).filter(calendar::isMarketOpen).count() <= OBSERVED_TRADE_DATES;
    }
}
