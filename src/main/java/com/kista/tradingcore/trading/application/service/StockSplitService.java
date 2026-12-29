package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.persistence.UuidV7;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.broker.application.port.output.PortfolioPort;
import com.kista.tradingcore.broker.application.service.BrokerCallGuard;
import com.kista.tradingcore.broker.domain.model.PresentBalanceResult;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StockSplitStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.application.event.StrategyCapitalChangedEvent;
import com.kista.tradingcore.trading.domain.model.ApplySplitCommand;
import com.kista.tradingcore.trading.domain.model.ConfirmSplitCommand;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.DepositAmounts;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.trading.domain.model.RegisterSplitCommand;
import com.kista.tradingcore.trading.domain.model.SplitApplication;
import com.kista.tradingcore.trading.domain.model.SplitApplicationStatus;
import com.kista.tradingcore.trading.domain.model.SplitApplicationView;
import com.kista.tradingcore.trading.domain.model.SplitConversion;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import com.kista.tradingcore.trading.domain.model.SplitValues;
import com.kista.tradingcore.trading.domain.model.StockSplit;
import com.kista.tradingcore.trading.domain.model.StockSplitSource;
import com.kista.tradingcore.trading.domain.model.StockSplitStatus;
import com.kista.tradingcore.trading.domain.model.StockSplitSummary;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.domain.model.UnreportedDay;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

// 관리자 주식분할 처리 — 등록·확정·해제, 전략별 원장 환산, 끝수 대금 기록
// 쓰기는 모두 분할 행 → 최신 사이클 행 → 반영 기록 순으로 잠그고, 한 트랜잭션에 전략 하나만 환산한다. 판정에 쓰는 값은 잠근 뒤에 읽는다
// 호출자의 트랜잭션에 합류할 수 있다(감사 기록과 함께 커밋). 단 그 트랜잭션이 사이클·포지션을 먼저 읽어 두면 옛 값으로 판정하므로 이 호출을 먼저 한다
@Slf4j
@Service
@NamedInterface("api")
@RequiredArgsConstructor
public class StockSplitService {

    private static final String ALREADY_APPLIED = "이미 반영한 전략입니다.";
    private static final String DUPLICATE_DATE = "같은 종목과 날짜의 분할이 이미 있습니다. 그 분할을 확정해야 합니다.";
    private static final String NOT_IN_CALENDAR = "시장 캘린더에 없는 날짜라 분할일로 쓸 수 없습니다.";
    private static final String LEDGER_CHANGED = "그 사이 원장이 바뀌어 반영하지 않았습니다.";
    private static final String CASH_ALREADY_RECORDED = "끝수 대금을 이미 기록했습니다.";

    private final StockSplitStore splitStore;             // 분할과 전략별 반영 기록
    private final StrategyStore strategyStore;
    private final StrategyCycleStore strategyCycleStore;
    private final CyclePositionStore cyclePositionStore;  // 원장 행
    private final OrderStore orderStore;                  // 미종결 주문
    private final TradingBatchRunStore batchRunStore;     // 마감 리포트 마커
    private final AccountPort accountPort;
    private final PortfolioPort portfolioPort;            // 증권사 보유 수량
    private final MarketCalendarPort calendar;            // 주문 거래일의 마감
    private final SplitTimes times;                       // 분할 발효·개장 시각
    private final SplitGuard splitGuard;                  // 대기 기록과 시세 보정
    private final TransactionOperations transactionOperations;
    private final ApplicationEventPublisher eventPublisher; // stats 캐시 무효화
    private final Clock clock;

    // 분할일 내림차순. 분할마다 두 번 조회하지만 분할은 해마다 몇 건뿐이다
    public List<StockSplitSummary> list() {
        return splitStore.findAll().stream().map(this::summarize).toList();
    }

    private StockSplit get(UUID splitId) {
        return splitStore.findById(splitId).orElseThrow(StockSplitService::splitNotFound);
    }

    // 분할 행을 잠그고 읽는다 — 확정·해제가 덮어쓸 값을 감사에 남기려는 호출자가 같은 트랜잭션에서 먼저 부른다
    public StockSplit lock(UUID splitId) {
        return splitStore.lockForUpdate(splitId).orElseThrow(StockSplitService::splitNotFound);
    }

