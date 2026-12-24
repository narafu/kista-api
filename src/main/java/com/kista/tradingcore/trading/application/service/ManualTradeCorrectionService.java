package com.kista.tradingcore.trading.application.service;
import java.util.NoSuchElementException;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.application.service.SessionTradeDates;
import com.kista.tradingcore.trading.application.service.support.CycleCloser;
import com.kista.tradingcore.trading.application.service.support.SelectionChain;

import com.kista.tradingcore.trading.application.event.CycleCompletedEvent;
import com.kista.tradingcore.trading.application.event.StrategyCapitalChangedEvent;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.shared.kernel.Quantities;
import com.kista.tradingcore.trading.domain.model.ManualTradeCorrectionCommand;
import com.kista.tradingcore.trading.domain.model.ManualTradeCorrectionResult;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

// 관리자 수동 체결 보정 — fills 순서대로 orders/cycle_position/cycle 종료를 원자적으로 반영
@Slf4j
@Service
@NamedInterface("api")
@RequiredArgsConstructor
@Transactional
public class ManualTradeCorrectionService {

    private final AccountPort accountPort;
    private final StrategyStore strategyStore;
    private final StrategyCycleStore strategyCycleStore;
    private final CyclePositionStore cyclePositionStore;
    private final OrderStore orderStore;
    private final TradingBatchRunStore batchRunStore; // 마감 리포트 완료 여부
    private final MarketCalendarPort marketCalendarPort; // 실제 마감 리포트 시각
    private final Clock clock;
    private final ApplicationEventPublisher eventPublisher; // 사이클 종료 시 사용자 알림 — 커밋 후 이벤트로 위임

    public ManualTradeCorrectionResult correctManualFills(ManualTradeCorrectionCommand command) {
        SelectionChain.Selection sel = SelectionChain.resolveAndValidate(
                accountPort, strategyStore, command.accountId(), command.strategyId(), command.userId());
        Account account = sel.account();
        Strategy strategy = sel.strategy();
        strategy.requireNotArchived(); // 보관 전략은 체결 보정 불가
        StrategyCycle expected = strategyCycleStore.requireLatestByStrategyId(strategy.id());
        // 사이클 행 잠금 — 동시에 들어온 같은 보정(원 요청 + 재시도)이 중복 검사를 함께 통과하지 않도록 직렬화
        strategyCycleStore.lockForUpdate(expected.id());
        // 잠금 뒤 재조회 — 기다리는 동안 다른 보정·마감 리포트·VR 롤오버가 사이클을 닫았으면 닫힌 사이클에 체결을 더하지 않는다
        StrategyCycle currentCycle = strategyCycleStore.requireLatestByStrategyId(strategy.id());
        if (!currentCycle.id().equals(expected.id())) {
            throw new IllegalStateException("진행 중인 사이클이 바뀌어 수동 체결을 보정할 수 없습니다.");
        }
        if (currentCycle.isEnded()) {
            throw new IllegalStateException("이미 종료된 사이클은 수동 체결 보정을 지원하지 않습니다.");
        }
        rejectTradeDatesOutsideCycle(command, currentCycle);
        rejectDuringReportWindow(account, strategy);
        rejectDuplicateFills(command, currentCycle);
        rejectUnidentifiedFillsBeforeReport(command, account, strategy);
        CyclePosition latest = cyclePositionStore.findLatestOne(currentCycle.id())
                .orElseThrow(() -> new NoSuchElementException("최신 포지션 이력이 없습니다: cycleId=" + currentCycle.id()));

        AccountBalance balance = latest.toBalance();
        boolean endsCycleOnLiquidation = strategy.type().capability().endsCycleOnLiquidation();
        Strategy updatedStrategy = strategy;
        boolean cycleEnded = false;
        List<Order> manualOrders = new ArrayList<>();

        for (int i = 0; i < command.fills().size(); i++) {
            ManualTradeCorrectionCommand.Fill fill = command.fills().get(i);
            boolean isLastFill = i == command.fills().size() - 1;

            // fill 1건 반영: 검증 → FILLED 주문 이력 → 잔고 재계산 → 포지션 스냅샷
            validateQuantity(fill);
            validateSellQuantity(fill, balance);
            manualOrders.add(toManualOrder(fill, account, currentCycle, strategy));
            balance = applyFillAndSnapshot(fill, balance, currentCycle);

            // 청산이 발생하면 즉시 사이클 종료 + 안전하게 PAUSED 고정 — VR처럼 청산에도 사이클을 유지하는 전략은 제외
            // (VR 사이클을 닫으면 재개가 재오픈하지 않아 좀비 사이클로 영구 정지된다)
            if (!balance.hasHoldings() && endsCycleOnLiquidation) {
                if (!isLastFill) {
                    throw new IllegalArgumentException("청산 이후 추가 체결은 같은 요청에서 처리할 수 없습니다.");
                }
                rejectClosingWithUnsettledOrders(strategy, currentCycle);
                updatedStrategy = CycleCloser.closeIfExhausted(strategyCycleStore, strategyStore,
                        updatedStrategy, currentCycle, balance, fill.tradeDate()).strategy();
                cycleEnded = true;
            }
        }

        if (cycleEnded) {
            eventPublisher.publishEvent(new CycleCompletedEvent(command.userId(), account.id(), account.nickname(),
                    updatedStrategy.type(), updatedStrategy.ticker(), updatedStrategy.cycleRestart(), true));
        }
        orderStore.saveAll(manualOrders);
        eventPublisher.publishEvent(new StrategyCapitalChangedEvent(command.userId())); // FILLED 주문·스냅샷 추가 — stats 캐시 무효화

        // trading 쪽 처리 로그 — 관리자 감사 기록(AdminTradeCorrectionService.auditLogStore, 같은 트랜잭션)과 별개로 운영 로그에도 남긴다
        log.info("[strategyId={}] [accountId={}] [userId={}] 수동 체결 보정 처리: fillCount={}, holdings={}, cycleEnded={}",
                strategy.id(), account.id(), command.userId(), command.fills().size(), balance.holdings(), cycleEnded);

        return buildResult(account, strategy, command, balance, updatedStrategy, cycleEnded);
    }

