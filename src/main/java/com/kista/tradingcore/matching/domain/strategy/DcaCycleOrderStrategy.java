package com.kista.tradingcore.matching.domain.strategy;

import com.kista.shared.kernel.DcaShortfallPolicy;
import com.kista.shared.kernel.DcaSizingType;
import com.kista.shared.kernel.DcaSkipReason;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.DcaRuleDecision;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.model.PrivacyPlan;
import com.kista.tradingcore.matching.domain.model.PlanState;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

// DCA 회차 판정 커널 — 순수 계산. plan()이 규칙마다 decideRule()을 부른다(입력은 trading DcaPlanInputCollector)
public class DcaCycleOrderStrategy implements CycleOrderStrategy<DcaInput> {

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    // 규칙 단위 판정 입력 — closes: 전일까지 종가(null=조회 실패), ledger: 원장(AVG_PRICE·보유비율 기준),
    // sellableAfterReserved: SELL 상한 — 원장 보유 − 기존 예약·취소 체결분(BUY 규칙은 null), currentPrice: 현재가(null=조회 실패),
    // availableCash: BUY 상한 — 원장 예수금(계좌 통화) − 체결 전 BUY 약정(SELL 규칙은 null)
    public record DcaRuleInputs(DcaRule rule, Currency currency, List<BigDecimal> closes, AccountBalance ledger,
                                BigDecimal sellableAfterReserved, BigDecimal fearGreed, BigDecimal currentPrice,
                                BigDecimal availableCash) {
    }

    @Override
    public StrategyType cycleType() {
        return StrategyType.DCA;
    }

    @Override
    public Class<DcaInput> inputType() { return DcaInput.class; }

    // 주식 DCA 배치 계획 — 판정할 규칙마다 decideRule, 같은 시점 발동 규칙은 각자 주문(상계 없음)
    // SELL 가용 = 수집 시점 상한(원장 − 기존 예약분) − 같은 배치 앞 규칙이 계획한 SELL — 규칙 합계가 원장을 넘지 않게
    // BUY 가용 = 수집 시점 원장 예수금 잔여 − 같은 배치 앞 규칙이 계획한 BUY(수량 × 캡가) — 규칙 합계가 원장을 넘지 않게
    // 판정할 규칙이 없어도 빈 계획을 돌려준다(전략 차원 skip 아님)
    @Override
    public Optional<OrderPlan> plan(PlanCommon ctx, DcaInput input) {
        List<DcaRuleInputs> due = input.dueRules();
        List<PlannedOrder> orders = new ArrayList<>();
        List<DcaRuleDecision.Skipped> skips = new ArrayList<>();
        Map<String, BigDecimal> referencePrices = new LinkedHashMap<>();
        BigDecimal plannedSell = BigDecimal.ZERO; // 앞 규칙이 계획한 SELL 수량
        BigDecimal plannedBuy = BigDecimal.ZERO; // 앞 규칙이 계획한 BUY 금액(수량 × 캡가)
        for (DcaRuleInputs in : due) {
            DcaRule rule = in.rule();
            boolean sell = rule.direction() == OrderDirection.SELL;
            switch (decideRule(in, sell ? plannedSell : plannedBuy)) {
                case DcaRuleDecision.Planned p -> {
                    if (sell) plannedSell = plannedSell.add(p.quantity());
                    else plannedBuy = plannedBuy.add(p.quantity().multiply(p.limitPrice()));
                    orders.add(PlannedOrder.of(ctx.tradeDate(), ctx.ticker(), rule.orderType(), rule.direction(),
                            p.quantity().intValueExact(), p.limitPrice(), rule.timing(), rule.orderLeg()));
                    referencePrices.put(rule.orderLeg(), p.referencePrice());
                }
                case DcaRuleDecision.Skipped s -> skips.add(s);
            }
        }
        return Optional.of(new OrderPlan(PlanState.NONE, List.copyOf(orders), List.copyOf(skips), Map.copyOf(referencePrices)));
    }

    // 규칙 1개 판정 — 데이터 → 조건 → 수량(보유·부족 정책·최소 단위)
    // plannedBefore: 같은 배치 앞 규칙이 이미 쓴 상한 — SELL은 수량, BUY는 금액(수량 × 캡가)
    public DcaRuleDecision decideRule(DcaRuleInputs in, BigDecimal plannedBefore) { // 백테스트 부족분 충전(DcaBacktestKind)도 부른다
        DcaRule rule = in.rule();
        List<BigDecimal> closes = in.closes();
        BigDecimal prevClose = closes == null || closes.isEmpty() ? null : closes.getLast();
        if (prevClose == null || prevClose.signum() <= 0) {
            return new DcaRuleDecision.Skipped(rule.ruleKey(), DcaSkipReason.DATA_UNAVAILABLE, "전일 종가 조회 실패", null);
        }
        boolean sell = rule.direction() == OrderDirection.SELL;
        // 기준가 — SELL은 전일 종가, BUY는 max(전일 종가, 현재가)
        BigDecimal basis = sell ? prevClose : referencePriceForBuy(prevClose, in.currentPrice());
        Optional<DcaConditions.Failure> failure = DcaConditions.check(rule, in.currency(), closes, in.ledger(), in.fearGreed());
        if (failure.isPresent()) {
            return new DcaRuleDecision.Skipped(rule.ruleKey(), failure.get().reason(), failure.get().detail(), basis);
        }
        return sell ? sizeSell(in, basis, plannedBefore) : sizeBuy(in, basis, plannedBefore);
    }