    // 대기 수는 배치가 막을 대상을 직접 센다 — 대기 기록은 발효 뒤에야 생긴다
    public StockSplitSummary summarize(StockSplit split) {
        int pending = split.status() == StockSplitStatus.DISMISSED ? 0 : splitGuard.countUnapplied(split);
        int applied = (int) splitStore.findApplications(split.id()).stream()
                .filter(application -> application.status() == SplitApplicationStatus.APPLIED).count();
        return new StockSplitSummary(split, effectiveAtOrNull(split.exDate()), pending, applied);
    }

    // 공시 점검은 캘린더를 아직 적재하지 않은 해의 분할도 저장한다 — 그 한 건 때문에 목록이 막히지 않게 한다
    private @Nullable Instant effectiveAtOrNull(LocalDate exDate) {
        try {
            return times.effectiveAt(exDate);
        } catch (IllegalStateException e) {
            log.warn("[주식분할] 분할일 {} 발효 시각 계산 실패: {}", exDate, e.getMessage());
            return null;
        }
    }

    public StockSplit register(UUID adminId, RegisterSplitCommand command) {
        if (command.ticker() == null) throw new IllegalArgumentException("종목을 입력해야 합니다.");
        validateSplit(command.exDate(), command.ratio());
        StockSplit split = new StockSplit(UuidV7.next(), command.ticker(), command.exDate(), command.ratio(),
                StockSplitSource.ADMIN, null, StockSplitStatus.DETECTED);
        StockSplit saved = transactionOperations.execute(_ -> {
            if (!splitStore.insertIfAbsent(split)) throw new IllegalStateException(DUPLICATE_DATE);
            return splitStore.save(split, adminId); // 결정한 관리자 기록
        });
        refreshPricesAfterCommit(command.ticker());
        return saved;
    }

    // 날짜와 비율 확정 — 잘못 해제한 분할도 되돌린다. 출처를 ADMIN으로 바꿔 공시 점검이 덮어쓰지 않게 한다
    public StockSplit confirm(UUID adminId, UUID splitId, ConfirmSplitCommand command) {
        validateSplit(command.exDate(), command.ratio());
        StockSplit saved = transactionOperations.execute(_ -> {
            StockSplit split = lockUnapplied(splitId);
            boolean duplicate = splitStore.findByTickersSince(List.of(split.ticker()), command.exDate()).stream()
                    .anyMatch(other -> !other.id().equals(splitId) && other.exDate().equals(command.exDate()));
            if (duplicate) throw new IllegalStateException(DUPLICATE_DATE);
            StockSplit confirmed = splitStore.save(new StockSplit(splitId, split.ticker(), command.exDate(), command.ratio(),
                    StockSplitSource.ADMIN, split.externalId(), StockSplitStatus.DETECTED), adminId);
            // 대상 전략은 분할일로 정해진다 — 옛 날짜로 만든 기록만 지우고, 새 기록은 다음 배치나 목록 조회가 다른 트랜잭션에서 만든다
            if (!split.exDate().equals(command.exDate())) splitStore.deletePending(splitId);
            return confirmed;
        });
        refreshPricesAfterCommit(saved.ticker());
        return saved;
    }

    // 잘못 감지한 분할 해제 — 대기 기록은 남지만 해제한 분할의 기록은 전략을 막지 않는다
    public StockSplit dismiss(UUID adminId, UUID splitId) {
        StockSplit saved = transactionOperations.execute(_ -> {
            StockSplit split = lockUnapplied(splitId);
            return splitStore.save(new StockSplit(splitId, split.ticker(), split.exDate(), split.ratio(), split.source(),
                    split.externalId(), StockSplitStatus.DISMISSED), adminId);
        });
        refreshPricesAfterCommit(saved.ticker());
        return saved;
    }

