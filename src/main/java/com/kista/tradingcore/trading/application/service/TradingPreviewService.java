package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.calendar.application.service.SessionTradeDates;
import com.kista.tradingcore.broker.application.service.BrokerCallGuard;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.broker.application.port.output.MarginPort;
import com.kista.tradingcore.broker.application.port.output.SellableQuantityPort;
import com.kista.tradingcore.broker.domain.model.SellableQuantity;
import com.kista.tradingcore.trading.adapter.out.persistence.StockSplitStore;
import com.kista.tradingcore.trading.domain.model.AccountCashCheckPreview;
import com.kista.tradingcore.trading.domain.model.AccountHoldingsCheckPreview;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.domain.model.LedgerCheckPreview;
import com.kista.tradingcore.trading.domain.model.NextOrdersPreview;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.matching.domain.strategy.InfiniteStrategy;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.service.support.OwnedStrategy;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import com.kista.shared.kernel.StrategyTicker;

@Slf4j
@Service
@RequiredArgsConstructor
public class TradingPreviewService {

    private final AccountPort accountPort;
    private final StrategyStore strategyStore;
    private final StrategyCycleStore strategyCycleStore;
    private final OrderStore orderStore;
    private final CyclePositionStore cyclePositionStore; // 원장 잔여 계산용 최신 포지션 일괄 조회
    private final StockSplitStore splitStore; // 분할 반영 대기 전략 조회(읽기 전용)
    private final StrategyOrderPlanBuilder planBuilder;
    private final CycleOrderStrategies cycleOrderStrategies; // 기존 주문과 구성이 다른지 판정 — 배치와 같은 기준
    private final StrategyLedgerBudget ledgerBudget; // 배치와 같은 전략 원장 상한 판정
    private final TradingPriceFetcher priceFetcher; // 배치 미리보기 전일종가 일괄 조회(공용 시세)
    private final MarginPort marginPort; // 계좌 실제 주문가능 USD 조회 — 경고 전용, 매매 판정에는 쓰지 않는다
    private final SellableQuantityPort sellableQuantityPort; // 종목 실제 판매 가능 수량 조회 — 경고 전용, 매매 판정에는 쓰지 않는다
    private final MarketCalendarPort marketCalendarPort; // 휴장 거래일 판정·다음 개장일 탐색
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // execute()와 동일한 잔고 출처(CyclePosition) 및 전략 분기로 미리보기
    // 다음 거래일이 휴장이면 그다음 개장일 기준으로 계산 — DB 저장 없음
    // 내부적으로 previewBatch()에 위임한다 — 단건과 배치를 별도 코드 경로로 유지할 이유가 없다.
    @Transactional(readOnly = true)
    public NextOrdersPreview preview(UUID strategyId, UUID requesterId) {
        OwnedStrategy owned = OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId);
        Strategy strategy = owned.strategy();
        Account account = owned.account();
        // 계산 실패로 생략된 전략은 404(사이클 없음)로 오인되지 않도록 원래 예외를 그대로 전파
        Map<UUID, RuntimeException> failures = new HashMap<>();
        NextOrdersPreview preview = previewBatch(strategy.accountId(), requesterId, failures).get(strategyId);
        if (preview != null) return preview;
        if (failures.containsKey(strategyId)) throw failures.get(strategyId);
        throw new NoSuchElementException("활성 사이클 없음: strategyId=" + strategyId);
    }

    // 계좌 내 전략 전체를 한 번의 트랜잭션·요청으로 미리보기 — 목록 화면에서 전략 N개를 개별 호출하던 것을 1회로 축소
    // 사이클 없는 전략은 결과 맵에서 생략(단건 preview는 404지만 배치는 부분 실패를 허용) — 계좌 내 전략 수는 소규모라 O(N) 순회로 충분
    //
    // cycle·당일 주문·매매 계획(planBuilder.build)을 전략별로 1회만 미리 계산해 재사용한다.
    @Transactional(readOnly = true)
    public Map<UUID, NextOrdersPreview> previewBatch(UUID accountId, UUID requesterId) {
        return previewBatch(accountId, requesterId, new HashMap<>());
    }

    // 개장 전 부족 경고(PreOpenShortageWarningService)용 — 요청자 없이 계좌 소유자 기준으로 같은 일괄 미리보기를 돌리고,
    // 알림 수신자·표기용 계좌 투영을 함께 돌려준다(Account 애그리게이트는 이 클래스 밖으로 나가지 않는다)
    // 스케줄러가 전 계좌를 돌며 증권사 호출(증거금·매도 가능 수량)을 하므로 트랜잭션으로 묶지 않는다 — 커넥션을 호출 내내 잡지 않게
    OwnerPreviews previewBatchForOwner(UUID accountId) {
        TradingAccount account = TradingAccount.from(accountPort.findByIdOrThrow(accountId));
        return new OwnerPreviews(account, previewBatch(account.id(), account.userId(), new HashMap<>()));
    }

    record OwnerPreviews(TradingAccount account, Map<UUID, NextOrdersPreview> previews) {}

    // failures: 재시도까지 실패해 결과에서 생략된 전략의 예외 — 단건 preview가 원인을 그대로 응답하도록 수집
    private Map<UUID, NextOrdersPreview> previewBatch(UUID accountId, UUID requesterId, Map<UUID, RuntimeException> failures) {
        // 소유권 검증은 Account 애그리게이트로 끝내고, 이후 프리뷰 경로는 투영(TradingAccount)만 사용
        Account ownedAccount = accountPort.requireOwnedAccount(accountId, requesterId);
        TradingAccount account = TradingAccount.from(ownedAccount);
        // 다음 거래일은 그 거래일 실제 마감 30분 전 경계(SessionTradeDates) — 단순 KST 날짜를 쓰면 PRIVACY findTodayTrade() 날짜가 1일 어긋난다
        LocalDate sessionDate = SessionTradeDates.nextTradeDate(ZonedDateTime.now(clock), marketCalendarPort);
        // 휴장이면 그다음 개장일 기준으로 계산한다 — 휴장 사이엔 세션이 없어 종가·원장이 그대로라 그 개장일 계획과 같다
        Optional<LocalDate> openDate = SessionTradeDates.firstOpenOnOrAfter(sessionDate, marketCalendarPort);
        boolean marketClosedToday = openDate.filter(sessionDate::equals).isEmpty();
        // 탐색 범위 안에 개장일이 없으면(연도 캘린더 미적재) 계획 계산·브로커 호출 없이 전 전략을 MARKET_CLOSED로 skip
        boolean noOpenDate = openDate.isEmpty();
        LocalDate today = openDate.orElse(sessionDate); // 이하 미리보기 기준 거래일 — 당일 주문·PLANNED 합계·계획 계산 모두 이 날짜
        List<Strategy> strategies = strategyStore.findByAccountId(accountId).stream().filter(s -> !s.isArchived()).toList(); // 보관 전략은 미리보기 제외

        // 전략 목록의 현재 사이클을 1회 배치 조회 (전략마다 개별 조회하던 것을 축소)
        List<UUID> strategyIds = strategies.stream().map(Strategy::id).toList();
        Map<UUID, StrategyCycle> latestCycles = strategyCycleStore.findLatestByStrategyIds(strategyIds);
        Map<UUID, StrategyCycle> cyclesByStrategyId = new LinkedHashMap<>();
        for (Strategy strategy : strategies) {
            StrategyCycle cycle = latestCycles.get(strategy.id());
            if (cycle != null) cyclesByStrategyId.put(strategy.id(), cycle);
        }

        // 사이클들의 오늘 PLANNED/PLACED 주문을 1회 배치 조회 (사이클마다 개별 조회하던 것을 축소)
        List<UUID> cycleIds = cyclesByStrategyId.values().stream().map(StrategyCycle::id).toList();
        Map<UUID, List<Order>> ordersByCycleId = orderStore.findPlannedOrPlacedByCycleIdsAndDate(cycleIds, today);
        // 원장 잔여 계산용 최신 포지션도 1회 배치 조회 (전략마다 findLatestOne 하던 것을 축소)
        Map<UUID, CyclePosition> latestPositions = cyclePositionStore.findLatestByCycleIds(cycleIds);
        // 분할 반영 대기 전략도 1회 배치 조회 — 읽기만 한다(PENDING 생성은 배치·원장 편집 경로 몫)
        Set<UUID> splitPendingIds = splitStore.findPendingStrategyIds(strategyIds);
        Map<UUID, List<Order>> todayOrdersByStrategyId = new LinkedHashMap<>();
        cyclesByStrategyId.forEach((strategyId, cycle) -> todayOrdersByStrategyId.put(strategyId,
                ordersByCycleId.getOrDefault(cycle.id(), List.of())));

        // 계좌 내 종목별 전일종가를 공용 시세에서 1회 일괄 조회 — 전략마다 개별 시세 왕복을 생략
        List<StrategyTicker> tickers = strategies.stream()
                .filter(s -> cyclesByStrategyId.containsKey(s.id()) && !noOpenDate)
                .map(Strategy::ticker)
                .distinct()
                .toList();
        Map<StrategyTicker, BigDecimal> prevCloseCache = tickers.isEmpty() ? Map.of() : priceFetcher.fetchPrevCloses(tickers);

        // 계좌 내 당일 PLANNED BUY 합계 — accountId+today로만 결정되는 값(전략 무관)이라 1회만 조회해 재사용
        BigDecimal totalAccountPlannedBuy = orderStore.sumPlannedBuyByAccountAndDate(accountId, today);

        Map<UUID, StrategyOrderPlanBuilder.PlanResult> planResultsByStrategyId = new LinkedHashMap<>();
        for (Strategy strategy : strategies) {
            StrategyCycle cycle = cyclesByStrategyId.get(strategy.id());
            if (cycle == null) continue;
            if (cycle.isEnded()) {
                // findLatestByStrategyId는 종료 여부 무관 최신 1건 — 청산 후 재등록 실패로 종료된 사이클이
                // "현재 사이클"로 남아있으면 여기서 걸러야 다음 주문이 잘못 계산되지 않는다.
                // startDate==endDate==오늘(당일 등록·당일 청산)인 경우와 겹칠 수 있어 시작예정일 체크보다 먼저 판정한다
                planResultsByStrategyId.put(strategy.id(),
                        new StrategyOrderPlanBuilder.PlanResult(null, NextOrdersPreview.SkipReason.CYCLE_ENDED));
                continue;
            }
            if (!cycle.hasStartedBy(today)) {
                // skip 결과를 캐시에 명시적으로 채워둔다 — 비워두면 아래 최종 루프가 캐시 미스로 오인해 재계산한다
                planResultsByStrategyId.put(strategy.id(),
                        new StrategyOrderPlanBuilder.PlanResult(null, NextOrdersPreview.SkipReason.SCHEDULED_START_NOT_REACHED));
                continue;
            }
            if (noOpenDate) {
                // 종료·시작예정일 미도래 판정 뒤, 계산 skip(NO_PRIVACY_BASE 등)보다 앞에서 걸러 plan 계산 자체를 생략한다
                planResultsByStrategyId.put(strategy.id(),
                        new StrategyOrderPlanBuilder.PlanResult(null, NextOrdersPreview.SkipReason.MARKET_CLOSED));
                continue;
            }
            if (splitPendingIds.contains(strategy.id())) {
                // 원장이 분할 전 수량·평단이라 계획을 계산하지 않는다
                planResultsByStrategyId.put(strategy.id(),
                        new StrategyOrderPlanBuilder.PlanResult(null, NextOrdersPreview.SkipReason.SPLIT_PENDING));
                continue;
            }
            try {
                planResultsByStrategyId.put(strategy.id(),
                        planBuilder.build(strategy, account, cycle, today, prevCloseCache));
            } catch (RuntimeException e) {
                // 아래 최종 루프가 캐시 누락을 감지해 동일 계산을 재시도하며, 그때 실패하면 그대로 전파된다
                log.warn("[strategyId={}] 배치 미리보기 사전 계산 실패, 재시도 예정: error={}",
                        strategy.id(), e.getMessage());
            }
        }

        Map<UUID, NextOrdersPreview> previews = new LinkedHashMap<>();
        Map<UUID, BigDecimal> freshBuyByStrategyId = new HashMap<>(); // 전략별 원장 반영 후 신규 BUY 금액 — skip 전략은 없음(0), ACTIVE 전략만 담는다(PAUSED는 경고 합산 제외)
        Map<UUID, Integer> freshSellByStrategyId = new HashMap<>(); // 전략별 신규(미저장) SELL 수량 — skip 전략은 없음(0), ACTIVE 전략만 담는다(PAUSED는 경고 합산 제외)
        Map<UUID, BigDecimal> freshCorrectionByStrategyId = new HashMap<>(); // 전략별 신규 BUY 중 INFINITE 보정 주문 금액 — 없으면 없음(0), ACTIVE 전략만 담는다(PAUSED는 경고 합산 제외)
        for (Strategy strategy : strategies) {
            StrategyCycle cycle = cyclesByStrategyId.get(strategy.id());
            if (cycle == null) continue;
            StrategyOrderPlanBuilder.PlanResult planResult = planResultsByStrategyId.get(strategy.id());
            if (planResult == null) {
                // 사전계산 단계에서 이 전략의 build()가 실패해 캐시에 없는 경우 — 즉시 재시도.
                // 재시도도 실패하면 이 전략만 결과 맵에서 생략한다 — 위 "사이클 없는 전략은 결과 맵에서
                // 생략" 처리와 동일한 부분 실패 허용 정책이다. 한 전략의 지속적 계산 실패가 preview(단건)
                // 호출 시 계좌 내 다른(건강한) 전략까지 실패시키는 회귀를 막는다.
                try {
                    planResult = planBuilder.build(strategy, account, cycle, today, prevCloseCache);
                } catch (RuntimeException e) {
                    log.warn("[strategyId={}] 배치 미리보기 재시도도 실패 — 이 전략만 생략: error={}", strategy.id(), e.getMessage());
                    failures.put(strategy.id(), e);
                    continue;
                }
            }
            previews.put(strategy.id(), buildPreview(strategy, cycle, today,
                    todayOrdersByStrategyId.get(strategy.id()), latestPositions.get(cycle.id()), planResult, totalAccountPlannedBuy, freshBuyByStrategyId, freshSellByStrategyId, freshCorrectionByStrategyId,
                    marketClosedToday));
        }
        // 개장일 미발견 skip은 필요 주문이 없으므로 브로커 경고 조회·첨부를 생략한다
        if (noOpenDate) return previews;
        attachAccountCashCheck(previews, account, totalAccountPlannedBuy, freshBuyByStrategyId, freshCorrectionByStrategyId);
        return attachAccountHoldingsCheck(previews, strategies, account, today, freshSellByStrategyId);
    }

    // 계좌 단위로 1회 판정해 모든 전략 카드에 같은 값을 붙인다 — 경고 전용(MOCK·필요 BUY 없음·조회 실패면 null)
    private Map<UUID, NextOrdersPreview> attachAccountCashCheck(Map<UUID, NextOrdersPreview> previews, TradingAccount account,
                                                                 BigDecimal totalAccountPlannedBuy, Map<UUID, BigDecimal> freshBuyByStrategyId,
                                                                 Map<UUID, BigDecimal> freshCorrectionByStrategyId) {
        Broker broker = account.brokerRef().broker();
        if (previews.isEmpty() || broker == Broker.MOCK) return previews;
        // 미접수 PLANNED·SUBMITTING BUY(증권사 주문가능금액에 아직 미차감) + 전략별 신규 BUY
        BigDecimal required = freshBuyByStrategyId.values().stream().reduce(totalAccountPlannedBuy, BigDecimal::add);
        if (required.signum() <= 0) return previews;
        // 보정 주문분 = 신규 보정 BUY + 이미 저장된 PLANNED 보정 BUY
        // ponytail: SUBMITTING 보정 BUY는 todayOrders(PLANNED·PLACED 조회)에 없어 빠진다 — 접수 중 미리보기 호출이 흔해지면 SUBMITTING 조회를 추가
        BigDecimal correction = freshCorrectionByStrategyId.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        for (NextOrdersPreview preview : previews.values()) {
            correction = correction.add(preview.todayOrders().stream()
                    .filter(o -> o.status() == OrderStatus.PLANNED && o.direction() == OrderDirection.BUY && InfiniteStrategy.isCorrectionLeg(o.orderLeg()))
                    .map(Order::amount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
        }
        BigDecimal correctionBuyUsd = correction;
        // 조회 실패·null은 경고만 생략 (fail-open)
        AccountCashCheckPreview check = BrokerCallGuard.tryGet("주문가능 USD 조회: accountId=" + account.id(), () -> {
            BigDecimal available = marginPort.getUsdBuyableAmount(account.brokerRef());
            return available == null ? null : new AccountCashCheckPreview(available, required, correctionBuyUsd, available.compareTo(required) >= 0);
        }).orElse(null);
        if (check == null) return previews;
        previews.replaceAll((id, preview) -> preview.withAccountCashCheck(check));
        return previews;
    }

    // (계좌, 종목)마다 1회 판정해 그 종목 전략 카드에 같은 값을 붙인다 — 경고 전용(MOCK·필요 SELL 없음·조회 실패면 null)
    // 판매 가능 수량은 미체결 매도를 빼지 않은 보유 수량이라 필요량에 PLACED SELL도 포함한다(현금은 증권사가 PLACED를 차감하므로 제외)
    private Map<UUID, NextOrdersPreview> attachAccountHoldingsCheck(Map<UUID, NextOrdersPreview> previews, List<Strategy> strategies,
                                                                     TradingAccount account, LocalDate today,
                                                                     Map<UUID, Integer> freshSellByStrategyId) {
        Broker broker = account.brokerRef().broker();
        if (previews.isEmpty() || broker == Broker.MOCK) return previews;
        // 종목별 신규 SELL 수량 합 + 오늘 이미 저장된 SELL 보유 여부(신규가 없어도 PLACED SELL이 보유량을 넘을 수 있다)
        Map<StrategyTicker, Integer> freshSellByTicker = new LinkedHashMap<>();
        for (Strategy strategy : strategies) {
            NextOrdersPreview preview = previews.get(strategy.id());
            if (preview == null) continue;
            int fresh = freshSellByStrategyId.getOrDefault(strategy.id(), 0);
            boolean hasStoredSell = preview.todayOrders().stream().anyMatch(o -> o.direction() == OrderDirection.SELL);
            if (fresh > 0 || hasStoredSell) freshSellByTicker.merge(strategy.ticker(), fresh, Integer::sum);
        }
        freshSellByTicker.forEach((ticker, fresh) -> {
            int required = orderStore.sumPlannedOrPlacedSellQuantityByAccountAndDateAndTicker(account.id(), today, ticker) + fresh;
            if (required <= 0) return;
            // 조회 실패·null은 경고만 생략 (fail-open)
            AccountHoldingsCheckPreview check = BrokerCallGuard.tryGet(
                    "판매 가능 수량 조회: accountId=" + account.id() + ", ticker=" + ticker, () -> {
                        SellableQuantity sellable = sellableQuantityPort.getSellableQuantity(ticker, account.brokerRef());
                        return sellable == null ? null : new AccountHoldingsCheckPreview(BigDecimal.valueOf(sellable.quantity()),
                                BigDecimal.valueOf(required), sellable.quantity() >= required);
                    }).orElse(null);
            if (check == null) return;
            for (Strategy strategy : strategies) {
                if (strategy.ticker() == ticker && previews.containsKey(strategy.id())) {
                    previews.computeIfPresent(strategy.id(), (id, preview) -> preview.withAccountHoldingsCheck(check));
                }
            }
        });
        return previews;
    }

    private NextOrdersPreview buildPreview(Strategy strategy, StrategyCycle currentCycle, LocalDate today,
                                            List<Order> todayOrders, CyclePosition latestPosition,
                                            StrategyOrderPlanBuilder.PlanResult planResult,
                                            BigDecimal totalAccountPlannedBuy, Map<UUID, BigDecimal> freshBuyByStrategyId,
                                            Map<UUID, Integer> freshSellByStrategyId, Map<UUID, BigDecimal> freshCorrectionByStrategyId,
                                            boolean marketClosedToday) {
        BigDecimal thisStrategyPlannedBuy = todayOrders.stream()
                .filter(o -> o.direction() == OrderDirection.BUY)
                .map(Order::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal otherStrategiesPlannedBuyUsd = totalAccountPlannedBuy.subtract(thisStrategyPlannedBuy);

        // 종료 사이클·시작예정일 미도래는 사전계산 루프가 skip 결과(planResult)로 채워 두므로 여기서 다시 판정하지 않는다
        if (planResult.isSkip()) {
            return new NextOrdersPreview(today, null, List.of(), planResult.skipReason(), todayOrders, otherStrategiesPlannedBuyUsd, null, 0, null, null, marketClosedToday);
        }
        CycleOrderStrategy.OrderPlan plan = planResult.plan();

        // 배치(TradingCandidatePlanner)와 같은 판정 — 이미 저장된 슬롯을 뺀 신규 주문만 원장 잔여에 대조한다
        // 신규 BUY 없음이면 경고 없음(null)
        List<PlannedOrder> freshOrders = TradingOrderSlots.creatable(cycleOrderStrategies.of(strategy.type()), plan.orders(),
                TradingOrderSlots.withCancelledRungs(strategy.type(), todayOrders, () -> ledgerBudget.unreportedCancelledBuys(currentCycle, today)),
                plan.state());
        LedgerCheckPreview ledgerCheck = null;
        List<PlannedOrder> buyCandidates = freshOrders; // 원장 fit 후 신규 주문 — 신규 BUY가 없으면 freshOrders 그대로
        if (freshOrders.stream().anyMatch(o -> o.direction() == OrderDirection.BUY)) {
            List<Order> cancelledBuys = ledgerBudget.unreportedCancelledBuys(currentCycle, today);
            BigDecimal remainingLedger = StrategyLedgerBudget.withinCycleLimit(cycleOrderStrategies.of(strategy.type()), plan.state(),
                    ledgerBudget.remaining(currentCycle, Optional.ofNullable(latestPosition), todayOrders, cancelledBuys),
                    todayOrders, cancelledBuys);
            StrategyLedgerBudget.LedgerFit fit = ledgerBudget.fit(strategy.type(), freshOrders, remainingLedger);
            ledgerCheck = new LedgerCheckPreview(remainingLedger, fit.requiredBuyUsd(), !fit.rejected(), fit.trimmed(),
                    AccountBalance.buyQuantity(freshOrders), AccountBalance.buyQuantity(fit.orders()));
            buyCandidates = fit.orders(); // 거절이면 BUY 없음, 축소면 축소 후 금액
        }
        // 팔 수 있는 수량을 넘는 신규 SELL은 배치가 저장 직전에 뺀다(StrategyLedgerBudget.sellsExceedAvailable) — 미리보기도 같은 가용 수량으로 판정한다
        int droppedSellQuantity = 0;
        if (freshOrders.stream().anyMatch(o -> o.direction() == OrderDirection.SELL)) {
            BigDecimal holdings = latestPosition == null ? BigDecimal.ZERO : latestPosition.holdings();
            droppedSellQuantity = StrategyLedgerBudget.droppedSellQuantity(freshOrders, StrategyLedgerBudget.withdrawableShares(
                    holdings, todayOrders, ledgerBudget.unreportedCancelledSells(currentCycle, today)));
        }
        // 계좌 경고 합산은 ACTIVE 전략만 — 정지 전략 카드는 보이되 그 가상 주문은 실행되지 않으므로 필요 현금·수량에 넣지 않는다
        if (strategy.isActive()) {
            freshBuyByStrategyId.put(strategy.id(), AccountBalance.buyTotal(buyCandidates));
            freshCorrectionByStrategyId.put(strategy.id(), buyCandidates.stream()
                    .filter(o -> o.direction() == OrderDirection.BUY && InfiniteStrategy.isCorrectionLeg(o.orderLeg()))
                    .map(o -> o.price().multiply(BigDecimal.valueOf(o.quantity())))
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
            freshSellByStrategyId.put(strategy.id(), freshOrders.stream()
                    .filter(o -> o.direction() == OrderDirection.SELL)
                    .mapToInt(PlannedOrder::quantity)
                    .sum() - droppedSellQuantity); // 나가지 않을 매도는 필요 수량에 넣지 않는다
        }

        return new NextOrdersPreview(today, plan.displayPosition(), plan.orders(), null, todayOrders, otherStrategiesPlannedBuyUsd, ledgerCheck, droppedSellQuantity, null, null, marketClosedToday);
    }
}
