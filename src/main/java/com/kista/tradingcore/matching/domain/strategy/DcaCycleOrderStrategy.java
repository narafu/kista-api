package com.kista.tradingcore.matching.domain.strategy;

import com.kista.shared.kernel.DcaShortfallPolicy;
import com.kista.shared.kernel.DcaSizingType;
import com.kista.shared.kernel.DcaSkipReason;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.DcaRuleDecision;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.model.PrivacyPlan;
import com.kista.tradingcore.matching.domain.model.PlanState;

import org.jspecify.annotations.Nullable;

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
    private static final int PRICE_SCALE = Currency.USD.amountScale(); // 지정가 자릿수 — PriceCapPolicy.capFor와 같은 센트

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

    // 주식 DCA 배치 계획 — 판정할 규칙마다 판정, 같은 시점 발동 규칙은 각자 주문(상계 없음)
    // SELL 가용 = 수집 시점 상한(원장 − 기존 예약분) − 같은 배치 앞 규칙이 계획한 SELL — 규칙 합계가 원장을 넘지 않게
    // BUY 가용 = 수집 시점 원장 예수금 잔여 − 같은 배치 앞 규칙이 계획한 BUY(수량 × 지정가) — 규칙 합계가 원장을 넘지 않게
    // 단, 예수금이 매수 규칙 전부를 캡가로는 못 사도 기준가로는 살 수 있으면 공통 비율로 지정가를 낮춰 모두 계획 수량을 낸다
    // (앞 규칙이 캡가로 예수금을 먼저 써서 뒤 규칙만 줄어들지 않게 — SharedBuyPrice)
    // 개장(MOO)·마감(MOC) 규칙이 함께 오면(미리보기·백테스트) 운영 배치처럼 개장을 먼저 계획하고, 마감은 개장 계획분을 뺀 가용으로 따로 판정한다
    // 판정할 규칙이 없어도 빈 계획을 돌려준다(전략 차원 skip 아님)
    @Override
    public Optional<OrderPlan> plan(PlanCommon ctx, DcaInput input) {
        List<PlannedOrder> orders = new ArrayList<>();
        List<DcaRuleDecision.Skipped> skips = new ArrayList<>();
        Map<String, BigDecimal> referencePrices = new LinkedHashMap<>();
        BigDecimal plannedSell = BigDecimal.ZERO; // 앞 규칙이 계획한 SELL 수량
        BigDecimal plannedBuy = BigDecimal.ZERO; // 앞 규칙이 계획한 BUY 금액(수량 × 지정가)
        for (OrderTiming timing : List.of(OrderTiming.AT_OPEN, OrderTiming.AT_CLOSE)) {
            List<DcaRuleInputs> batch = input.dueRules().stream().filter(in -> in.rule().timing() == timing).toList();
            SharedBuyPrice shared = SharedBuyPrice.of(batch, plannedBuy);
            for (DcaRuleInputs in : batch) {
                DcaRule rule = in.rule();
                boolean sell = rule.direction() == OrderDirection.SELL;
                switch (decide(in, sell ? plannedSell : plannedBuy, shared)) {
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
        }
        return Optional.of(new OrderPlan(PlanState.NONE, List.copyOf(orders), List.copyOf(skips), Map.copyOf(referencePrices)));
    }

    // 규칙 1개 판정 — 데이터 → 조건 → 수량(보유·부족 정책·최소 단위)
    // plannedBefore: 같은 배치 앞 규칙이 이미 쓴 상한 — SELL은 수량, BUY는 금액(수량 × 지정가)
    public DcaRuleDecision decideRule(DcaRuleInputs in, BigDecimal plannedBefore) {
        return decide(in, plannedBefore, null);
    }

    private static DcaRuleDecision decide(DcaRuleInputs in, BigDecimal plannedBefore, @Nullable SharedBuyPrice shared) {
        Screened screened = screen(in);
        if (screened.skipped() != null) return screened.skipped();
        BigDecimal basis = screened.basis();
        if (in.rule().direction() == OrderDirection.SELL) return sizeSell(in, basis, plannedBefore);
        return shared != null ? shared.plan(in, basis) : sizeBuy(in, basis, plannedBefore);
    }

    // 데이터·조건 판정 — 통과면 기준가, 아니면 skip. 기준가: SELL은 전일 종가, BUY는 max(전일 종가, 현재가)
    private record Screened(@Nullable BigDecimal basis, DcaRuleDecision.@Nullable Skipped skipped) {}

    private static Screened screen(DcaRuleInputs in) {
        DcaRule rule = in.rule();
        List<BigDecimal> closes = in.closes();
        BigDecimal prevClose = closes == null || closes.isEmpty() ? null : closes.getLast();
        if (prevClose == null || prevClose.signum() <= 0) {
            return new Screened(null, new DcaRuleDecision.Skipped(rule.ruleKey(), DcaSkipReason.DATA_UNAVAILABLE, "전일 종가 조회 실패", null));
        }
        BigDecimal basis = rule.direction() == OrderDirection.SELL ? prevClose : referencePriceForBuy(prevClose, in.currentPrice());
        Optional<DcaConditions.Failure> failure = DcaConditions.check(rule, in.currency(), closes, in.ledger(), in.fearGreed());
        return failure
                .map(f -> new Screened(basis, new DcaRuleDecision.Skipped(rule.ruleKey(), f.reason(), f.detail(), basis)))
                .orElseGet(() -> new Screened(basis, null));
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

    // 매수 수량 — 계획 수량 want = floor(회차 금액 / 기준가). 지정가는 캡가(기준가 × 1.05, LOO/LOC)
    // 가용 예수금이 want × 캡가에 모자라면 수량은 지키고 지정가를 floor(가용 / want)로 낮춘다(2026-12-26 결정 "수량 지키기")
    // 낮춘 지정가가 기준가보다 작을 때만 부족 정책: REJECT는 건너뛰고, PARTIAL은 floor(가용 / 캡가)주를 캡가로
    private static DcaRuleDecision sizeBuy(DcaRuleInputs in, BigDecimal basis, BigDecimal plannedBefore) {
        DcaRule rule = in.rule();
        BigDecimal cap = PriceCapPolicy.capFor(basis);
        BigDecimal want = buyWant(rule, basis);
        if (want.signum() == 0) return belowOneShare(in, basis, amountBelowBasis(in, basis));
        BigDecimal cash = in.availableCash().subtract(plannedBefore).max(BigDecimal.ZERO);
        if (cash.compareTo(want.multiply(cap)) >= 0) {
            return new DcaRuleDecision.Planned(rule.ruleKey(), rule.direction(), want, basis, cap);
        }
        BigDecimal lowered = cash.divide(want, PRICE_SCALE, RoundingMode.FLOOR);
        if (lowered.compareTo(basis) >= 0) {
            return new DcaRuleDecision.Planned(rule.ruleKey(), rule.direction(), want, basis, lowered);
        }
        BigDecimal affordable = cash.divide(cap, 0, RoundingMode.FLOOR);
        // PARTIAL이어도 1주조차 못 사면 INSUFFICIENT_BALANCE — 회차 금액 부족(BELOW_ONE_SHARE)과 구분
        if (rule.shortfall() == DcaShortfallPolicy.REJECT || affordable.signum() == 0) {
            return new DcaRuleDecision.Skipped(rule.ruleKey(), DcaSkipReason.INSUFFICIENT_BALANCE,
                    "필요 " + in.currency().display(want.multiply(lowestBuyLimit(basis))) + "(기준가 기준) > 가용 " + in.currency().display(cash), basis);
        }
        return new DcaRuleDecision.Planned(rule.ruleKey(), rule.direction(), affordable, basis, cap);
    }

    private static BigDecimal buyWant(DcaRule rule, BigDecimal basis) {
        return rule.sizing().amount().divide(basis, 0, RoundingMode.FLOOR);
    }

    // 같은 배치 매수 규칙 둘 이상의 공통 지정가 — 예수금이 전부를 캡가로는 못 사지만 기준가로는 살 수 있을 때만 쓴다
    // 비율 r = 예수금 / Σ(want × 최저 지정가), 지정가 = min(캡가, floor(최저 지정가 × r)). 최저 지정가 = 기준가를 센트로 올림
    // 기준가가 같으면(운영은 같은 종목·같은 현재가라 늘 같다) 지정가 = floor(예수금 / Σ want)로 모두 같다
    // 전부 캡가로 살 수 있거나(차례 판정과 같다) 기준가로도 모자라면(차례 판정의 부족 정책) null
    private record SharedBuyPrice(BigDecimal cash, BigDecimal floorTotal) {

        // batch: 접수 시점이 같은 규칙, plannedBefore: 앞 시점(개장) 규칙이 계획한 매수 금액
        static @Nullable SharedBuyPrice of(List<DcaRuleInputs> batch, BigDecimal plannedBefore) {
            BigDecimal cash = null;
            BigDecimal capTotal = BigDecimal.ZERO;
            BigDecimal floorTotal = BigDecimal.ZERO;
            int count = 0;
            for (DcaRuleInputs in : batch) {
                if (in.rule().direction() != OrderDirection.BUY) continue;
                Screened screened = screen(in);
                if (screened.skipped() != null) continue;
                BigDecimal want = buyWant(in.rule(), screened.basis());
                if (want.signum() == 0) continue;
                if (cash != null && cash.compareTo(in.availableCash()) != 0) return null; // 예수금 기준이 다르면 차례 판정
                cash = in.availableCash();
                capTotal = capTotal.add(want.multiply(PriceCapPolicy.capFor(screened.basis())));
                floorTotal = floorTotal.add(want.multiply(lowestBuyLimit(screened.basis())));
                count++;
            }
            if (count < 2) return null;
            cash = cash.subtract(plannedBefore).max(BigDecimal.ZERO);
            if (cash.compareTo(capTotal) >= 0 || cash.compareTo(floorTotal) < 0) return null;
            return new SharedBuyPrice(cash, floorTotal);
        }

        DcaRuleDecision plan(DcaRuleInputs in, BigDecimal basis) {
            DcaRule rule = in.rule();
            BigDecimal want = buyWant(rule, basis);
            if (want.signum() == 0) return belowOneShare(in, basis, amountBelowBasis(in, basis));
            BigDecimal limit = lowestBuyLimit(basis).multiply(cash).divide(floorTotal, PRICE_SCALE, RoundingMode.FLOOR)
                    .min(PriceCapPolicy.capFor(basis));
            return new DcaRuleDecision.Planned(rule.ruleKey(), rule.direction(), want, basis, limit);
        }
    }

    // 낮출 수 있는 가장 낮은 매수 지정가 — 기준가 이상인 센트 단위 가격(백테스트 부족분 충전도 이 값으로 필요 금액을 잡는다)
    public static BigDecimal lowestBuyLimit(BigDecimal basis) {
        return basis.setScale(PRICE_SCALE, RoundingMode.CEILING);
    }

    private static DcaRuleDecision belowOneShare(DcaRuleInputs in, BigDecimal basis, String detail) {
        return new DcaRuleDecision.Skipped(in.rule().ruleKey(), DcaSkipReason.BELOW_ONE_SHARE, detail, basis);
    }

    private static String amountBelowBasis(DcaRuleInputs in, BigDecimal basis) {
        return "회차 금액 < 기준가 " + in.currency().display(basis);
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
    public boolean needsCapCheck(PlanState state) { return false; } // 계획 시점 지정가 고정

}