    // 전략별 반영 상태 — 증권사 조회가 있어 트랜잭션 밖에서 부른다. 쓰기는 대기 기록 생성뿐이다(자체 트랜잭션)
    public List<SplitApplicationView> applications(UUID splitId) {
        StockSplit split = get(splitId);
        // 발효 전에 만들면 분할 전날 매매까지 막는다
        if (split.status() != StockSplitStatus.DISMISSED && times.isEffective(split.exDate(), clock.instant())) splitGuard.ensurePending(split);
        List<SplitApplication> applications = splitStore.findApplications(splitId);
        Map<UUID, Strategy> strategies = strategyStore.findAllByIds(applications.stream().map(SplitApplication::strategyId).toList());
        Map<UUID, Optional<PresentBalanceResult>> balances = new HashMap<>(); // 계좌마다 한 번만 조회
        List<SplitApplicationView> views = new ArrayList<>();
        for (SplitApplication application : applications) {
            Strategy strategy = strategies.get(application.strategyId());
            TradingAccount account = strategy == null ? null : accountPort.findById(strategy.accountId()).map(TradingAccount::from).orElse(null);
            if (account == null) continue; // 대기 중에 전략이나 계좌를 삭제했다
            views.add(view(split, application, strategy, account, balances));
        }
        return views;
    }

    private SplitApplicationView view(StockSplit split, SplitApplication application, Strategy strategy, TradingAccount account,
                                      Map<UUID, Optional<PresentBalanceResult>> balances) {
        BigDecimal brokerQuantity = brokerQuantity(account, split.ticker(), balances);
        if (application.status() == SplitApplicationStatus.APPLIED) return appliedView(split, application, strategy, account, null, brokerQuantity, List.of());
        Evaluation e = evaluate(split, strategy);
        SplitValues before = e.latest() == null ? new SplitValues(BigDecimal.ZERO, null, null) : valuesOf(e.latest());
        return new SplitApplicationView(split, application, strategy, account, before, e.computed(), null, null, brokerQuantity,
                e.blockedReason(), e.reasonRequired(), List.copyOf(e.daysToClose()));
    }

    // 조회에 실패했거나 모의계좌면 null, 보유 목록에 없으면 0
    private @Nullable BigDecimal brokerQuantity(TradingAccount account, StrategyTicker ticker, Map<UUID, Optional<PresentBalanceResult>> balances) {
        if (account.broker() == Broker.MOCK) return null;
        return balances.computeIfAbsent(account.id(), _ -> BrokerCallGuard.tryGet("분할 보유수량 조회", () -> portfolioPort.getPresentBalance(account.brokerRef())))
                .map(balance -> BigDecimal.valueOf(balance.items().stream()
                        .filter(item -> item.ticker() == ticker).mapToInt(PresentBalanceResult.Item::holdings).sum()))
                .orElse(null);
    }

    // 분할 대상 전략마다 증권사와 원장의 보유수량을 이어서 읽어 로그로 남긴다 — 한 계좌의 실패는 다음 계좌를 막지 않는다. 증권사 조회가 있어 트랜잭션 밖에서 부른다
    void logBrokerHoldings(StockSplit split) {
        List<UUID> strategyIds = splitStore.findApplications(split.id()).stream().map(SplitApplication::strategyId).toList();
        for (Strategy strategy : strategyStore.findAllByIds(strategyIds).values()) {
            if (strategy.isArchived()) continue;
            try {
                TradingAccount account = accountPort.findById(strategy.accountId()).map(TradingAccount::from).orElse(null);
                BigDecimal broker = account == null ? null : brokerQuantity(account, split.ticker(), new HashMap<>());
                if (broker == null) continue; // 모의계좌이거나, 조회에 실패해 이미 로그를 남겼다
                BigDecimal ledger = cyclePositionStore.findLatestOneByStrategyId(strategy.id()).map(CyclePosition::holdings).orElse(null);
                log.info("[strategyId={}] 분할 보유수량 확인 — 증권사 {}, 원장 {}, 분할일 {}", strategy.id(), broker, ledger, split.exDate());
            } catch (RuntimeException e) {
                log.warn("[strategyId={}] 분할 보유수량 확인 실패: {}", strategy.id(), e.getMessage());
            }
        }
    }