    // 체결일 범위 — 아직 오지 않은 거래일 체결과 현재 사이클 시작일 이전 체결은 이 사이클 원장에 넣지 않는다
    // 이전 사이클 체결을 현재 사이클 포지션에 더하면 평단·보유가 어긋나고, 오지 않은 날짜는 마감 리포트·중복 검사 기준을 비켜 간다.
    // 시작일 당일 체결은 이전 사이클 것인지 날짜만으로 가릴 수 없어 받는다(관리자가 확인한다)
    private void rejectTradeDatesOutsideCycle(ManualTradeCorrectionCommand command, StrategyCycle currentCycle) {
        LocalDate latestTradeDate = SessionTradeDates.tradeDateCandidates(ZonedDateTime.now(clock)).getLast(); // 진행 중 세션의 거래일은 오늘 또는 내일
        for (ManualTradeCorrectionCommand.Fill fill : command.fills()) {
            if (fill.tradeDate().isAfter(latestTradeDate)) {
                throw new IllegalArgumentException("아직 오지 않은 거래일(미래 날짜)의 체결은 보정할 수 없습니다.");
            }
            if (fill.tradeDate().isBefore(currentCycle.startDate())) {
                throw new IllegalArgumentException("현재 사이클 시작일 이전의 체결은 보정할 수 없습니다.");
            }
        }
    }

    // 마감 리포트 창(오늘 postClose 이후 ~ 리포트 마커 전) 거절 — 리포트는 postClose 이후 읽은 최신 포지션 잔고에 브로커 호출(수 초) 뒤 체결을 반영해 새 행을 append하므로,
    // 그 사이 append한 보정 스냅샷은 무시된다. 같은 기준: CapitalLedgerService#requireOutsideReportWindow
    private void rejectDuringReportWindow(Account account, Strategy strategy) {
        // 창 판정과 리포트 대상 판정은 마감 배치와 같은 기준(CloseReportScope)
        if (CloseReportScope.inReportWindow(strategy, clock, batchRunStore, orderStore, marketCalendarPort)) {
            throw new IllegalStateException("마감 리포트가 끝나기 전에는 수동 체결 보정을 할 수 없습니다.");
        }
    }