    // 매도 수량 — 가용(원장 보유 − 예약 − 앞 규칙 매도)을 넘는 희망 수량은 부족 정책대로 거절하거나 가용까지 줄인다
    private static DcaRuleDecision sizeSell(DcaRuleInputs in, BigDecimal basis, BigDecimal plannedBefore) {
        DcaRule rule = in.rule();
        BigDecimal holdings = in.ledger().holdings();
        BigDecimal available = in.sellableAfterReserved().subtract(plannedBefore).setScale(0, RoundingMode.FLOOR); // 정수 주
        if (available.signum() <= 0) {
            return new DcaRuleDecision.Skipped(rule.ruleKey(), DcaSkipReason.NO_HOLDINGS, "가용 보유 수량 0", basis);
        }
        boolean byPercent = rule.sizing().type() == DcaSizingType.HOLDING_PERCENT;
        BigDecimal want = byPercent
                ? holdings.multiply(rule.sizing().percent()).divide(HUNDRED, 0, RoundingMode.FLOOR)
                : rule.sizing().amount().divide(basis, 0, RoundingMode.FLOOR);
        if (want.signum() == 0) {
            return belowOneShare(in, basis, byPercent
                    ? "보유 " + DcaConditions.plain(holdings) + "주의 " + DcaConditions.plain(rule.sizing().percent()) + "%가 1주 미만"
                    : amountBelowBasis(in, basis));
        }
        if (want.compareTo(available) > 0 && rule.shortfall() == DcaShortfallPolicy.REJECT) {
            return new DcaRuleDecision.Skipped(rule.ruleKey(), DcaSkipReason.INSUFFICIENT_HOLDINGS,
                    "가용 " + DcaConditions.plain(available) + " < 계획 " + DcaConditions.plain(want), basis);
        }
        return new DcaRuleDecision.Planned(rule.ruleKey(), rule.direction(), want.min(available), basis, basis);
    }

    // 매수 수량 — 주문가는 캡 지정가(LOO/LOC)라 가용 수량 = floor(가용 예수금 / 캡가)
    private static DcaRuleDecision sizeBuy(DcaRuleInputs in, BigDecimal basis, BigDecimal plannedBefore) {
        DcaRule rule = in.rule();
        BigDecimal limit = PriceCapPolicy.capFor(basis);
        BigDecimal want = rule.sizing().amount().divide(basis, 0, RoundingMode.FLOOR);
        if (want.signum() == 0) return belowOneShare(in, basis, amountBelowBasis(in, basis));
        BigDecimal cash = in.availableCash().subtract(plannedBefore).max(BigDecimal.ZERO);
        BigDecimal affordable = cash.divide(limit, 0, RoundingMode.FLOOR);
        // PARTIAL이어도 1주조차 못 사면 INSUFFICIENT_BALANCE — 회차 금액 부족(BELOW_ONE_SHARE)과 구분
        if (want.compareTo(affordable) > 0 && (rule.shortfall() == DcaShortfallPolicy.REJECT || affordable.signum() == 0)) {
            int scale = in.currency().amountScale();
            return new DcaRuleDecision.Skipped(rule.ruleKey(), DcaSkipReason.INSUFFICIENT_BALANCE,
                    "필요 " + DcaConditions.money(want.multiply(limit), scale) + "(기준가의 105%) > 가용 " + DcaConditions.money(cash, scale), basis);
        }
        return new DcaRuleDecision.Planned(rule.ruleKey(), rule.direction(), want.min(affordable), basis, limit);
    }

    private static DcaRuleDecision belowOneShare(DcaRuleInputs in, BigDecimal basis, String detail) {
        return new DcaRuleDecision.Skipped(in.rule().ruleKey(), DcaSkipReason.BELOW_ONE_SHARE, detail, basis);
    }

    private static String amountBelowBasis(DcaRuleInputs in, BigDecimal basis) {
        return "회차 금액 < 기준가 " + DcaConditions.money(basis, in.currency().amountScale());
    }

    // BUY 기준가 = max(전일 종가, 현재가) — 밤사이·장중 급등 시 캡 초과 미체결 방지. 현재가 없음·0 이하면 전일 종가
    private static BigDecimal referencePriceForBuy(BigDecimal prevClose, BigDecimal currentPrice) {
        return currentPrice != null && currentPrice.compareTo(prevClose) > 0 ? currentPrice : prevClose;
    }

    @Override
    public BigDecimal minRequiredDeposit(BigDecimal price, PrivacyPlan privacyPlan, int divisionCount) {
        return null; // 사이클 재등록 없음
    }

    @Override
    public boolean needsCapCheck(PlanState state) { return false; } // 계획 시점 캡가 고정

}