    // 전략 하나의 원장을 환산 — 목록과 같은 판정(evaluate)을 잠근 뒤에 다시 한다. HTTP를 부르지 않는다
    public SplitApplicationView apply(UUID adminId, UUID splitId, ApplySplitCommand command) {
        validateValues(command);
        return transactionOperations.execute(_ -> {
            StockSplit split = splitStore.lockForUpdate(splitId).orElseThrow(StockSplitService::splitNotFound);
            strategyCycleStore.lockLatestByStrategyId(command.strategyId());
            SplitApplication application = findTarget(splitId, command.strategyId());
            if (application.status() == SplitApplicationStatus.APPLIED) throw new IllegalStateException(ALREADY_APPLIED);
            Strategy strategy = strategyStore.findByIdOrThrow(command.strategyId());
            TradingAccount account = TradingAccount.from(accountPort.findByIdOrThrow(strategy.accountId()));

            Evaluation e = evaluate(split, strategy);
            if (e.blockedReason() != null) throw new IllegalStateException(e.blockedReason());
            CyclePosition latest = e.latest();
            SplitValues before = valuesOf(latest);
            if (!sameValues(before, command.expectedBefore())) throw new IllegalStateException(LEDGER_CHANGED);
            // 화면이 보여 주지 않은 거래일을 닫으면 그날 체결이 빠진 줄 모른다
            if (!e.daysToClose().equals(new HashSet<>(command.expectedClosedTradeDates()))) throw new IllegalStateException(LEDGER_CHANGED);
            SplitValues applied = new SplitValues(command.holdings(), command.avgPrice(), command.closingPrice());
            requireReason(command, e, applied);
            if (command.cashInLieu() != null && e.cycle().isEnded()) throw cycleEnded();

            // 되돌리기 절차가 같은 시각의 리포트 마커를 찾으므로 DB 자릿수에 맞춘다
            Instant appliedAt = clock.instant().truncatedTo(ChronoUnit.MICROS);
            // 보유도 종가도 없던 원장은 환산할 값이 없다 — 행 없이 기록만 남긴다
            boolean nothingToWrite = command.cashInLieu() == null && isEmpty(before) && isEmpty(applied);
            UUID positionId = nothingToWrite ? null : appendPosition(latest, applied, command.cashInLieu()).id();
            SplitApplication done = new SplitApplication(application.id(), strategy.id(), splitId, latest.strategyCycleId(), positionId,
                    command.cashInLieu(), SplitApplicationStatus.APPLIED, before, applied, adminId, appliedAt);
            if (!splitStore.markApplied(done)) throw new IllegalStateException(ALREADY_APPLIED); // 다른 요청이 먼저 반영했다 — 행까지 되돌린다
            // 매시 재시도가 분할 전 체결을 환산한 원장에 더하지 않게 그날들을 닫는다
            e.daysToClose().forEach(day -> batchRunStore.markClosedBySplit(day, strategy.id(), appliedAt));

            eventPublisher.publishEvent(new StrategyCapitalChangedEvent(account.userId()));
            log.info("[strategyId={}] 주식분할 반영: 분할일 {}, 보유 {} → {}, 평단 {} → {}, 끝수 대금 {}, 리포트 없이 닫은 거래일 {}", strategy.id(), split.exDate(),
                    before.holdings(), applied.holdings(), before.avgPrice(), applied.avgPrice(), command.cashInLieu(), e.daysToClose());
            return appliedView(split, done, strategy, account, e.computed(), null, List.copyOf(e.daysToClose()));
        });
    }

    private static void requireReason(ApplySplitCommand command, Evaluation e, SplitValues applied) {
        if (command.reason() != null && !command.reason().isBlank()) return;
        if (e.reasonRequired() != null) {
            throw new IllegalStateException(e.reasonRequired() + " 사유를 적어야 반영할 수 있습니다.");
        }
        // 계산값이 없으면 위의 사유가 반드시 있다
        SplitValues computed = new SplitValues(e.computed().holdings(), e.computed().avgPrice(), e.computed().closingPrice());
        if (!sameValues(computed, applied)) throw new IllegalStateException("계산값과 다르게 반영하려면 사유를 적어야 합니다.");
    }

