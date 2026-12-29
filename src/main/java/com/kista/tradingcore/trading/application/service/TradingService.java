package com.kista.tradingcore.trading.application.service;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.application.service.support.TradingBatchGuard;
import com.kista.tradingcore.trading.application.service.support.TradingParallelRunner;
import com.kista.tradingcore.trading.application.service.support.TradingBalanceLoader;
import com.kista.tradingcore.trading.application.service.support.TradingBatchRunState;

import com.kista.tradingcore.trading.domain.model.*;
import com.kista.tradingcore.matching.domain.model.*;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.trading.application.event.MarketHolidayEvent;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class TradingService {

    // 분할 때문에 리포트를 미룰 때 덧붙인다 — 취소는 리포트가 체결을 조회하기 직전에 한다
    private static final String UNCANCELLED_NOTICE = "(미체결 지정가 주문은 리포트할 때까지 취소하지 않습니다)";

    private final MarketCalendarPort marketCalendarPort;    // 미국 시장 개장일 확인 (DB 캐시)
    private final ApplicationEventPublisher eventPublisher; // 관리자·사용자 알림 이벤트 발행 (오류·휴장·잔고부족)
    private final OrderStore orderStore;                    // 계획 주문 저장·조회
    private final TradingPriceFetcher priceFetcher;         // 계좌별 현재가 + 공용 시세 전일·확정 종가 조회
    private final TradingOrderExecutor orderExecutor;       // BUY 가격 보정 + 증권사 접수
    private final TradingReporter reporter;                 // 체결 조회 + 이력 저장 + 알림
    private final MarketEventNotifier marketEventNotifier;  // 장 이벤트 알림 (개장·마감 사용자 알림)
    private final TradingParallelRunner parallelRunner;     // 계좌별 동시 상한 내 사이클 병렬 실행
    private final TradingBatchGuard batchGuard;             // 전략별 단계 실행 격리 가드
    private final TradingCandidatePlanner candidatePlanner; // 후보수집 + 계좌별 예산 배정
    private final TradingBatchRunStore batchRunStore;       // 재개 체크포인트 (단계 기록·리포트 마커 조회)
    private final TradingBatchRunState runState;            // 협조적 종료 — 배치 스레드·임계구역 등록
    private final TradingBalanceLoader balanceLoader;       // 리포트 재개 시 사전 잔고(최신 cycle_position) 재구성
    private final SplitGuard splitGuard;                    // 주식분할 반영 전 전략·분할 전 기준표 차단
    private final PrivacyBaseGuard privacyBaseGuard;        // PRIVACY 기준표 장전 점검 — 이슈 시 신규 PRIVACY 주문 생성 차단
    private final CyclePositionStore cyclePositionStore;    // 리포트 직전 최신 포지션 재조회 — 계획~리포트 사이 append된 스냅샷 보존
    private final Clock clock;                              // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // 증권사 접수 결과: 사이클 상태 + 리포트 대상 주문 목록
    private record CyclePlacedState(TradingCandidatePlanner.CycleState state, List<Order> mainOrders) {}

    // CLOSE_PLACE — 계획·접수까지만 한다. 체결 리포트는 스케줄러가 마감 뒤(TradingBatchStep CLOSE_REPORT)에 reportClose로 따로 실행한다
    public void placeClose(List<BatchContext> contexts, LocalDate tradeDate) throws InterruptedException {
        runState.track(() -> runClosePlace(contexts, tradeDate));
    }

    private void runClosePlace(List<BatchContext> allContexts, LocalDate today) throws InterruptedException {
        // 정지 전략은 체결 리포트 전용 — 계획·접수 없이 CLOSE_REPORT가 처리한다
        Map<Boolean, List<BatchContext>> split = allContexts.stream()
                .collect(Collectors.partitioningBy(ctx -> !ctx.strategy().isActive()));
        List<BatchContext> paused = split.get(true);
        List<BatchContext> contexts = split.get(false);
        // 시작 기록 — 같은 날짜 이전 실행(관리자 수동 실행 등)이 남긴 DONE을 덮어써, 이 배치가 중단되면 재개 대상이 되게 한다
        checkpoint(TradingBatchJob.CLOSE, today, TradingBatchPhase.STARTED);
        // 아래 각 조기 반환은 정상 흐름(휴장·시작 전·계산 skip 등)이라 예외/오류 알림 대상이 아니지만,
        // "리포트가 안 왔는데 원인이 안 보이는" 재발 시 로그만으로 중단 지점을 특정하기 위해 사유를 남긴다.
        // 조기 반환도 DONE 기록 — "체크포인트 행 없음 = 미실행"이 성립해야 재개 판정이 예약 누락을 구분한다
        if (allContexts.isEmpty()) {
            log.info("매매 배치 중단 — 대상 전략 0건");
            checkpoint(TradingBatchJob.CLOSE, today, TradingBatchPhase.DONE);
            return;
        }

        // 시장 개장 여부 확인 (1회) — 모든 전략 공통, 가격 조회 전 조기 반환 (휴장일엔 정지 리포트도 없음)
        if (!isMarketOpen(today)) {
            checkpoint(TradingBatchJob.CLOSE, today, TradingBatchPhase.DONE);
            return;
        }
        if (contexts.isEmpty()) {
            log.info("매매 배치 중단 — 활성 대상 전략 0건 (정지 전략 {}건)", paused.size());
            finishWithoutPlacement(!paused.isEmpty(), today);
            return;
        }

        // 시작예정일 미도래 사이클 제외
        int contextsBeforeScheduledFilter = contexts.size();
        List<BatchContext> started = filterScheduledStart(contexts, today);
        if (started.isEmpty()) {
            log.info("매매 배치 중단 — 시작예정일 미도래로 대상 {}건 전량 제외", contextsBeforeScheduledFilter);
            finishWithoutPlacement(!paused.isEmpty(), today);
            return;
        }

        // 지난 거래일 체결이 원장에 없는 전략(리포트 미완료)은 계획하지 않는다 — 리포트 대상 판정(awaitsReport)은 started 전체로 한다
        List<BatchContext> plannable = excludeUnreportedDays(started, today);

        // 분할 검사 + 시작 시점 현재가·전일종가·기준 매매표(PRIVACY) 일괄 조회 (0회차 진입 방향 판단에 모두 필요)
        // 전부 빠져도 아래 '계산 결과 0건' 경로로 마무리한다
        Screened screened = screenSplits(plannable, today, "마감 배치");
        TradingPriceFetcher.PriceContext priceCtx = screened.prices();

        // 슬롯별 후보 수집·예산 배정 — 누락된 AT_CLOSE 슬롯만 PLANNED로 저장
        List<TradingCandidatePlanner.CycleState> states = candidatePlanner.planAll(screened.contexts(), priceCtx.startPriceSnapshots(), priceCtx.privacyBase(), today);
        if (states.isEmpty()) {
            log.warn("매매 배치 중단 — 전략 계산 결과 0건 (대상 {}건 전량 skip, 원인은 위 '주문 계획 오류'/'전략 계산 skip' 로그 참고)",
                    started.size());
            // 계획에서 빠진 전략(현재가 없음 등)도 이미 접수된 주문(개장 선접수)이나 롤오버 판정이 있으면 리포트가 이어받아야 한다
            boolean awaitsReport = started.stream().anyMatch(ctx -> awaitsReport(ctx, today));
            finishWithoutPlacement(!paused.isEmpty() || awaitsReport, today);
            return;
        }

        // 증권사 접수 — 임계구역: 재기동 종료 요청이 와도 완료까지 기다린다 (전략별: BUY 가격 보정 후 PLANNED → 증권사 접수)
        runState.critical(() -> {
            checkpoint(TradingBatchJob.CLOSE, today, TradingBatchPhase.PLACING);
            placeAll(states, today);
            checkpoint(TradingBatchJob.CLOSE, today, TradingBatchPhase.PLACED);
            return null;
        });
    }

    // 분할 검사를 통과한 전략과 배치 시작 가격
    private record Screened(List<BatchContext> contexts, TradingPriceFetcher.PriceContext prices) {}

    // 주식분할 반영 전이거나 시세 기준이 의심되는 전략을 뺀다 — 여기서 빠지면 저장돼 있던 PLANNED도 접수하지 않는다(개장·마감 공용)
    // 가격은 excludeBlocked가 조정이 늦은 시세의 보정을 맞춘 뒤에 읽는다
    private Screened screenSplits(List<BatchContext> contexts, LocalDate tradeDate, String batchLabel) throws InterruptedException {
        List<BatchContext> unblocked = splitGuard.excludeBlocked(contexts, tradeDate, batchLabel);
        TradingPriceFetcher.PriceContext prices = priceFetcher.loadPriceContext(unblocked, tradeDate);
        List<BatchContext> plannable = splitGuard.excludeAbnormalPrices(unblocked, prices, tradeDate);
        alertRemainingOrders(contexts.stream().filter(ctx -> !plannable.contains(ctx)).toList(), tradeDate, batchLabel);
        return new Screened(plannable, screenPrivacyBase(prices, plannable, tradeDate, batchLabel));
    }

    // 분할로 빠진 전략에 이미 낸 주문(개장 접수분 등)이 있으면 건수를 관리자에게 알린다 — 자동으로 취소하지 않는다. 조회·알림 실패가 배치를 막지 않는다
    private void alertRemainingOrders(List<BatchContext> excluded, LocalDate tradeDate, String batchLabel) {
        int sent = 0;
        int unsent = 0; // 저장만 되고 접수하지 않은 주문
        List<String> names = new ArrayList<>();
        try {
            for (BatchContext ctx : excluded) {
                List<Order> remaining = orderStore.findPlannedOrPlacedByCycleAndDate(ctx.currentCycle().id(), tradeDate);
                if (remaining.isEmpty()) continue;
                int planned = (int) remaining.stream().filter(order -> order.status() == OrderStatus.PLANNED).count();
                unsent += planned;
                sent += remaining.size() - planned;
                names.add(ctx.account().nickname() + " " + ctx.strategy().ticker());
            }
            if (names.isEmpty()) return;
            eventPublisher.publishEvent(new TradingErrorEvent("[주식분할 차단 전략의 남은 주문] 거래일 " + tradeDate + " " + batchLabel
                    + " — 증권사에 낸 주문 " + sent + "건, 미접수 " + unsent + "건. 자동으로 취소하지 않으니 확인하세요: " + names));
        } catch (RuntimeException e) {
            // 차단 사실은 SplitGuard가 이미 알렸다
            log.error("분할 차단 전략의 남은 주문 확인 실패 — 거래일 {} {}", tradeDate, batchLabel, e);
        }
    }

    // 지난 거래일 리포트가 끝나지 않은 전략은 그날 체결이 원장(cycle_position)에 없다. 낡은 원장으로 수량·예산을 잡지 않도록 계획에서 뺀다(fail-closed).
    // 재리포트(TradingBatchScheduler 매시 보정)가 그날을 끝내면 다음 배치부터 다시 계획한다
    private List<BatchContext> excludeUnreportedDays(List<BatchContext> contexts, LocalDate tradeDate) {
        if (contexts.isEmpty()) return contexts;
        Map<Boolean, List<BatchContext>> behind = splitByUnreported(contexts, tradeDate);
        List<BatchContext> excluded = behind.get(true);
        if (excluded.isEmpty()) return contexts;
        excluded.forEach(ctx -> batchGuard.notifySkipped(ctx, "지난 거래일 체결이 아직 장부에 반영되지 않아 이번 주문을 내지 않았습니다. 관리자가 확인 중입니다."));
        List<String> names = excluded.stream().map(ctx -> ctx.account().nickname() + " " + ctx.strategy().ticker()).toList();
        log.warn("지난 거래일 리포트 미완료 — 거래일 {} 계획 제외 {}", tradeDate, names);
        eventPublisher.publishEvent(new TradingErrorEvent("[리포트 미반영 전략 제외] 지난 거래일 마감 리포트가 끝나지 않아 거래일 "
                + tradeDate + " 배치에서 " + names.size() + "개 전략을 뺐습니다: " + names));
        return behind.get(false);
    }

    // true = tradeDate보다 앞선 미리포트 거래일이 있는 전략
    private Map<Boolean, List<BatchContext>> splitByUnreported(List<BatchContext> contexts, LocalDate tradeDate) {
        Set<UUID> unreported = batchRunStore.findUnreportedBefore(tradeDate).stream()
                .map(UnreportedDay::strategyId).collect(Collectors.toSet());
        return contexts.stream().collect(Collectors.partitioningBy(ctx -> unreported.contains(ctx.strategy().id())));
    }

    // 마감 리포트 대상 판정 — 리포트가 상태를 넘기는 활성 전략(VR·INFINITE)이거나 당일 리포트할 주문이 있는 전략(접수 단계의 마무리와 리포트 단계가 같은 기준을 쓴다)
    private boolean awaitsReport(BatchContext ctx, LocalDate today) {
        return CloseReportScope.reportsWithoutOrders(ctx.strategy())
                || CloseReportScope.awaitsCloseReport(ctx.strategy(), orderStore.findCurrentLedgerOrders(ctx.strategy().id(), today));
    }

    // 활성 전략이 접수할 게 없는 날의 마무리 — 리포트할 전략(정지 전략 포함)이 있으면 PLACED로 남겨 CLOSE_REPORT가 이어받게 한다
    private void finishWithoutPlacement(boolean reportPending, LocalDate today) {
        checkpoint(TradingBatchJob.CLOSE, today, reportPending ? TradingBatchPhase.PLACED : TradingBatchPhase.DONE);
    }

    // CLOSE_REPORT — 당일 접수 주문과 최신 cycle_position을 DB에서 재조립해 체결 조회·원장 기록·알림. 정상 실행·재시도·재기동 재개가 같은 경로다
    // notifyClose: 예약된 첫 실행만 장 마감 알림을 보낸다(재시도·재개는 이전 실행이 보냈다)
    // alertDeferred: 확정 종가가 없거나 분할 반영을 기다려 보류한 종목을 관리자에게 알린다 — 첫 실행은 스케줄러가 재조회를 예약하므로 알리지 않는다
    // 반환: 리포트를 끝내지 못한 종목(확정 종가 없음·주식분할 반영 대기·전략별 실패·지난 거래일 미리포트) — 비어 있지 않으면 DONE을 남기지 않아
    //       재조회 예약·매시 보정(TradingBatchScheduler.reconcile)·재기동 재개가 이어받는다
    public Set<StrategyTicker> reportClose(List<BatchContext> contexts, LocalDate today, boolean notifyClose, boolean alertDeferred) throws InterruptedException {
        Set<StrategyTicker> incomplete = new TreeSet<>();
        runState.track(() -> {
            // 리포트 대상: 당일 주문이 있거나 리포트가 상태를 넘기는 활성 전략(planAll과 같은 기준), 정지 전략은 주문이 있을 때만
            // (주문 없는 정지 전략에 0체결 스냅샷 방지). PRIVACY 기준 미수신·장중 신규 전략은 원래도 리포트하지 않는다
            // 접수가 끝나지 않은 날(PLACED 아님)은 증권사에 접수된 주문이 있는 전략만 — 계획·접수를 못 한 전략의 상태를 0체결로 넘기지 않는다
            TradingBatchPhase phase = batchRunStore.findPhase(TradingBatchJob.CLOSE, today).orElse(null);
            boolean placed = phase == TradingBatchPhase.PLACED;
            // 배치가 아예 돌지 않은 날도 행을 남긴다 — 리포트가 끝나지 않은 채 자정을 넘기면 스케줄러가 알리게
            if (phase == null) checkpoint(TradingBatchJob.CLOSE, today, TradingBatchPhase.STARTED);
            List<BatchContext> unreported = filterScheduledStart(contexts, today).stream()
                    .filter(ctx -> !batchRunStore.isReported(today, ctx.strategy().id()))
                    .toList();
            List<BatchContext> pending = unreported.stream()
                    .filter(ctx -> placed ? awaitsReport(ctx, today) : !reportableOrders(ctx.strategy().id(), today).isEmpty())
                    .toList();
            // 분할 전 원장에 분할 뒤 체결을 더하지 않는다 — 접수 주문이 없으면 그날을 건너뛰므로(PLACED로 붙잡지 않게) 미리포트 검사보다 먼저 뺀다
            List<BatchContext> converted = excludeSplitPending(pending, today, incomplete, alertDeferred);
            // 지난 거래일 체결이 빠진 원장 위에 오늘 스냅샷을 쌓거나 VR을 롤오버하지 않는다 — 지난 날이 끝난 뒤 이어서 리포트한다
            Map<Boolean, List<BatchContext>> behind = splitByUnreported(converted, today);
            List<BatchContext> targets = behind.get(false);
            behind.get(true).forEach(ctx -> {
                log.warn("[strategyId={}] 지난 거래일 리포트 미완료 — 거래일 {} 리포트를 미룹니다", ctx.strategy().id(), today);
                incomplete.add(ctx.strategy().ticker());
            });
            log.info("마감 리포트 — 대상 {}건 (전체 {}건)", targets.size(), contexts.size());

            // 장 마감 알림은 활성 전략을 접수한 날에만 — 정지 전략만 리포트하는 날은 보내지 않는다(예전 단일 배치와 같다)
            if (notifyClose && targets.stream().anyMatch(ctx -> ctx.strategy().isActive())) {
                marketEventNotifier.notifyMarketClose();
            }
            // 접수 도중 끊겨 결과를 모르는 주문만 남은 전략 — DONE을 남기면 관리자가 주문번호를 정정해도 리포트가 다시 돌지 않는다
            List<UUID> unresolved = placed ? List.of() : unreported.stream()
                    .filter(ctx -> !pending.contains(ctx))
                    .map(ctx -> ctx.strategy().id())
                    .filter(id -> orderStore.findCurrentLedgerOrders(id, today).stream().anyMatch(o -> o.status() == OrderStatus.SUBMITTING))
                    .toList();
            if (!unresolved.isEmpty()) {
                eventPublisher.publishEvent(new TradingErrorEvent("[접수 결과 불명 — 리포트 대기] 거래일 " + today + " strategyId=" + unresolved
                        + " — 증권사 확인 후 런북대로 정정하면 매시 정각 5분 리포트가 이어받습니다"));
            }

            runState.critical(() -> {
                if (!targets.isEmpty()) {
                    DeferredClose deferred = reportRebuilt(targets, today, notifyClose);
                    // 인증 실패·장애로 조회가 실패한 것과 봉이 아직 없는 것은 대응이 다르다 — 원인이 있으면 그대로 적는다
                    notifyDeferred(deferred.tickers(), deferred.failure() != null ? "확정 종가 조회 실패: " + deferred.failure() : "확정 종가 없음", alertDeferred);
                }
                // 남은 전략은 마커로 판정한다 — 마커까지 커밋된 뒤의 실패(사이클 재등록 등)는 원장 반영이 끝났으므로 다시 돌릴 게 없다
                targets.stream().filter(ctx -> !batchRunStore.isReported(today, ctx.strategy().id()))
                        .forEach(ctx -> incomplete.add(ctx.strategy().ticker()));
                if (incomplete.isEmpty() && unresolved.isEmpty()) {
                    checkpoint(TradingBatchJob.CLOSE, today, TradingBatchPhase.DONE);
                } else {
                    log.warn("마감 리포트 미완료 — 거래일 {}, 남은 종목 {}, 결과 불명 {}", today, incomplete, unresolved);
                }
                return null;
            });
        });
        return incomplete;
    }

    // 거래일이 분할일 이후인데 원장이 분할 전인 전략을 뺀다. 접수했거나 결과를 모르는 주문이 있으면 incomplete에 넣어 환산 뒤 이어서 리포트하고,
    // 없으면 그날은 원장 행 없이 건너뛴다(접수 주문이 없는 날은 미리포트로 세지 않으므로 환산하면 다음 배치부터 바로 이어진다)
    // 반대로 거래일이 분할 전인데 원장이 이미 환산됐으면 주문이 없어도 미룬다 — 관리자가 그날을 닫아야 끝난다
    private List<BatchContext> excludeSplitPending(List<BatchContext> pending, LocalDate today, Set<StrategyTicker> incomplete, boolean alertDeferred) {
        if (pending.isEmpty()) return pending;
        Map<StrategyTicker, List<UUID>> idsByTicker = pending.stream().collect(Collectors.groupingBy(ctx -> ctx.strategy().ticker(),
                TreeMap::new, Collectors.mapping(ctx -> ctx.strategy().id(), Collectors.toList())));
        // 종가를 읽기 전에 시세 보정을 지금 세션 기준으로 맞춘다. 새 분할을 찾아 등록할 수 있어 대기 조회보다 먼저다
        splitGuard.refreshPrices(idsByTicker.keySet());
        Set<UUID> excluded = new HashSet<>();
        Set<StrategyTicker> deferred = new TreeSet<>();
        Set<StrategyTicker> converted = new TreeSet<>();
        idsByTicker.forEach((ticker, ids) -> {
            try {
                Set<UUID> waiting = splitGuard.pendingAsOf(ticker, ids, today);
                Set<UUID> ahead = splitGuard.convertedAfter(ids, today);
                excluded.addAll(waiting);
                excluded.addAll(ahead);
                if (!ahead.isEmpty()) converted.add(ticker);
                if (waiting.stream().anyMatch(id -> hasSentOrder(id, today))) deferred.add(ticker);
            } catch (RuntimeException e) {
                // 어느 전략이 대기 중인지 모른다 — 건너뛰면 DONE이 될 수 있으므로 그 종목은 모두 미룬다
                log.error("{} 분할 반영 여부 확인 실패 — 거래일 {} 리포트를 미룹니다", ticker, today, e);
                excluded.addAll(ids);
                incomplete.add(ticker);
                notifyDeferred(Set.of(ticker), "분할 반영 여부 확인 실패: " + e.getMessage() + UNCANCELLED_NOTICE, alertDeferred);
            }
        });
        incomplete.addAll(deferred);
        incomplete.addAll(converted);
        notifyDeferred(deferred, "분할 반영 대기" + UNCANCELLED_NOTICE, alertDeferred);
        notifyDeferred(converted, "분할 전 거래일인데 원장이 이미 분할 뒤 기준" + UNCANCELLED_NOTICE, alertDeferred);
        excluded.forEach(id -> log.warn("[strategyId={}] 주식분할 반영 확인 전 — 거래일 {} 리포트에서 제외", id, today));
        return pending.stream().filter(ctx -> !excluded.contains(ctx.strategy().id())).toList();
    }

    // 증권사에 접수됐거나 접수 도중 끊겨 결과를 모르는 당일 주문이 있는지 — 체결이 있을 수 있다
    private boolean hasSentOrder(UUID strategyId, LocalDate today) {
        return orderStore.findCurrentLedgerOrders(strategyId, today).stream()
                .anyMatch(o -> o.isBrokerSubmitted() || o.status() == OrderStatus.SUBMITTING);
    }

    // 확정 종가가 없어 보류한 종목 + 조회 자체가 실패했다면 그 원인(봉이 없을 뿐이면 null)
    private record DeferredClose(Set<StrategyTicker> tickers, @Nullable String failure) {}

    // 보류한 종목 알림 — 첫 실행(alertDeferred=false)은 스케줄러가 재조회를 예약하므로 로그만 남긴다. 전략별 실패는 runSafely가 이미 알렸다
    private void notifyDeferred(Set<StrategyTicker> tickers, String reason, boolean alertDeferred) {
        if (tickers.isEmpty()) return;
        if (!alertDeferred) {
            log.info("{} {} — 재조회 예약", reason, tickers);
            return;
        }
        eventPublisher.publishEvent(new TradingErrorEvent(
                "[마감 리포트 보류] " + tickers + " " + reason + " — 매시 정각 5분에 리포트를 다시 시도합니다"));
    }

    // 접수 이후 상태를 재구성해 리포트 — 기준표·확정 종가는 대상 기준으로 조회(현재가 미조회)
    // 기준표는 접수 때와 같은 점검(PrivacyBaseGuard)을 알림 없이 다시 적용한다 — 로테이션 최소금액 판단에 쓴다
    // 분할 점검(screenPrivacyBase)은 하지 않는다: 여기서 쓰는 기준표 값은 사이클 시작금(달러)뿐이라 분할로 바뀌지 않는다
    // notifyUser: 전략별 실패를 사용자에게도 알린다 — 예약된 첫 실행만(재시도는 매시 돌아 관리자에게만)
    private DeferredClose reportRebuilt(List<BatchContext> targets, LocalDate today, boolean notifyUser) throws InterruptedException {
        List<StrategyTicker> tickers = targets.stream().map(ctx -> ctx.strategy().ticker()).distinct().toList();
        PrivacyTradeBase loaded = priceFetcher.privacyBaseFor(targets, today);
        PrivacyTradeBase privacyBase = privacyBaseGuard.usable(loaded) ? loaded : null;
        TradingPriceFetcher.ClosingPrices closing = priceFetcher.fetchClosingPrices(tickers, today);
        Set<StrategyTicker> deferred = reportAll(rebuildPlacedStates(targets, privacyBase, today, notifyUser), closing.closes(), today, notifyUser);
        return new DeferredClose(deferred, deferred.isEmpty() ? null : closing.failure());
    }

    // 끝난 사이클의 주문은 뺀다 — 전량 인출로 같은 날 새 사이클이 열렸으면 옛 사이클의 늦은 체결이 새 사이클 원장에 섞인다
    // 당일 접수된 적 있는 주문(externalOrderId 보유) — 수동 체결 보정 행(UNKNOWN_LEG)은 포지션을 직접 기록했으므로 제외
    private List<Order> reportableOrders(UUID strategyId, LocalDate today) {
        return orderStore.findCurrentLedgerOrders(strategyId, today).stream()
                .filter(Order::isBrokerSubmitted)
                .toList();
    }

    // 접수 이후 리포트 단계 상태 재구성 — 사전 잔고는 최신 cycle_position, 전략별 실패는 격리
    private List<CyclePlacedState> rebuildPlacedStates(List<BatchContext> targets, PrivacyTradeBase privacyBase, LocalDate today, boolean notifyUser) throws InterruptedException {
        List<CyclePlacedState> placedStates = new ArrayList<>();
        for (BatchContext ctx : targets) {
            batchGuard.runSafely("리포트 준비", ctx, notifyUser, () -> placedStates.add(new CyclePlacedState(
                    new TradingCandidatePlanner.CycleState(ctx,
                            balanceLoader.loadPositionOrThrow(ctx.strategy()).toBalance(),
                            PlanState.NONE, null,
                            privacyBase), // PRIVACY 외 전략은 CycleState가 비운다
                    // PLACED만 보면 체결 기록(markFilledOrders) 후 포지션 저장 전에 중단된 전략의 주문이 빠져
                    // 체결 없는 포지션이 저장된다 — 상태 무관 당일 접수분을 다시 넘긴다(체결 반영은 브로커 체결 내역 기준이라 재기록 무해)
                    reportableOrders(ctx.strategy().id(), today))));
        }
        return placedStates;
    }

    // 전략별: BUY 가격 보정 후 PLANNED → 증권사 접수 (실패 사이클은 격리)
    // 계좌 사이는 병렬, 같은 계좌 안은 Strategy.PLACEMENT_ORDER(P → 무한매수법 → VR → DCA → 등록순)대로 차례로 접수한다
    // — 예수금·보유 수량이 모자라면 앞선 전략이 먼저 접수되도록 순서를 고정한다
    private void placeAll(List<TradingCandidatePlanner.CycleState> states, LocalDate today) throws InterruptedException {
        // groupKey=계좌 id — 계좌당 태스크 1개라 계좌 안은 순차, 다른 계좌는 완전 병렬
        List<TradingParallelRunner.Task<Void>> tasks = byAccountInPlacementOrder(states).entrySet().stream()
                .map(entry -> new TradingParallelRunner.Task<Void>(entry.getKey(), () -> {
                    for (TradingCandidatePlanner.CycleState state : entry.getValue()) {
                        placeOne(state, today);
                    }
                    return Optional.empty();
                }))
                .toList();
        parallelRunner.runAll(tasks);
    }

    // 계좌별로 묶고 계좌 안은 Strategy.PLACEMENT_ORDER로 정렬 — 마감 접수(placeAll)의 계좌당 태스크 구성용
    private static Map<UUID, List<TradingCandidatePlanner.CycleState>> byAccountInPlacementOrder(List<TradingCandidatePlanner.CycleState> states) {
        return inPlacementOrder(states).stream()
                .collect(Collectors.groupingBy(state -> state.ctx().account().id(), LinkedHashMap::new, Collectors.toList()));
    }

    // 전체를 Strategy.PLACEMENT_ORDER로 정렬 — 같은 계좌 전략끼리의 순서가 접수 순서가 된다(개장·마감 접수 공용)
    private static List<TradingCandidatePlanner.CycleState> inPlacementOrder(List<TradingCandidatePlanner.CycleState> states) {
        return states.stream()
                .sorted(Comparator.comparing((TradingCandidatePlanner.CycleState state) -> state.ctx().strategy(), Strategy.PLACEMENT_ORDER))
                .toList();
    }

    // 한 전략 접수 — 실패는 그 전략만 격리하고 같은 계좌의 다음 전략은 이어서 접수한다
    private void placeOne(TradingCandidatePlanner.CycleState state, LocalDate today) throws InterruptedException {
        batchGuard.runSafely("증권사 접수", state.ctx(), () -> {
            orderExecutor.placeOrders(today,
                    state.ctx().account(), state.ctx().currentCycle(),
                    state.startPrice(), state.planState(), state.ctx().strategy());
            return null;
        });
    }

    // 전략별: 체결 조회 + 이력 저장 + 알림 (실패 사이클은 격리, 계좌별 동시 상한 내 병렬 실행)
    // 확정 종가가 없는 종목의 전략은 리포터에 넘기지 않는다(종가 없는 스냅샷·리포트 마커 방지) — 반환은 보류한 종목
    private Set<StrategyTicker> reportAll(List<CyclePlacedState> placedStates, Map<StrategyTicker, BigDecimal> closingPrices, LocalDate today, boolean notifyUser) throws InterruptedException {
        Map<Boolean, List<CyclePlacedState>> byClose = placedStates.stream()
                .collect(Collectors.partitioningBy(ps -> closingPrices.containsKey(ps.state().ctx().strategy().ticker())));
        Set<StrategyTicker> deferred = new TreeSet<>();
        for (CyclePlacedState ps : byClose.get(false)) {
            log.warn("[strategyId={}] 확정 종가 없음 — 마감 리포트를 미룹니다", ps.state().ctx().strategy().id());
            deferred.add(ps.state().ctx().strategy().ticker());
        }
        List<TradingParallelRunner.Task<Void>> tasks = byClose.get(true).stream()
                .map(ps -> new TradingParallelRunner.Task<Void>(
                        ps.state().ctx().account().id(),
                        () -> batchGuard.runSafely("체결 리포트", ps.state().ctx(), notifyUser, () -> reportFailureMessage(today, ps.state().ctx()), () -> {
                            // 계획 시점 잔고는 메모리에 오래 남아 그 사이 append된 스냅샷(투자금 추가·수동 보정)을 덮어쓰므로 최신 행으로 재조회
                            // ponytail: 재조회~스냅샷 저장 사이에 브로커 호출(미체결 취소·체결 조회)로 수 초 창이 있다. 투자금 추가·인출(CapitalLedgerService)·수동 체결 보정(ManualTradeCorrectionService)·시드 수정은 이 구간을 덮는 창(마감 10분 뒤 = 리포트 10분 전 ~ 리포트 마커)에 거절한다.
                            // 그 창에 원장이 바뀌면(주식분할 반영, 창 검사를 지난 투자금 조정) 저장을 거절하도록 읽은 행을 함께 넘긴다 — 10분 뒤 재시도(그 뒤 매시 보정)가 다시 계산한다
                            CyclePosition readPosition = cyclePositionStore.findLatestOne(ps.state().ctx().currentCycle().id()).orElse(null);
                            AccountBalance reportBalance = readPosition == null ? ps.state().balance() : readPosition.toBalance();
                            reporter.recordAndNotify(today, ps.state().ctx(), reportBalance,
                                    closingPrices.get(ps.state().ctx().strategy().ticker()),
                                    ps.mainOrders(), ps.state().privacyBase(), readPosition);
                            return null;
                        })))
                .toList();
        parallelRunner.runAll(tasks);
        return deferred;
    }

    // 원장 저장(리포트 마커 커밋) 뒤의 실패면 결산은 끝났다고 알린다 — 마커를 읽지 못하면 단정하지 않고 기본 문구를 쓴다
    // 분할을 반영하면서 닫은 날은 마커가 있어도 체결이 원장에 없으므로 먼저 가른다
    private String reportFailureMessage(LocalDate today, BatchContext ctx) {
        try {
            if (!splitGuard.convertedAfter(List.of(ctx.strategy().id()), today).isEmpty()) {
                return "주식분할을 먼저 반영해 이 거래일의 체결을 원장에 기록하지 않았습니다. 관리자가 확인 중입니다.";
            }
            if (batchRunStore.isReported(today, ctx.strategy().id())) return "결산은 끝났지만 후속 처리에서 오류가 발생했습니다. 관리자가 확인 중입니다.";
        } catch (RuntimeException e) {
            log.warn("[strategyId={}] 리포트 마커 조회 실패: {}", ctx.strategy().id(), e.getMessage());
        }
        return TradingBatchGuard.stageFailureMessage("체결 리포트");
    }

    // OPEN_PLACE — 개장 시각(예약 발화·재개·수동 실행)에 호출된다. 기다리지 않고 바로 계획·접수한다(06 T3: 22:00 발화 후 개장까지 자던 대기를 예약으로 옮김)
    public void placeOpen(List<BatchContext> contexts, LocalDate tradeDate) throws InterruptedException {
        runState.track(() -> runOpenPlace(contexts, tradeDate));
    }

    private void runOpenPlace(List<BatchContext> contexts, LocalDate tradeDate) throws InterruptedException {
        // 시작 기록 — 같은 날짜 이전 실행(관리자 수동 실행 등)이 남긴 DONE을 덮어써, 이 배치가 중단되면 재개 대상이 되게 한다
        checkpoint(TradingBatchJob.OPEN, tradeDate, TradingBatchPhase.STARTED);
        // 조기 반환도 DONE 기록 — "체크포인트 행 없음 = 미실행"이 성립해야 재개 판정이 예약 누락을 구분한다
        if (contexts.isEmpty()) {
            checkpoint(TradingBatchJob.OPEN, tradeDate, TradingBatchPhase.DONE);
            return;
        }
        log.info("개장 order 생성 + INFINITE 지정가 매도 선접수 시작 — 거래일 {}", tradeDate);

        if (!isMarketOpen(tradeDate)) {
            checkpoint(TradingBatchJob.OPEN, tradeDate, TradingBatchPhase.DONE);
            return;
        }

        // 시작예정일 미도래 사이클 제외, 지난 거래일 체결이 원장에 없는 전략 제외(같은 날 밤 보류 리포트가 아직 재시도 중일 수 있다)
        List<BatchContext> started = excludeUnreportedDays(filterScheduledStart(contexts, tradeDate), tradeDate);
        if (started.isEmpty()) {
            checkpoint(TradingBatchJob.OPEN, tradeDate, TradingBatchPhase.DONE);
            return;
        }

        // 분할 검사 + 가격 스냅샷·PRIVACY 기준 매매표 일괄 조회 (개장 시점, 그 거래일 기준)
        Screened screened = screenSplits(started, tradeDate, "개장 배치");
        if (screened.contexts().isEmpty()) {
            checkpoint(TradingBatchJob.OPEN, tradeDate, TradingBatchPhase.DONE);
            return;
        }
        TradingPriceFetcher.PriceContext priceCtx = screened.prices();
        privacyBaseGuard.warnLowSellPrices(priceCtx.privacyBase(), priceCtx.privacyPrevClose(), tradeDate); // 개장 배치에서만 확인한다(재실행하면 다시 알린다)

        // 개장 알림·계획·예산 배정·AT_OPEN 접수 — 임계구역
        runState.critical(() -> {
            checkpoint(TradingBatchJob.OPEN, tradeDate, TradingBatchPhase.PLACING);
            marketEventNotifier.notifyMarketOpen();
            planAndPlaceAtOpen(screened.contexts(), tradeDate, priceCtx);
            log.info("개장 order 생성 + INFINITE 지정가 매도 선접수 완료");
            checkpoint(TradingBatchJob.OPEN, tradeDate, TradingBatchPhase.DONE);
            return null;
        });
    }

    // 후보를 모두 수집한 뒤 계좌별 BUY 예산을 배정하고 AT_OPEN 주문만 선접수
    // AT_CLOSE는 여기서 생성하지 않는다 — 캡(BuyOrderPriceCapper)이 개장 시점 가격으로 고정돼 마감 접수 시점까지
    // 재평가되지 않는 stale-cap 문제를 막기 위해, AT_CLOSE 계산·캡·예산배정·접수는 close 스케쥴러가 전담한다
    private void planAndPlaceAtOpen(List<BatchContext> contexts, LocalDate tradeDate, TradingPriceFetcher.PriceContext priceCtx) throws InterruptedException {
        List<TradingCandidatePlanner.CyclePlanCandidate> candidates =
                candidatePlanner.collectOpenCandidates(contexts, priceCtx.startPriceSnapshots(), priceCtx.privacyBase(), tradeDate);

        TradingCandidatePlanner.SaveAllocationResult result = candidatePlanner.saveAllocatedOrders(candidates, tradeDate);
        // 계획 상태(planState)·시작가까지 담긴 CycleState 그대로 접수 단계로 전달 — BatchContext만 넘기면
        // VR 등 전략별 capBuyOrders()에 필요한 상태가 유실된다 (planAll()과 동일 패턴)
        List<TradingCandidatePlanner.CycleState> placeableStates = candidates.stream()
                .filter(candidate -> candidate.hasExistingOrders()
                        || result.savedContexts().contains(candidate.state().ctx()))
                .map(TradingCandidatePlanner.CyclePlanCandidate::state)
                .toList();
        if (placeableStates.isEmpty()) return;

        // 전체를 한 스레드에서 차례로 접수한다 — PLACEMENT_ORDER 정렬 한 번으로 계좌 안 순서가 마감 접수와 같아진다
        for (TradingCandidatePlanner.CycleState state : inPlacementOrder(placeableStates)) {
            batchGuard.runSafely("개장 주문 접수", state.ctx(), () -> {
                // 개장 시점에는 AT_OPEN 슬롯의 PLANNED 주문만 즉시 증권사에 접수한다 — BUY cap 보정은 orderExecutor가 AT_OPEN 스코프로 적용
                orderExecutor.placeAtOpenOrders(tradeDate, state.ctx().account(), state.ctx().currentCycle(),
                        state.startPrice(), state.planState(), state.ctx().strategy());
                return null;
            });
        }
    }

    // 체크포인트 기록 — 실패해도 배치는 계속(재개 판정만 부정확해짐), 관리자 알림
    private void checkpoint(TradingBatchJob job, LocalDate tradeDate, TradingBatchPhase phase) {
        try {
            batchRunStore.recordPhase(job, tradeDate, phase);
        } catch (RuntimeException e) {
            log.warn("[{}] 배치 체크포인트 {} 기록 실패: {}", job.lockName(), phase, e.getMessage());
            eventPublisher.publishEvent(new TradingErrorEvent(
                    "[체크포인트] " + job.lockName() + " " + phase + " 기록 실패 — 재기동 시 재개 판정이 부정확할 수 있음"));
        }
    }

    // false 반환 시 알림 발송 후 배치에서 조기 반환
    private boolean isMarketOpen(LocalDate today) {
        boolean open = marketCalendarPort.isMarketOpen(today);
        log.info("시장 개장 여부: {}", open);
        if (!open) {
            log.info("휴장일 — 매매 건너뜀");
            eventPublisher.publishEvent(new MarketHolidayEvent());
        }
        return open;
    }

    // 신규 주문 계획 전 PRIVACY 기준표 장전 점검 — 이슈면 기준표를 비워 PRIVACY 신규 주문만 막고 기존 주문 처리는 유지
    // (마감 리포트 reportClose는 이미 접수된 주문의 기록이라 알림 없는 usable()로 같은 판단만 다시 한다)
    private TradingPriceFetcher.PriceContext screenPrivacyBase(TradingPriceFetcher.PriceContext priceCtx, List<BatchContext> contexts, LocalDate tradeDate, String batchLabel) {
        boolean required = contexts.stream().anyMatch(ctx -> ctx.strategy().requiresPrivacyBase());
        // 가격 조회 뒤 PRIVACY 전략이 모두 빠졌으면 기준표를 점검하지 않는다
        PrivacyTradeBase base = privacyBaseGuard.screen(required ? priceCtx.privacyBase() : null, required, tradeDate, batchLabel);
        return priceCtx.withPrivacyBase(splitGuard.screenPrivacyBase(base, tradeDate, priceCtx.confirmedPrivacyPrevClose())); // 분할 직후면 분할 뒤 값인지도 본다
    }

    // 시작예정일 미도래 사이클 제외 — tradeDate가 startDate 이후일 때만 집행 (tradeDate > startDate)
    private List<BatchContext> filterScheduledStart(List<BatchContext> contexts, LocalDate tradeDate) {
        return contexts.stream().filter(ctx -> {
            boolean started = ctx.currentCycle().hasStartedBy(tradeDate);
            if (!started) log.info("[strategyId={}] 시작예정일 미도래 skip (startDate={}, tradeDate={})",
                    ctx.strategy().id(), ctx.currentCycle().startDate(), tradeDate);
            return started;
        }).toList();
    }

}
