package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.calendar.application.service.SessionTradeDates;
import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.trading.application.port.output.CycleCapitalEventPort;
import com.kista.tradingcore.trading.application.port.output.CyclePositionInfiniteDetailPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCycleVrPort;
import com.kista.tradingcore.trading.application.port.output.StrategyVrDetailPort;
import com.kista.tradingcore.trading.domain.creation.VrRampValidator;
import com.kista.tradingcore.trading.domain.model.CyclePositionInfiniteDetail;
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.trading.domain.model.VrValueAdjustment;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCyclePort;
import com.kista.tradingcore.trading.application.port.output.TradingBatchRunPort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.application.service.support.OwnedStrategy;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.DepositAmounts;
import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import com.kista.tradingcore.trading.domain.model.InjectCapitalCommand;
import com.kista.tradingcore.trading.domain.model.Order;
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
import java.util.Optional;
import java.util.NoSuchElementException;
import java.util.UUID;

// 진행 중 사이클 투자금 추가·인출(전 전략, 예수금·주식) — 같은 사이클 잠금 로직을 공유한다. 인출은 장부만 차감하고 반영은 다음 주문 계산부터다(INFINITE unitAmount·PRIVACY multiple 감소, 넘친 보유분은 adjustBuyQuantities가 매수를 줄여 흡수하며 강제 매도는 없음).
// 사이클은 유지하고 최신 포지션 행을 in-place 갱신(append하면 리버스 판정·별점가·이력이 왜곡), startAmount에 원가 기준 원금 변화(예수금 + 주식 단가/평단 × 수량)를 더하거나 뺀다 (브로커 호출·주문 취소 없음)
// VR도 새 사이클을 열지 않는다 — 사이클 VR 상세의 V만 같은 트랜잭션에서 고친다(주식 추가 V += N×현재가, 주식 인출 V × 남은/기존 수량, 현금만이면 V 그대로)
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class CapitalLedgerService {

    private static final String NO_ACTIVE_CYCLE = "진행 중인 사이클이 없어 투자금을 추가할 수 없습니다.";
    private static final String NO_ACTIVE_CYCLE_WITHDRAW = "진행 중인 사이클이 없어 투자금을 인출할 수 없습니다.";
    private static final String CYCLE_CHANGED = "진행 중인 사이클이 방금 바뀌어 처리하지 못했습니다. 다시 시도하면 됩니다.";
    private static final String REPORT_WINDOW = "오늘 마감 리포트가 끝나기 전에는 투자금을 추가할 수 없습니다.";
    private static final String REPORT_WINDOW_WITHDRAW = "오늘 마감 리포트가 끝나기 전에는 투자금을 인출할 수 없습니다.";

    // 잠금 후 재조회한 진행 중 사이클과 그 최신 포지션
    private record LockedCycle(StrategyCycle cycle, CyclePosition latest) {}

    private final StrategyPort strategyPort;
    private final AccountPort accountPort;
    private final StrategyCyclePort strategyCyclePort;
    private final CyclePositionPort cyclePositionPort;
    private final OrderPort orderPort;
    private final TradingBatchRunPort batchRunPort;
    private final StrategyLedgerBudget ledgerBudget;
    private final MarketCalendarPort marketCalendarPort; // 거래일과 마감 리포트 시각
    private final Clock clock;
    private final ApplicationEventPublisher eventPublisher; // stats 캐시 무효화 이벤트 발행
    private final CycleCapitalEventPort cycleCapitalEventPort; // 투자금 추가·인출 이력 기록
    private final StrategyCycleVrPort strategyCycleVrPort;     // VR 사이클 V 갱신
    private final StrategyVrDetailPort strategyVrDetailPort;   // VR 인출식 최소자산 검사(활성 버전 적립금·주기)
    private final CyclePositionInfiniteDetailPort infiniteDetailPort; // 무한매수 0주 인출 시 리버스모드 해제

    // 진행 중 사이클에 예수금·주식 추가 — 사이클 유지, 최신 포지션 in-place, startAmount 가산(시작 금액 0이면 남은 장부가부터, principalBase). cmd.sharePrice는 호출부가 채운다(현재가 대입 포함)
    // currentPrice: VR 주식 추가의 V 증분 기준(그 외·주식 없음은 null)
    public void inject(UUID strategyId, UUID requesterId, InjectCapitalCommand cmd, @Nullable BigDecimal currentPrice) {
        OwnedStrategy owned = OwnedStrategy.load(strategyPort, accountPort, strategyId, requesterId);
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

        // 최신 행 in-place 갱신 — detail(리버스모드)은 같은 행에 붙어 있어 그대로 유지
        cyclePositionPort.updateBalance(latest.id(), newBalance);
        strategyCyclePort.updateStartAmount(cycle.id(), principalBase(cycle, old).add(deposit).add(injectedCost));
        if (strategy.isVr() && shares > 0) {
            // 추가 주식은 현재 시장가치만큼 V에 더한다 — 밴드 안 위치 유지(현금 추가는 V 그대로, 다음 롤오버 pool/G 항이 반영)
            StrategyCycleVrDetail vr = requireCycleVr(cycle);
            // V=0인데 이미 보유 주식이 있으면(현금 시작 후 첫 롤오버 전) V는 0으로 둔다 — 추가분만 V로 잡으면 매도 사다리가 보유 전량을 헐값에 판다. 첫 롤오버가 평가금 기준으로 V를 정한다
            boolean bootstrapWithHoldings = vr.value().signum() == 0 && old.holdings().signum() > 0;
            if (!bootstrapWithHoldings) {
                BigDecimal newValue = vr.value().add(sharesBd.multiply(currentPrice))
                        .setScale(Currency.USD.amountScale(), RoundingMode.HALF_UP);
                strategyCycleVrPort.save(new StrategyCycleVrDetail(cycle.id(), newValue, vr.gradient(), vr.poolLimitRate()));
            }
        }
        // 이력 기록 — 원금 변화 = 예수금 추가분 + 주식 매입원가
        cycleCapitalEventPort.save(new CycleCapitalEvent(null, cycle.id(), latest.id(), CycleCapitalEvent.Kind.INJECT,
                deposit, sharesBd, deposit.add(injectedCost), Instant.now(clock)));

        eventPublisher.publishEvent(new StrategyCapitalChangedEvent(requesterId));
        log.info("[strategyId={}] 투자금 추가: deposit={}, shares={}, sharePrice={}, holdings={}, deposit={}",
                strategyId, deposit, shares, cmd.sharePrice(), newBalance.holdings(), newBalance.deposit());
    }

    // 인출 DB 변경 본문 — CapitalAdjustmentService(트랜잭션 밖)가 전일종가 HTTP 뒤에 호출한다. 메서드는 public이어야 클래스 레벨 @Transactional 프록시가 적용된다
    // 예수금·주식 중 하나 이상. 주식 인출 원금은 평단 기준(원금 = 예수금 + 평단 × 수량만큼 감소), 실현손익은 생기지 않는다
    public void withdraw(UUID strategyId, UUID requesterId, WithdrawCapitalCommand cmd, BigDecimal minSeed) {
        OwnedStrategy owned = OwnedStrategy.load(strategyPort, accountPort, strategyId, requesterId);
        Strategy strategy = owned.strategy();
        requireValidWithdrawal(cmd, owned.currency());
        BigDecimal amount = cmd.amount() != null ? cmd.amount() : BigDecimal.ZERO;
        int shares = cmd.sharesOrZero();
        LockedCycle locked = lockActiveCycle(owned, NO_ACTIVE_CYCLE_WITHDRAW, REPORT_WINDOW_WITHDRAW);
        StrategyCycle cycle = locked.cycle();
        CyclePosition latest = locked.latest();
        AccountBalance old = latest.toBalance();

        // 오늘 마감 전 주문과 22:00 개장 배치가 미리 저장한 다음 거래일 주문이 장부로 체결되므로 두 날짜를 모두 본다(StrategyLedgerBudget.remaining과 같은 약정 정의)
        List<LocalDate> dates = SessionTradeDates.tradeDateCandidates(ZonedDateTime.now(clock));
        List<Order> committedOrders = dates.stream()
                .flatMap(date -> orderPort.findPlannedOrPlacedByCycleAndDate(cycle.id(), date).stream())
                .toList();
        if (amount.signum() > 0) {
            requireCashAvailable(owned, cycle, latest, dates, committedOrders, amount);
        }
        BigDecimal sharesBd = BigDecimal.valueOf(shares);
        if (shares > 0) {
            requireSharesAvailable(strategy, cycle, old, dates, committedOrders, shares);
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
                                .formatted(owned.currency().display(maxInfinitePrincipalOut(cycle, minSeed, owned.currency()))));
            }
            // VR·DCA·PRIVACY는 시작 금액이 주문 크기를 정하지 않는다 — 인출은 허용하고 시작 금액만 0에서 멈춘다(이력은 실제 원금 그대로)
            newStartAmount = BigDecimal.ZERO.setScale(owned.currency().amountScale());
        }
        InfiniteMinSeedGuard.requireAtLeast(minSeed, newStartAmount); // INFINITE는 인출 후에도 0회차 교착 시드 미만이 되면 거부

        BigDecimal newHoldings = old.holdings().subtract(sharesBd);
        BigDecimal newAvg = newHoldings.signum() == 0 ? null : old.avgPrice(); // 남은 수량의 원가는 그대로
        AccountBalance newBalance = new AccountBalance(newHoldings, newAvg, old.deposit().subtract(amount));
        if (strategy.isVr()) {
            applyVrWithdrawal(strategy, cycle, old, newBalance, shares);
        }

        // 최신 행 in-place 갱신 — append하면 리버스 판정·별점가·이력이 왜곡되고 detail은 같은 행에 유지된다
        cyclePositionPort.updateBalance(latest.id(), newBalance);
        strategyCyclePort.updateStartAmount(cycle.id(), newStartAmount);
        if (newHoldings.signum() == 0 && strategy.type().capability().supportsReverseMode()) {
            leaveReverseMode(cycle, latest);
        }
        // 이력 기록 — 인출은 예수금·보유·원금 모두 음수(원금은 평단 원가 기준)
        cycleCapitalEventPort.save(new CycleCapitalEvent(null, cycle.id(), latest.id(), CycleCapitalEvent.Kind.WITHDRAW,
                amount.negate(), sharesBd.negate(), principalOut.negate(), Instant.now(clock)));

        eventPublisher.publishEvent(new StrategyCapitalChangedEvent(requesterId));
        log.info("[strategyId={}] 투자금 인출: amount={}, shares={}, holdings={}, deposit={}, startAmount={}",
                strategyId, amount, shares, newBalance.holdings(), newBalance.deposit(), newStartAmount);
    }

    // 추가 전 원금 기준 — 인출로 시작 금액이 0이 된 사이클(원금을 다 뺀 뒤)은 남은 장부가(예수금 + 평단 × 보유)를 원금으로 다시 잡는다.
    // 0에서 소액만 넣으면 MAINTAIN 다음 시드 min(시작 금액, 원장)이 추가액으로 줄어드는 것을 막는다(시작 금액 0이면 원장 전액인 maintainSeed와 이어짐).
    // 원금이 0을 거치지 않은 사이클은 그대로 — 수익 난 MAINTAIN은 시작 금액을 유지하고 이익은 쓰지 않는 현금으로 남긴다
    private static BigDecimal principalBase(StrategyCycle cycle, AccountBalance old) {
        if (cycle.startAmount().signum() > 0) {
            return cycle.startAmount();
        }
        BigDecimal holdingsCost = old.avgPrice() != null
                ? old.avgPrice().multiply(old.holdings()).setScale(AccountBalance.LEDGER_SCALE, RoundingMode.HALF_UP)
                : BigDecimal.ZERO;
        return old.deposit().add(holdingsCost);
    }

    // 무한매수 최대 인출 원금 = 시작 금액 − (최소 시드 또는 최소 단위) — 음수면 0
    private static BigDecimal maxInfinitePrincipalOut(StrategyCycle cycle, BigDecimal minSeed, Currency currency) {
        BigDecimal floor = minSeed != null ? minSeed : BigDecimal.ONE.movePointLeft(currency.amountScale());
        return cycle.startAmount().subtract(floor).max(BigDecimal.ZERO).setScale(currency.amountScale(), RoundingMode.DOWN);
    }

    // 인출 가능 예수금 = 장부 예수금 − 체결 전 BUY 약정 − 장중 취소 BUY의 보류 체결분
    private void requireCashAvailable(OwnedStrategy owned, StrategyCycle cycle, CyclePosition latest,
                                      List<LocalDate> dates, List<Order> committedOrders, BigDecimal amount) {
        // 장중 일부 체결 후 취소된 BUY의 체결분은 마감 리포트 전까지 장부에 없다 — 취소 직후 기록된 체결분을 빼고, 체결 조회가 실패해 기록이 없는(null) 건은 주문 금액 전체를 상한으로 뺀다.
        // 리포트가 끝난 날짜는 체결분이 이미 장부에 반영돼 이중 차감이므로 제외한다(unreportedCancelledBuys).
        List<Order> cancelledOrders = dates.stream()
                .flatMap(date -> ledgerBudget.unreportedCancelledBuys(cycle, date).stream())
                .toList();
        BigDecimal available = ledgerBudget.remaining(cycle, Optional.of(latest), committedOrders, cancelledOrders);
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

    // VR 인출 — 주식 인출은 V × 남은/기존 수량(밴드 안 위치 유지, 음수 불가), 현금만은 V 그대로. 인출식은 인출 후 자산(V + 예수금)이 최소자산 이상이어야 한다
    private void applyVrWithdrawal(Strategy strategy, StrategyCycle cycle, AccountBalance old, AccountBalance newBalance, int shares) {
        StrategyCycleVrDetail vr = requireCycleVr(cycle);
        BigDecimal newValue = shares > 0
                ? VrValueAdjustment.afterShareWithdrawal(vr.value(), old.wholeShares(), shares)
                : vr.value();
        // 인출식 최소자산은 다음 롤오버가 쓸 활성(최신) 버전 적립금·주기로 본다(재설정 때와 같은 규칙)
        StrategyVrDetail active = strategyVrDetailPort.findActiveByStrategyId(strategy.id())
                .orElseThrow(() -> new NoSuchElementException("VR 전략 버전 상세가 없습니다: strategyId=" + strategy.id()));
        BigDecimal totalAssets = newValue.add(newBalance.deposit());
        VrRampValidator.validateWithdrawalSufficiency(active.recurringAmount(), active.intervalWeeks(), totalAssets, totalAssets);
        if (shares > 0) {
            strategyCycleVrPort.save(new StrategyCycleVrDetail(cycle.id(), newValue, vr.gradient(), vr.poolLimitRate()));
        }
    }

    // 무한매수 0주 — 리버스모드는 보유분을 쪼개 파는 모드라 0주로 이어가면 다음 주문이 리버스 매도를 낸다. 최신 행을 일반 모드로 덮어쓴다(PK=포지션 행 upsert)
    private void leaveReverseMode(StrategyCycle cycle, CyclePosition latest) {
        List<CyclePositionInfiniteDetail> recent = infiniteDetailPort.findLatestByCycleId(cycle.id(), 1);
        if (!recent.isEmpty() && recent.getFirst().isReverseMode()) {
            infiniteDetailPort.save(new CyclePositionInfiniteDetail(latest.id(), false));
        }
    }

    private StrategyCycleVrDetail requireCycleVr(StrategyCycle cycle) {
        return strategyCycleVrPort.findByCycleId(cycle.id())
                .orElseThrow(() -> new NoSuchElementException("VR 사이클 상세가 없습니다: cycleId=" + cycle.id()));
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
        requireOutsideReportWindow(strategy, reportWindowMessage);
        CyclePosition latest = cyclePositionPort.findLatestOne(cycle.id())
                .orElseThrow(() -> new NoSuchElementException("최신 포지션 이력이 없습니다: cycleId=" + cycle.id()));
        return new LockedCycle(cycle, latest);
    }

    // 최신 사이클을 잠그고 잠금 뒤 다시 읽어 아직 열려 있는 최신 사이클인지 확인한다.
    // 잠금을 기다리는 동안 VR 롤오버가 옛 사이클을 닫고 새 사이클을 열었으면 진행 중인 사이클은 있으므로
    // 새 사이클을 한 번 더 잠가 그 위에서 처리한다 — 잠시 뒤 다시 누른 것과 같은 결과이고, 검증은 새 사이클 잔고로 다시 한다.
    // 사이클이 종료만 됐으면(무한매수 청산 등) 진행 중인 사이클이 없다고 거절한다
    private StrategyCycle lockLatestOpenCycle(UUID strategyId, String noActiveMessage) {
        StrategyCycle expected = strategyCyclePort.requireLatestByStrategyId(strategyId);
        for (int attempt = 0; attempt < 2; attempt++) {
            if (expected.isEnded()) {
                throw new IllegalStateException(noActiveMessage);
            }
            // 사이클 행 잠금 — 수동 체결 보정·VR 롤오버와 직렬화
            strategyCyclePort.lockForUpdate(expected.id());
            // 마감 리포트의 markEnded는 마커와 한 트랜잭션이라 위 잠금과 FK 락으로 직렬화됨
            StrategyCycle current = strategyCyclePort.requireLatestByStrategyId(strategyId);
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
    // 마감 리포트 창(오늘 postClose 이후 ~ 리포트 마커 전) 거절 — 리포트는 postClose 이후 읽은 최신 포지션 잔고에 브로커 호출(수 초) 뒤 체결을 반영해 새 행을 append하므로,
    // 그 사이 커밋된 in-place 변경(예수금)은 덮어써지고 startAmount 변경만 남는다. postClose 이전 변경은 리포트가 재조회하므로 안전하다.
    // 리포트가 실패해 마커가 안 찍히면 그날은 계속 거절된다(다음 날 해제). 리포트 대상이 아닌 전략(주문 없음, 정지 전략의 미접수 주문)은 제외(CloseReportScope)
    private void requireOutsideReportWindow(Strategy strategy, String message) {
        if (CloseReportScope.inReportWindow(strategy, clock, batchRunPort, orderPort, marketCalendarPort)) {
            throw new IllegalStateException(message);
        }
    }
}