    // 끝수 정산 현금을 예수금에 한 번만 더한다 — 원금이 아니라 손익이라 투자금 조정 이력을 남기지 않는다
    public SplitApplicationView recordCashInLieu(UUID adminId, UUID splitId, UUID strategyId, BigDecimal amount) {
        requireCash(amount);
        return transactionOperations.execute(_ -> {
            StockSplit split = splitStore.lockForUpdate(splitId).orElseThrow(StockSplitService::splitNotFound);
            strategyCycleStore.lockLatestByStrategyId(strategyId);
            SplitApplication application = findTarget(splitId, strategyId);
            if (application.status() != SplitApplicationStatus.APPLIED) throw new IllegalStateException("분할을 반영한 뒤에 끝수 대금을 기록할 수 있습니다.");
            if (application.cashInLieu() != null) throw new IllegalStateException(CASH_ALREADY_RECORDED);
            Strategy strategy = strategyStore.findByIdOrThrow(strategyId);
            TradingAccount account = TradingAccount.from(accountPort.findByIdOrThrow(strategy.accountId()));
            StrategyCycle cycle = strategyCycleStore.findLatestByStrategyId(strategyId).orElseThrow(StockSplitService::ledgerNotFound);
            if (cycle.isEnded()) throw cycleEnded();
            // 리포트가 잔고를 읽은 뒤 이 행이 끼어들면 리포트가 저장을 거절해 결산이 늦어진다(CyclePositionPersistor)
            if (CloseReportScope.inReportWindow(strategy, clock, batchRunStore, orderStore, calendar)) {
                throw new IllegalStateException("마감 리포트가 끝나기 전에는 끝수 대금을 기록할 수 없습니다.");
            }
            CyclePosition latest = cyclePositionStore.findLatestOne(cycle.id()).orElseThrow(StockSplitService::ledgerNotFound);
            appendPosition(latest, valuesOf(latest), amount);
            if (!splitStore.recordCashInLieu(application.id(), amount)) throw new IllegalStateException(CASH_ALREADY_RECORDED);

            eventPublisher.publishEvent(new StrategyCapitalChangedEvent(account.userId()));
            log.info("[strategyId={}] [userId={}] 분할 끝수 대금 기록: {}, 예수금 {}", strategyId, adminId, amount, latest.deposit().add(amount));
            SplitApplication recorded = new SplitApplication(application.id(), strategyId, splitId, application.strategyCycleId(),
                    application.cyclePositionId(), amount, application.status(), application.before(), application.applied(),
                    application.appliedBy(), application.appliedAt());
            return appliedView(split, recorded, strategy, account, null, null, List.of());
        });
    }

    // ── 판정 ──

    // 목록 표시와 반영 거절이 함께 쓰는 판정
    private record Evaluation(
            @Nullable StrategyCycle cycle,        // 최신 사이클
            @Nullable CyclePosition latest,       // 최신 원장 행
            @Nullable SplitConversion computed,   // 비율로 계산한 값
            @Nullable String blockedReason,       // 사유로 풀 수 없는 조건
            @Nullable String reasonRequired,      // 사유가 있으면 통과하는 조건
            Set<LocalDate> daysToClose            // 반영하면서 닫을 분할 전 거래일
    ) {}

