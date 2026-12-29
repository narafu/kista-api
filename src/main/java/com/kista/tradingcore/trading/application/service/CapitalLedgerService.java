package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.calendar.application.service.SessionTradeDates;
import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.service.kind.CapitalAdjustment;
import com.kista.tradingcore.trading.application.service.kind.StrategyKinds;
import com.kista.tradingcore.trading.application.service.support.OwnedStrategy;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.DepositAmounts;
import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import com.kista.tradingcore.trading.domain.model.InjectCapitalCommand;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.WithdrawCapitalCommand;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.annotation.Transactional;

import com.kista.tradingcore.trading.application.event.StrategyCapitalChangedEvent;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

// 진행 중 사이클 투자금 추가·인출(전 전략, 예수금·주식) — 같은 사이클 잠금 로직을 공유한다. 인출은 장부만 차감하고 반영은 다음 주문 계산부터다(INFINITE unitAmount·PRIVACY multiple 감소, 넘친 보유분은 adjustBuyQuantities가 매수를 줄여 흡수하며 강제 매도는 없음).
// 사이클은 유지하고 최신 포지션 행을 in-place 갱신(append하면 리버스 판정·별점가·이력이 왜곡), startAmount에 원가 기준 원금 변화(예수금 + 주식 단가/평단 × 수량)를 더하거나 뺀다 (브로커 호출·주문 취소 없음)
// VR도 새 사이클을 열지 않는다 — 사이클 VR 상세의 V만 같은 트랜잭션에서 고친다(주식 추가 V += N×현재가, 주식 인출 V × 남은/기존 수량, 현금만이면 V 그대로)
// 예외: 무한매수 보유를 모두 인출하면(보유 > 0 → 0) 같은 트랜잭션에서 사이클을 끝낸다(종료 원장 = 인출 뒤 예수금). 새 사이클은 커밋 뒤 CapitalAdjustmentService가 연다(decisions.md)
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class CapitalLedgerService {

    private static final String NO_ACTIVE_CYCLE = "진행 중인 사이클이 없어 투자금을 추가할 수 없습니다.";
    private static final String NO_ACTIVE_CYCLE_WITHDRAW = "진행 중인 사이클이 없어 투자금을 인출할 수 없습니다.";
    private static final String CYCLE_CHANGED = "진행 중인 사이클이 방금 바뀌어 처리하지 못했습니다. 다시 시도하면 됩니다.";
    private static final String REPORT_WINDOW = "마감 리포트가 끝나기 전에는 투자금을 추가할 수 없습니다.";
    private static final String REPORT_WINDOW_WITHDRAW = "마감 리포트가 끝나기 전에는 투자금을 인출할 수 없습니다.";
    private static final String PENDING_ORDERS_FULL_WITHDRAW = "체결 전 주문이 있어 보유 주식을 모두 인출할 수 없습니다. 주문을 취소하거나 마감 리포트가 끝난 뒤 다시 시도하면 됩니다.";
    private static final String UNREPORTED_FILL_FULL_WITHDRAW = "취소 전에 체결된 주문이 아직 장부에 반영되지 않아 보유 주식을 모두 인출할 수 없습니다. 마감 리포트가 끝난 뒤 다시 시도하면 됩니다.";

    // 잠금 후 재조회한 진행 중 사이클과 그 최신 포지션
    private record LockedCycle(StrategyCycle cycle, CyclePosition latest) {}

    private final StrategyStore strategyStore;
    private final AccountPort accountPort;
    private final StrategyCycleStore strategyCycleStore;    // 사이클 + 투자금 추가·인출 이력 기록
    private final CyclePositionStore cyclePositionStore;
    private final OrderStore orderStore;
    private final TradingBatchRunStore batchRunStore;
    private final StrategyLedgerBudget ledgerBudget;
    private final MarketCalendarPort marketCalendarPort;    // 거래일과 마감 리포트 시각
    private final SplitGuard splitGuard;                    // 주식분할 전후 투자금 조정 거절
    private final Clock clock;
    private final ApplicationEventPublisher eventPublisher; // stats 캐시 무효화 이벤트 발행
    private final StrategyKinds strategyKinds;              // 종류별 후처리 — VR V 갱신·최소자산 검사, 무한매수 0주 인출 시 리버스모드 해제

    // 진행 중 사이클에 예수금·주식 추가 — 사이클 유지, 최신 포지션 in-place, startAmount 가산(시작 금액 0이면 남은 장부가부터, principalBase). cmd.sharePrice는 호출부가 채운다(현재가 대입 포함)
    // currentPrice: VR 주식 추가의 V 증분 기준(그 외·주식 없음은 null)
    public void inject(UUID strategyId, UUID requesterId, InjectCapitalCommand cmd, @Nullable BigDecimal currentPrice) {
        OwnedStrategy owned = OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId);
        Strategy strategy = owned.strategy();

        cmd.validate();
        BigDecimal deposit = cmd.depositOrZero();
        int shares = cmd.sharesOrZero();
        if (shares > 0 && cmd.sharePrice() == null) {
            throw new FieldRejectedException("sharePrice", "주식을 추가하려면 매수단가가 필요합니다.");
        }
        if (strategy.isVr() && shares > 0 && currentPrice == null) {
            throw new IllegalStateException("VR 주식 추가에는 현재가가 필요합니다.");
        }
        DepositAmounts.requireScale(deposit, owned.currency());
        LockedCycle locked = lockActiveCycle(owned, NO_ACTIVE_CYCLE, REPORT_WINDOW);
        StrategyCycle cycle = locked.cycle();
        CyclePosition latest = locked.latest();

        AccountBalance old = latest.toBalance();
        BigDecimal sharesBd = BigDecimal.valueOf(shares);
        BigDecimal newHoldings = old.holdings().add(sharesBd);
        BigDecimal newAvg = old.avgPrice();
        BigDecimal injectedCost = BigDecimal.ZERO;
        if (shares > 0) {
            injectedCost = cmd.sharePrice().multiply(sharesBd).setScale(AccountBalance.LEDGER_SCALE, RoundingMode.HALF_UP);
            BigDecimal existingCost = old.avgPrice() != null ? old.avgPrice().multiply(old.holdings()) : BigDecimal.ZERO;
            newAvg = existingCost.add(cmd.sharePrice().multiply(sharesBd))
                    .divide(newHoldings, AccountBalance.LEDGER_SCALE, RoundingMode.HALF_UP);
        }
        AccountBalance newBalance = new AccountBalance(newHoldings, newAvg, old.deposit().add(deposit));

        // 최신 행 in-place 갱신 — detail(리버스모드)은 같은 행에 붙어 있고 해제 여부는 아래 종류별 후처리가 정한다
        cyclePositionStore.updateBalance(latest.id(), newBalance);
        strategyCycleStore.updateStartAmount(cycle.id(), principalBase(cycle, old).add(deposit).add(injectedCost));
        // 종류별 후처리 — VR 주식 추가는 V 증분(VrKind), 무한매수는 소진이 아니면 리버스모드 해제(InfiniteKind)
        strategyKinds.of(strategy.type()).afterCapitalInjected(
                new CapitalAdjustment(strategy, cycle, latest, old, newBalance, shares, currentPrice));
        // 이력 기록 — 원금 변화 = 예수금 추가분 + 주식 매입원가
        strategyCycleStore.saveCapitalEvent(new CycleCapitalEvent(null, cycle.id(), latest.id(), CycleCapitalEvent.Kind.INJECT,
                deposit, sharesBd, deposit.add(injectedCost), Instant.now(clock)));

        eventPublisher.publishEvent(new StrategyCapitalChangedEvent(requesterId));
        log.info("[strategyId={}] 투자금 추가: deposit={}, shares={}, sharePrice={}, holdings={}, deposit={}",
                strategyId, deposit, shares, cmd.sharePrice(), newBalance.holdings(), newBalance.deposit());
    }

    // 인출 DB 변경 본문 — CapitalAdjustmentService(트랜잭션 밖)가 전일종가 HTTP 뒤에 호출한다. 메서드는 public이어야 클래스 레벨 @Transactional 프록시가 적용된다
    // 예수금·주식 중 하나 이상. 주식 인출 원금은 평단 기준(원금 = 예수금 + 평단 × 수량만큼 감소), 실현손익은 생기지 않는다
    // 반환: 무한매수 보유를 모두 인출해 이 트랜잭션에서 끝낸 사이클(종료 기록·줄어든 시작 금액 반영), 그 밖에는 empty
    public Optional<StrategyCycle> withdraw(UUID strategyId, UUID requesterId, WithdrawCapitalCommand cmd, BigDecimal minSeed) {
        OwnedStrategy owned = OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId);
        Strategy strategy = owned.strategy();
        requireValidWithdrawal(cmd, owned.currency());
        BigDecimal amount = cmd.amount() != null ? cmd.amount() : BigDecimal.ZERO;
        int shares = cmd.sharesOrZero();
        LockedCycle locked = lockActiveCycle(owned, NO_ACTIVE_CYCLE_WITHDRAW, REPORT_WINDOW_WITHDRAW);
        StrategyCycle cycle = locked.cycle();
        CyclePosition latest = locked.latest();
        AccountBalance old = latest.toBalance();

        // 오늘 마감 전 주문과 개장 배치가 미리 저장한 다음 거래일 주문이 장부로 체결되므로 두 날짜를 모두 본다(StrategyLedgerBudget.remaining과 같은 약정 정의)
        List<LocalDate> dates = SessionTradeDates.tradeDateCandidates(ZonedDateTime.now(clock));
        if (amount.signum() > 0) {
            requireCashAvailable(owned, cycle, latest, dates, amount);
        }
        BigDecimal sharesBd = BigDecimal.valueOf(shares);
        List<Order> committedOrders = shares > 0
                ? dates.stream().flatMap(date -> orderStore.findPlannedOrPlacedByCycleAndDate(cycle.id(), date).stream()).toList()
                : List.of();
        if (shares > 0) {
            requireSharesAvailable(strategy, cycle, old, dates, committedOrders, shares);
        }
        // 무한매수 보유를 모두 인출하면 사이클이 끝난다 — 끝난 사이클에 체결이 들어오면 리포트가 새 사이클만 보므로 장부에서 빠진다.
        // 체결 전 주문과 리포트 전에 취소된 매수의 체결분(모름 포함)이 있으면 막는다(매도 보류 체결분은 위 인출 가능 수량에서 이미 막힌다)
        boolean closesCycle = strategy.isInfinite() && old.hasHoldings()
                && old.holdings().compareTo(sharesBd) == 0;
        if (closesCycle) {
            requireNoUnsettledOrders(cycle, dates, committedOrders);
        }

        // 주식 인출 원금 = 평단 × 수량(원가) — 평단 기록이 없으면 원가 0으로 본다
        BigDecimal withdrawnCost = shares > 0 && old.avgPrice() != null
                ? old.avgPrice().multiply(sharesBd).setScale(AccountBalance.LEDGER_SCALE, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        BigDecimal principalOut = amount.add(withdrawnCost);
        BigDecimal newStartAmount = cycle.startAmount().subtract(principalOut);
        if (newStartAmount.signum() <= 0) {
            if (strategy.isInfinite()) {
                // 무한매수는 시작 금액이 다음 사이클 시드라 0 이하로 둘 수 없다 — 뺄 수 있는 최대 원금을 알려 준다
                throw new IllegalArgumentException(
                        "무한매수는 인출 후 시작 금액이 0 이하가 되면 인출할 수 없습니다. 이번에 뺄 수 있는 원금(예수금 + 평단 × 주식 수)은 최대 %s입니다."
                                .formatted(owned.currency().display(maxInfinitePrincipalOut(strategy, cycle, old, minSeed, owned.currency()))));
            }
            // VR·DCA·PRIVACY는 시작 금액이 주문 크기를 정하지 않는다 — 인출은 허용하고 시작 금액만 0에서 멈춘다(이력은 실제 원금 그대로)
            newStartAmount = BigDecimal.ZERO.setScale(owned.currency().amountScale());
        }
        BigDecimal newHoldings = old.holdings().subtract(sharesBd);
        BigDecimal newAvg = newHoldings.signum() == 0 ? null : old.avgPrice(); // 남은 수량의 원가는 그대로
        AccountBalance newBalance = new AccountBalance(newHoldings, newAvg, old.deposit().subtract(amount));
        // INFINITE 최소 시드 — 지금 장부가로 사이클이 끝날 때의 다음 시드로 본다. 다음 시드는 장부가를 넘지 않으므로
        // 이번 사이클의 1회 매수금(장부가 ÷ 분할)과 다음 사이클 시드가 함께 최소를 지킨다
        InfiniteMinSeedGuard.requireAtLeast(minSeed, strategy.cycleRestart().nextSeed(newStartAmount, newBalance.bookValue()));
        // 종류별 검사·후처리 — VR V 비례 축소·최소자산 검사, 무한매수 0주면 리버스모드 해제
        strategyKinds.of(strategy.type()).beforeCapitalWithdrawn(
                new CapitalAdjustment(strategy, cycle, latest, old, newBalance, shares, null));

        // 최신 행 in-place 갱신 — append하면 리버스 판정·별점가·이력이 왜곡되고 detail은 같은 행에 유지된다
        cyclePositionStore.updateBalance(latest.id(), newBalance);
        strategyCycleStore.updateStartAmount(cycle.id(), newStartAmount);
        // 이력 기록 — 인출은 예수금·보유·원금 모두 음수(원금은 평단 원가 기준)
        strategyCycleStore.saveCapitalEvent(new CycleCapitalEvent(null, cycle.id(), latest.id(), CycleCapitalEvent.Kind.WITHDRAW,
                amount.negate(), sharesBd.negate(), principalOut.negate(), Instant.now(clock)));
        // 무한매수 전량 인출 — 사이클 종료(종료 원장 = 인출 뒤 예수금, 종료일 = 오늘 KST). 마감 리포트 청산(CyclePositionPersistor)과 같은 기록이고,
        // 다음 사이클 시드(nextSeed)는 위 최소 시드 검사와 같은 값이다. 인출과 함께 롤백되도록 같은 트랜잭션에 둔다
        if (closesCycle) {
            strategyCycleStore.markEnded(cycle.id(), newBalance.deposit(), dates.getFirst());
        }

        eventPublisher.publishEvent(new StrategyCapitalChangedEvent(requesterId));
        log.info("[strategyId={}] 투자금 인출: amount={}, shares={}, holdings={}, deposit={}, startAmount={}, cycleEnded={}",
                strategyId, amount, shares, newBalance.holdings(), newBalance.deposit(), newStartAmount, closesCycle);
        return closesCycle ? Optional.of(strategyCycleStore.requireLatestByStrategyId(strategyId)) : Optional.empty();
    }

    // 무한매수 전량 인출 전 — 오늘·다음 거래일에 원장 미반영 주문이 없어야 한다(판정은 수동 체결 보정 청산과 공용).
    // 살아 있는 주문(committedOrders)은 리포트가 끝난 날 것도 막는다 — 접수 결과를 모르는 매수가 체결돼 있었으면 끝난 사이클에는 보정할 수 없다.
    // 살아 있는 주문은 취소하면 풀리고, 취소 전에 체결된 분은 마감 리포트가 장부에 넣어야 풀리므로 안내를 나눈다
    private void requireNoUnsettledOrders(StrategyCycle cycle, List<LocalDate> dates, List<Order> committedOrders) {
        List<Order> unsettled = UnsettledOrders.find(cycle, dates, batchRunStore, orderStore);
        if (committedOrders.isEmpty() && unsettled.isEmpty()) return;
        boolean onlyCancelled = committedOrders.isEmpty() && unsettled.stream().allMatch(o -> o.status() == OrderStatus.CANCELLED);
        throw new FieldRejectedException("shares", onlyCancelled ? UNREPORTED_FILL_FULL_WITHDRAW : PENDING_ORDERS_FULL_WITHDRAW);
    }

    // 추가 전 원금 기준 — 인출로 시작 금액이 0이 된 사이클(원금을 다 뺀 뒤)은 남은 장부가(예수금 + 평단 × 보유)를 원금으로 다시 잡는다.
    // 0에서 소액만 넣으면 재투자 비율 100% 미만의 다음 시드(시작 금액 + 수익 × 비율)가 추가액 기준으로 줄어드는 것을 막는다(시작 금액 0이면 원장 전액인 CycleRestartPolicy.nextSeed와 이어짐).
    // 원금이 0을 거치지 않은 사이클은 그대로 — 수익 난 사이클은 시작 금액을 기준선으로 두고 비율 밖 이익은 쓰지 않는 현금으로 남긴다
    private static BigDecimal principalBase(StrategyCycle cycle, AccountBalance old) {
        if (cycle.startAmount().signum() > 0) {
            return cycle.startAmount();
        }
        return old.bookValue().setScale(AccountBalance.LEDGER_SCALE, RoundingMode.HALF_UP);
    }

    // 무한매수 최대 인출 원금 — 시작 금액이 0보다 크게 남고 다음 시드가 최소 시드 이상인 한도, 음수면 0.
    // 인출은 시작 금액과 장부가를 같은 만큼 줄이므로(수익 불변) 다음 시드도 그만큼 준다
    private static BigDecimal maxInfinitePrincipalOut(Strategy strategy, StrategyCycle cycle, AccountBalance old,
                                                      BigDecimal minSeed, Currency currency) {
        BigDecimal max = cycle.startAmount().subtract(BigDecimal.ONE.movePointLeft(currency.amountScale()));
        if (minSeed != null) {
            max = max.min(cycle.nextSeed(strategy.cycleRestart(), old.bookValue()).subtract(minSeed));
        }
        return max.max(BigDecimal.ZERO).setScale(currency.amountScale(), RoundingMode.DOWN);
    }

    // 인출 가능 예수금 = 장부 예수금 − 체결 전 BUY 약정 − 장중 취소 BUY의 보류 체결분
    private void requireCashAvailable(OwnedStrategy owned, StrategyCycle cycle, CyclePosition latest,
                                      List<LocalDate> dates, BigDecimal amount) {
        // 장중 일부 체결 후 취소된 BUY의 체결분은 마감 리포트 전까지 장부에 없다 — 취소 직후 기록된 체결분을 빼고, 체결 조회가 실패해 기록이 없는(null) 건은 주문 금액 전체를 상한으로 뺀다.
        // 리포트가 끝난 날짜는 체결분이 이미 장부에 반영돼 이중 차감이므로 제외한다(unreportedCancelledBuys).
        BigDecimal available = ledgerBudget.remaining(cycle, latest, dates);
        if (amount.compareTo(available) > 0) {
            // 금액 표기는 Currency.display(USD $#,##0.00, 그 외 15,000원). 음수 가용액은 0, 표시액을 그대로 요청해도 통과하도록 내림
            BigDecimal shown = owned.currency().truncate(available.max(BigDecimal.ZERO));
            String shownText = owned.currency().display(shown);
            throw new IllegalArgumentException(("투자금 인출 금액이 인출 가능액 %s를 초과합니다. "
                    + "장부 예수금에서 체결 전 매수 주문 금액과 장중 취소 전에 체결된 매수 금액을 뺀 만큼 인출할 수 있습니다.")
                    .formatted(shownText));
        }
    }

    // 인출 가능 수량 = 장부 보유 − 체결 전 SELL 약정 수량 − 장중 취소 SELL의 보류 체결 수량. VR은 0주가 되는 인출을 막는다
    private void requireSharesAvailable(Strategy strategy, StrategyCycle cycle, AccountBalance old,
                                        List<LocalDate> dates, List<Order> committedOrders, int shares) {
        List<Order> cancelledSells = dates.stream()
                .flatMap(date -> ledgerBudget.unreportedCancelledSells(cycle, date).stream())
                .toList();
        BigDecimal withdrawable = StrategyLedgerBudget.withdrawableShares(old.holdings(), committedOrders, cancelledSells)
                .max(BigDecimal.ZERO);
        if (BigDecimal.valueOf(shares).compareTo(withdrawable) > 0) {
            throw new FieldRejectedException("shares", ("인출 주식 수가 인출 가능 수량 %s주를 초과합니다. "
                    + "보유 수량에서 체결 전 매도 주문 수량과 장중 취소 전에 체결된 매도 수량을 뺀 만큼 인출할 수 있습니다.")
                    .formatted(withdrawable.stripTrailingZeros().toPlainString()));
        }
        if (strategy.isVr() && old.holdings().compareTo(BigDecimal.valueOf(shares)) == 0) {
            // 0주가 되면 V도 비례로 0 → 남은 현금으로 V=0 재시작 경로를 탄다. 그 경로가 안정될 때까지 막는다
            throw new FieldRejectedException("shares", "VR 전략은 보유 주식을 모두 인출할 수 없으니 1주 이상 남겨야 합니다.");
        }
    }

    // 인출 입력 검증 — 예수금·주식 중 하나 이상, 금액은 부호·자릿수, 주식은 1 이상. HTTP 전 선검증과 트랜잭션 본문이 함께 쓴다
    static void requireValidWithdrawal(WithdrawCapitalCommand cmd, Currency currency) {
        if (cmd.amount() == null && cmd.shares() == null) {
            throw new FieldRejectedException("amount", "인출할 예수금 또는 주식을 입력해야 합니다.");
        }
        if (cmd.amount() != null) {
            if (cmd.amount().signum() <= 0) {
                throw new FieldRejectedException("amount", "투자금 인출 금액은 0보다 커야 합니다.");
            }
            DepositAmounts.requireScale(cmd.amount(), currency);
        }
        if (cmd.shares() != null && cmd.shares() <= 0) {
            throw new FieldRejectedException("shares", "인출 주식 수는 1 이상이어야 합니다.");
        }
    }

    // 최신 사이클 종료 검사 → 행 잠금 → 재조회(잠금 대기 중 종료·startAmount 변경분 반영) → 최신 포지션 조회
    private LockedCycle lockActiveCycle(OwnedStrategy owned, String noActiveMessage, String reportWindowMessage) {
        Strategy strategy = owned.strategy();
        strategy.requireNotArchived(); // 보관 전략은 투자금 추가·인출 불가
        StrategyCycle cycle = lockLatestOpenCycle(strategy.id(), noActiveMessage);
        splitGuard.requireLedgerEditable(strategy); // 분할 전후 기준이 섞이지 않게
        requireOutsideReportWindow(strategy, reportWindowMessage);
        CyclePosition latest = cyclePositionStore.findLatestOne(cycle.id())
                .orElseThrow(() -> new NoSuchElementException("최신 포지션 이력이 없습니다: cycleId=" + cycle.id()));
        return new LockedCycle(cycle, latest);
    }

    // 최신 사이클을 잠그고 잠금 뒤 다시 읽어 아직 열려 있는 최신 사이클인지 확인한다.
    // 잠금을 기다리는 동안 VR 롤오버가 옛 사이클을 닫고 새 사이클을 열었으면 진행 중인 사이클은 있으므로
    // 새 사이클을 한 번 더 잠가 그 위에서 처리한다 — 잠시 뒤 다시 누른 것과 같은 결과이고, 검증은 새 사이클 잔고로 다시 한다.
    // 사이클이 종료만 됐으면(무한매수 청산 등) 진행 중인 사이클이 없다고 거절한다
    private StrategyCycle lockLatestOpenCycle(UUID strategyId, String noActiveMessage) {
        StrategyCycle expected = strategyCycleStore.requireLatestByStrategyId(strategyId);
        for (int attempt = 0; attempt < 2; attempt++) {
            if (expected.isEnded()) {
                throw new IllegalStateException(noActiveMessage);
            }
            // 사이클 행 잠금 — 수동 체결 보정·VR 롤오버와 직렬화
            strategyCycleStore.lockForUpdate(expected.id());
            // 마감 리포트의 markEnded는 마커와 한 트랜잭션이라 위 잠금과 FK 락으로 직렬화됨
            StrategyCycle current = strategyCycleStore.requireLatestByStrategyId(strategyId);
            if (current.id().equals(expected.id())) {
                if (current.isEnded()) {
                    throw new IllegalStateException(noActiveMessage);
                }
                return current;
            }
            expected = current; // 잠금 대기 중 새 사이클이 열렸다 — 그 사이클로 다시 잠근다
        }
        // 두 번 연속 사이클이 바뀌는 일은 롤오버가 하루 한 번이라 없다 — 생기면 다시 시도하게 한다
        throw new IllegalStateException(CYCLE_CHANGED);
    }

    // 같은 기준: ManualTradeCorrectionService#rejectDuringReportWindow
    // 마감 리포트 창(오늘 마감 10분 뒤 = 리포트 10분 전 ~ 리포트 마커 전) 거절 — 리포트(마감 20분 뒤)는 최신 포지션 잔고를 읽고 브로커 호출(수 초) 뒤
    // 사이클 행을 잠가 읽은 행이 그대로일 때만 새 행을 append한다(CyclePositionPersistor). 그 사이 커밋된 변경은 덮어쓰지 않지만 그 전략 리포트가 실패해
    // 10분 뒤 재시도(그 뒤 매시 보정)까지 결산이 늦어진다. 창 시작 전 변경은 리포트가 다시 읽으므로 안전하다.
    // 리포트가 실패해 마커가 안 찍히면 재리포트가 끝날 때까지 계속 거절된다(지난 거래일 포함). 리포트 대상이 아닌 전략(주문 없는 PRIVACY·DCA, 정지 전략의 미접수 주문)은 제외(CloseReportScope)
    private void requireOutsideReportWindow(Strategy strategy, String message) {
        if (CloseReportScope.inReportWindow(strategy, clock, batchRunStore, orderStore, marketCalendarPort)) {
            throw new IllegalStateException(message);
        }
    }
}