    // 원장에 반영되지 않은 주문이 있으면 사이클을 끝내는 보정 거절 — 종료된 사이클의 주문은 마감 리포트가 집계하지 않아 체결이 원장에서 빠진다
    // 리포트가 끝난 거래일은 다시 집계하지 않으므로 보지 않는다(접수 결과를 뒤늦게 PLACED로 정정한 날의 보정을 막지 않는다)
    private void rejectClosingWithUnsettledOrders(Strategy strategy, StrategyCycle currentCycle) {
        boolean unsettled = SessionTradeDates.tradeDateCandidates(ZonedDateTime.now(clock)).stream()
                .filter(date -> !batchRunStore.isReported(date, strategy.id()))
                .flatMap(date -> orderStore.findByStrategyId(strategy.id(), date, date).stream())
                .anyMatch(o -> currentCycle.id().equals(o.strategyCycleId()) && o.isStrategyOrder() && mayHaveUnsettledFill(o));
        if (unsettled) {
            throw new IllegalStateException("원장에 반영되지 않은 주문이 있어 사이클을 종료하는 보정을 할 수 없습니다. "
                    + "전략을 일시정지해 미체결 주문을 정리하거나, 그래도 남으면 그 거래일의 마감 리포트가 끝난 뒤 다시 시도해야 합니다. "
                    + "접수 결과가 확인되지 않은 주문은 먼저 접수 결과를 정정해야 합니다.");
        }
    }

    // 살아 있는 주문이거나, 취소됐지만 부분 체결이 있거나 확인되지 않은(null) 주문
    private static boolean mayHaveUnsettledFill(Order order) {
        return switch (order.status()) {
            case PLANNED, SUBMITTING, PLACED -> true;
            case CANCELLED -> order.externalOrderId() != null
                    && (order.filledQuantity() == null || order.filledQuantity().signum() > 0);
            case FILLED, PARTIALLY_FILLED, FAILED -> false;
        };
    }

    // 같은 체결 재반영 방지 — 타임아웃 후 재요청 등으로 cycle_position·orders가 이중 반영되지 않게 한다
    // 증권사 주문번호는 일자별 채번이라 (거래일, 주문번호)로 판정, externalOrderId가 없는 fill은 식별 수단이 없어 검사하지 않는다
    private void rejectDuplicateFills(ManualTradeCorrectionCommand command, StrategyCycle currentCycle) {
        List<ManualTradeCorrectionCommand.Fill> identified = command.fills().stream()
                .filter(f -> f.externalOrderId() != null && !f.externalOrderId().isBlank())
                .toList();
        long distinctKeys = identified.stream().map(f -> f.tradeDate() + "|" + f.externalOrderId()).distinct().count();
        if (distinctKeys != identified.size()) {
            throw new IllegalArgumentException("같은 요청에 중복된 증권사 주문번호가 있습니다.");
        }
        if (identified.stream().anyMatch(f -> orderStore.existsByStrategyCycleIdAndTradeDateAndExternalOrderId(
                currentCycle.id(), f.tradeDate(), f.externalOrderId()))) {
            throw new IllegalArgumentException("이미 반영된 증권사 주문번호가 포함돼 있습니다.");
        }
    }