    private Evaluation evaluate(StockSplit split, Strategy strategy) {
        Instant now = clock.instant();
        LocalDate today = LocalDate.ofInstant(now, TimeZones.KST);
        LocalDate firstTradeDate = times.firstTradeDate(split.exDate());
        StrategyCycle cycle = strategyCycleStore.findLatestByStrategyId(strategy.id()).orElse(null);
        CyclePosition latest = cycle == null ? null : cyclePositionStore.findLatestOne(cycle.id()).orElse(null);
        List<Order> openOrders = orderStore.findOpenByStrategyId(strategy.id());

        String blocked = blockedReason(split, strategy, cycle, latest, now);
        if (blocked == null) blocked = blockingOrder(openOrders, firstTradeDate, today, now);
        // 개장 뒤에 생긴 행은 분할 전 기준인지 뒤 기준인지 알 수 없다. 추가·인출은 행을 제자리에서 고쳐 행 시각에 남지 않으므로 이력으로 본다
        boolean afterOpen = latest != null && !latest.createdAt().isBefore(times.openAt(split.exDate()));
        boolean sharesAdjusted = cycle != null && sharesAdjustedSince(times.effectiveAt(split.exDate()), cycle);
        SplitConversion computed = latest == null || split.ratio() == null || afterOpen || sharesAdjusted ? null : SplitConversion.of(latest, split.ratio());
        if (blocked != null) return new Evaluation(cycle, latest, computed, blocked, null, Set.of());

        Set<LocalDate> days = preSplitDaysToClose(strategy, openOrders, firstTradeDate, today);
        List<String> reasons = new ArrayList<>();
        if (!days.isEmpty()) {
            reasons.add("분할 전 거래일(" + days.stream().map(LocalDate::toString).collect(Collectors.joining(", ")) + ")의 마감 리포트가 끝나지 않았거나 결과를 모르는 주문이 있습니다."
                    + " 지금 반영하면 그날 리포트를 하지 않으므로 그날 체결을 입력값에 포함해야 합니다. 예수금은 바뀌지 않습니다.");
        }
        if (afterOpen) reasons.add("분할일 개장 뒤에 생긴 원장 행이 있어 분할 전 값인지 알 수 없습니다. 반영할 값을 직접 정해야 합니다.");
        if (sharesAdjusted) reasons.add("분할 발효 뒤에 주식을 추가하거나 인출해 지금 보유가 분할 전 값인지 알 수 없습니다. 반영할 값을 직접 정해야 합니다.");
        if (computed != null && computed.holdings().signum() == 0 && latest.holdings().signum() > 0) {
            reasons.add("병합으로 보유가 0이 됩니다. 사이클은 끝나지 않고 보유 없이 이어지므로 확인해야 합니다.");
        }
        return new Evaluation(cycle, latest, computed, null, reasons.isEmpty() ? null : String.join(" ", reasons), days);
    }

    private boolean sharesAdjustedSince(Instant effectiveAt, StrategyCycle cycle) {
        return strategyCycleStore.findCapitalEvents(List.of(cycle.id())).stream()
                .anyMatch(event -> event.holdingsDelta().signum() != 0 && !event.occurredAt().isBefore(effectiveAt));
    }

    private @Nullable String blockedReason(StockSplit split, Strategy strategy, @Nullable StrategyCycle cycle, @Nullable CyclePosition latest, Instant now) {
        if (split.status() == StockSplitStatus.DISMISSED) return "해제한 분할입니다. 실제 분할이면 다시 확정해야 합니다.";
        if (split.ratio() == null) return "분할 비율이 정해지지 않았습니다. 날짜와 비율을 먼저 확정해야 합니다.";
        if (!times.isEffective(split.exDate(), now)) return "분할이 아직 발효되지 않았습니다. 분할일 직전 거래일의 장 마감 뒤에 반영할 수 있습니다.";
        // 가격으로 감지한 날짜와 공시 날짜가 어긋나면 같은 분할을 두 번 환산하게 된다
        boolean twin = splitStore.findByTickersSince(List.of(split.ticker()), LocalDate.EPOCH).stream()
                .anyMatch(other -> !other.id().equals(split.id()) && other.status() != StockSplitStatus.DISMISSED && times.isNear(other.exDate(), split.exDate()));
        if (twin) return "같은 종목의 분할이 가까운 날짜에 하나 더 있습니다. 잘못된 쪽을 해제해야 반영할 수 있습니다.";
        if (latest == null) return "전략의 원장 기록이 없습니다.";
        // 마감 리포트가 사이클을 끝내고 새 사이클을 여는 사이다 — 지금 환산하면 새 사이클이 분할 전 종가로 열린다
        if (cycle.isEnded() && strategy.isActive()) return "새 사이클을 여는 중입니다. 잠시 뒤 다시 시도하고, 계속되면 전략을 일시정지한 뒤 반영해야 합니다.";
        return null;
    }

    // 환산 뒤에 옛 수량으로 접수되거나 체결될 수 있는 주문
    private @Nullable String blockingOrder(List<Order> openOrders, LocalDate firstTradeDate, LocalDate today, Instant now) {
        for (Order order : openOrders) {
            boolean afterSplit = !order.tradeDate().isBefore(firstTradeDate);
            // 지난 날짜의 PLANNED는 접수되지 않는다
            if (order.status() == OrderStatus.PLANNED && !order.tradeDate().isBefore(today)) {
                return "아직 접수하지 않은 주문이 있습니다. 전략을 일시정지하거나 주문을 취소한 뒤 반영해야 합니다.";
            }
            if (order.status() == OrderStatus.SUBMITTING && afterSplit) {
                return "접수 여부를 모르는 주문이 있습니다. 접수 결과를 먼저 정정해야 반영할 수 있습니다.";
            }
            // 세션이 마감했으면 보류한 리포트가 환산을 기다린다
            if (order.status() == OrderStatus.PLACED && afterSplit
                    && calendar.findSession(order.tradeDate()).filter(session -> !now.isBefore(session.closeAt())).isEmpty()) {
                return "체결 전 주문이 있습니다. 전략을 일시정지하거나 주문을 취소하고, 아니면 그 거래일 장 마감 뒤에 반영해야 합니다.";
            }
        }
        return null;
    }

    // 분할 전 체결이 원장에 빠졌을 수 있는 거래일 — 미리포트, 아직 돌지 않은 오늘 리포트, 접수 결과를 모르는 주문
    private Set<LocalDate> preSplitDaysToClose(Strategy strategy, List<Order> openOrders, LocalDate firstTradeDate, LocalDate today) {
        Set<LocalDate> days = new TreeSet<>();
        batchRunStore.findUnreportedBefore(firstTradeDate).stream()
                .filter(day -> day.strategyId().equals(strategy.id())).map(UnreportedDay::tradeDate).forEach(days::add);
        if (today.isBefore(firstTradeDate) && CloseReportScope.awaitsReportToday(strategy, clock, batchRunStore, orderStore)) days.add(today);
        openOrders.stream().filter(order -> order.status() == OrderStatus.SUBMITTING && order.tradeDate().isBefore(firstTradeDate))
                .map(Order::tradeDate).forEach(days::add);
        return days;
    }

    // ── 공통 ──

    private CyclePosition appendPosition(CyclePosition latest, SplitValues values, @Nullable BigDecimal cash) {
        BigDecimal deposit = cash == null ? latest.deposit() : latest.deposit().add(cash);
        return cyclePositionStore.save(new CyclePosition(null, latest.strategyCycleId(), deposit, values.closingPrice(), values.avgPrice(), values.holdings(), null));
    }

    // 잠근 뒤 반영한 전략이 없는지 본다
    private StockSplit lockUnapplied(UUID splitId) {
        StockSplit split = splitStore.lockForUpdate(splitId).orElseThrow(StockSplitService::splitNotFound);
        if (splitStore.findApplications(splitId).stream().anyMatch(application -> application.status() == SplitApplicationStatus.APPLIED)) {
            throw new IllegalStateException("이미 반영한 전략이 있어 분할을 바꾸거나 해제할 수 없습니다.");
        }
        return split;
    }

    private SplitApplication findTarget(UUID splitId, UUID strategyId) {
        return splitStore.findApplication(splitId, strategyId)
                .orElseThrow(() -> new IllegalArgumentException("이 분할의 반영 대상 전략이 아닙니다."));
    }