    // 마감 리포트 전 거래일의 우리 주문 체결을 주문번호 없이 보정하면 리포트가 같은 체결을 다시 더해 이중 반영된다
    // 번호가 있으면 리포트가 집계하지 않는 외부 매매거나 rejectDuplicateFills가 막는다
    // 오늘(KST) 이후 거래일만 — 어제 이전이 미리포트면 rejectDuringReportWindow가 먼저 거절하므로 여기 오면 리포트가 끝난 날이다
    // 재리포트가 계속 실패해 런북으로 마커를 넣은 날의 체결은 번호를 넣으면 중복 검사에 걸리므로 번호 없는 보정을 막지 않는다
    private void rejectUnidentifiedFillsBeforeReport(ManualTradeCorrectionCommand command, Account account, Strategy strategy) {
        LocalDate reportableFrom = LocalDate.now(clock);
        Set<LocalDate> dates = command.fills().stream()
                .filter(f -> f.externalOrderId() == null || f.externalOrderId().isBlank())
                .map(ManualTradeCorrectionCommand.Fill::tradeDate)
                .filter(d -> !d.isBefore(reportableFrom))
                .collect(Collectors.toCollection(TreeSet::new));
        for (LocalDate date : dates) {
            if (batchRunStore.isReported(date, strategy.id())) continue;
            // 수동 보정 행(UNKNOWN_LEG)은 전략 주문이 아니므로 제외
            boolean hasStrategyOrder = orderStore.findByStrategyId(strategy.id(), date, date).stream()
                    .anyMatch(Order::isStrategyOrder);
            if (hasStrategyOrder) {
                throw new IllegalArgumentException("마감 리포트 전인 거래일의 체결은 증권사 주문번호를 함께 입력해야 합니다.");
            }
        }
    }

    // 수량 단위 검증 — 정수 주 (원장 normalize 기준)
    private static void validateQuantity(ManualTradeCorrectionCommand.Fill fill) {
        if (Quantities.normalize(fill.quantity()).scale() > 0) {
            throw new IllegalArgumentException("주식 체결 수량은 정수여야 합니다.");
        }
    }

    // SELL 수량이 현재 holdings를 초과하는지 검증
    private static void validateSellQuantity(ManualTradeCorrectionCommand.Fill fill, AccountBalance balance) {
        if (fill.direction() == OrderDirection.SELL && fill.quantity().compareTo(balance.holdings()) > 0) {
            throw new IllegalArgumentException("매도 수량이 현재 보유 수량을 초과합니다.");
        }
    }

    // 수동 체결 1건을 FILLED 주문 이력으로 변환
    private static Order toManualOrder(ManualTradeCorrectionCommand.Fill fill, Account account,
                                       StrategyCycle currentCycle, Strategy strategy) {
        return Order.filledManual(account.id(), currentCycle.id(), fill.tradeDate(),
                strategy.ticker(), OrderTiming.AT_CLOSE, fill.direction(),
                fill.quantity(), fill.price(), fill.externalOrderId());
    }

    // 체결 반영 후 잔고 재계산 + cycle_position 스냅샷 append
    private AccountBalance applyFillAndSnapshot(ManualTradeCorrectionCommand.Fill fill, AccountBalance balance,
                                                StrategyCycle currentCycle) {
        // 소수 수량을 쓰므로 브로커 Execution(int) 대신 원장 Fill을 직접 만든다
        AccountBalance updated = balance.applyExecutions(List.of(ExecutionFillMapper.of(
                fill.direction(), fill.quantity(), fill.price().multiply(fill.quantity()))));
        // 실제 체결 기록이라 거절하지 않는다 — 음수는 원장에 없는 입금·매도가 있다는 신호이고, 응답 finalDeposit으로도 드러난다
        if (updated.deposit().signum() < 0) {
            log.warn("[strategyId={}] 수동 체결 보정으로 장부 예수금이 음수가 됩니다: deposit={}", currentCycle.strategyId(), updated.deposit());
        }
        cyclePositionStore.save(CyclePosition.tradeSnapshot(currentCycle.id(), updated, fill.price()));
        return updated;
    }

    private ManualTradeCorrectionResult buildResult(Account account, Strategy strategy,
                                                     ManualTradeCorrectionCommand command, AccountBalance balance,
                                                     Strategy updatedStrategy, boolean cycleEnded) {
        return new ManualTradeCorrectionResult(
                command.userId(), account.id(), strategy.id(),
                command.fills().size(), balance.holdings(), balance.avgPrice(), balance.deposit(),
                updatedStrategy.status(), cycleEnded,
                cycleEnded ? command.fills().getLast().tradeDate() : null);
    }
}