    // 시세 보정은 HTTP라 커밋 뒤에 한다 — 호출자의 트랜잭션에 합류했으면 그 커밋까지 미룬다(되돌아가면 부르지 않는다)
    private void refreshPricesAfterCommit(StrategyTicker ticker) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            splitGuard.refreshPrices(Set.of(ticker));
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                splitGuard.refreshPrices(Set.of(ticker));
            }
        });
    }

    // 발효·마감 시각을 계산할 수 없는 날짜는 예외다 — 저장하면 그 종목의 배치 검사와 리포트가 전부 막힌다
    private void validateSplit(@Nullable LocalDate exDate, @Nullable SplitRatio ratio) {
        if (exDate == null || ratio == null) throw new IllegalArgumentException("분할일과 비율을 입력해야 합니다.");
        // 네 자리 연도 밖은 날짜 계산이나 DB 조회가 넘친다
        if (exDate.getYear() < 1 || exDate.getYear() > 9999) throw new IllegalStateException(NOT_IN_CALENDAR);
        try {
            calendar.findSession(times.firstTradeDate(exDate));
            times.effectiveAt(exDate);
        } catch (IllegalStateException e) {
            throw new IllegalStateException(NOT_IN_CALENDAR, e); // 적재하지 않은 날짜의 내부 문구를 내보내지 않는다
        }
        times.settledAt(exDate); // 휴장일이면 거절한다
    }

    private static void validateValues(ApplySplitCommand command) {
        BigDecimal holdings = command.holdings();
        if (command.strategyId() == null || command.expectedBefore() == null || command.expectedBefore().holdings() == null) {
            throw new IllegalArgumentException("전략과 반영 전 값을 입력해야 합니다.");
        }
        if (command.expectedClosedTradeDates() == null) {
            throw new IllegalArgumentException("리포트 없이 닫을 거래일 목록을 입력해야 합니다. 없으면 빈 목록이어야 합니다.");
        }
        if (holdings == null || holdings.signum() < 0 || holdings.stripTrailingZeros().scale() > 0) {
            throw new IllegalArgumentException("보유 수량은 0 이상의 정수여야 합니다.");
        }
        BigDecimal avgPrice = command.avgPrice();
        if (holdings.signum() == 0 ? avgPrice != null : avgPrice == null || avgPrice.signum() <= 0) {
            throw new IllegalArgumentException("평단은 보유가 있으면 0보다 커야 하고, 보유가 0이면 비워야 합니다.");
        }
        if (avgPrice != null) DepositAmounts.requireScale(avgPrice, Currency.USD);
        if (command.closingPrice() != null) {
            if (command.closingPrice().signum() <= 0) throw new IllegalArgumentException("종가는 0보다 커야 합니다.");
            DepositAmounts.requireScale(command.closingPrice(), Currency.USD);
        }
        if (command.cashInLieu() != null) requireCash(command.cashInLieu());
    }

    private static void requireCash(@Nullable BigDecimal amount) {
        if (amount == null || amount.signum() <= 0) throw new IllegalArgumentException("끝수 대금은 0보다 커야 합니다.");
        DepositAmounts.requireScale(amount, Currency.USD);
    }

    private static SplitApplicationView appliedView(StockSplit split, SplitApplication application, Strategy strategy, TradingAccount account,
                                                    @Nullable SplitConversion computedAtApply, @Nullable BigDecimal brokerQuantity, List<LocalDate> closedTradeDates) {
        return new SplitApplicationView(split, application, strategy, account, application.before(), null, computedAtApply, application.applied(),
                brokerQuantity, null, null, closedTradeDates);
    }

    private static SplitValues valuesOf(CyclePosition position) {
        return new SplitValues(position.holdings(), position.avgPrice(), position.closingPrice());
    }

    private static boolean isEmpty(SplitValues values) {
        return values.holdings().signum() == 0 && values.closingPrice() == null;
    }

    // 자릿수는 무시하고, null은 null과만 같다
    private static boolean sameValues(SplitValues one, SplitValues other) {
        return one.holdings().compareTo(other.holdings()) == 0 && same(one.avgPrice(), other.avgPrice()) && same(one.closingPrice(), other.closingPrice());
    }

    private static boolean same(@Nullable BigDecimal one, @Nullable BigDecimal other) {
        return one == null || other == null ? one == other : one.compareTo(other) == 0;
    }

    private static NoSuchElementException splitNotFound() {
        return new NoSuchElementException("주식분할을 찾을 수 없습니다.");
    }

    private static NoSuchElementException ledgerNotFound() {
        return new NoSuchElementException("전략의 원장 기록이 없습니다.");
    }

    private static IllegalStateException cycleEnded() {
        return new IllegalStateException("종료된 사이클에는 끝수 대금을 기록할 수 없습니다.");
    }
}
