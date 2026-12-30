package com.kista.tradingcore.matching.domain.strategy;

import com.kista.shared.kernel.DcaOperator;
import com.kista.shared.kernel.DcaSkipReason;
import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.matching.domain.model.DcaCondition;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.DcaIndicators;
import com.kista.tradingcore.matching.domain.model.DcaRule;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

// DCA 조건 판정 커널 — DcaCycleOrderStrategy가 쓰는 순수 계산
public final class DcaConditions {

    private static final int INDICATOR_SCALE = 2; // 지표값(RSI·공포탐욕지수) 표시 자릿수 — 금액 아님

    private DcaConditions() {}

    // 조건 1개 평가 결과 — passed=false면 detail이 skip 사유
    private record Evaluation(boolean passed, String detail) {}

    // 조건 판정 실패 — 지표 계산 불가(DATA_UNAVAILABLE) 또는 미충족(CONDITION_NOT_MET)
    public record Failure(DcaSkipReason reason, String detail) {}

    // 전부 통과면 empty. 지표 계산 불가 → 미충족 순. closes는 호출부가 전일 종가 유효성을 확인한 목록, AVG_PRICE는 원장(ledger) 평단 기준
    public static Optional<Failure> check(DcaRule rule, Currency currency, List<BigDecimal> closes, AccountBalance ledger, BigDecimal fearGreed) {
        int amountScale = currency.amountScale();
        // 모든 조건 지표값을 먼저 계산 — 하나라도 계산 불가면 다른 조건과 무관하게 DATA_UNAVAILABLE
        List<Evaluation> evaluations = new ArrayList<>();
        for (DcaCondition cond : rule.conditions()) {
            Optional<Evaluation> e = evaluate(cond, closes, ledger, fearGreed, amountScale);
            if (e.isEmpty()) return Optional.of(new Failure(DcaSkipReason.DATA_UNAVAILABLE, dataFailure(cond)));
            evaluations.add(e.get());
        }
        return evaluations.stream().filter(e -> !e.passed()).findFirst()
                .map(f -> new Failure(DcaSkipReason.CONDITION_NOT_MET, f.detail()));
    }

    // 조건 1개 평가 — 지표 계산 불가면 empty
    private static Optional<Evaluation> evaluate(DcaCondition cond, List<BigDecimal> closes,
                                                 AccountBalance ledger, BigDecimal fearGreed, int amountScale) {
        BigDecimal prevClose = closes.getLast();
        String close = "전일 종가 " + money(prevClose, amountScale);
        return switch (cond.indicator()) {
            case SMA -> DcaIndicators.sma(closes, cond.smaPeriod())
                    .map(v -> compare(cond.operator(), prevClose, v, close, "SMA(" + cond.smaPeriod() + ") " + money(v, amountScale)));
            case RSI -> DcaIndicators.rsiWilder(closes, DcaIndicators.RSI_PERIOD)
                    .map(v -> compare(cond.operator(), v, cond.threshold(), "RSI(" + DcaIndicators.RSI_PERIOD + ") " + indicator(v), plain(cond.threshold())));
            case AVG_PRICE -> evaluateAvgPrice(cond, prevClose, ledger, close, amountScale);
            case FEAR_GREED -> Optional.ofNullable(fearGreed)
                    .map(v -> compare(cond.operator(), v, cond.threshold(), "공포탐욕지수 " + indicator(v), plain(cond.threshold())));
        };
    }

    // 보유 0은 통과 처리 — BUY는 첫 매수 허용, SELL은 뒤 단계 NO_HOLDINGS로 보고 (spec 5.2)
    private static Optional<Evaluation> evaluateAvgPrice(DcaCondition cond, BigDecimal prevClose, AccountBalance ledger, String close, int amountScale) {
        if (ledger.holdings().signum() <= 0) return Optional.of(new Evaluation(true, null));
        if (ledger.avgPrice() == null || ledger.avgPrice().signum() <= 0) return Optional.empty();
        BigDecimal n = cond.threshold();
        BigDecimal target = ledger.avgPrice().multiply(BigDecimal.ONE.add(n.movePointLeft(2))).setScale(amountScale, RoundingMode.HALF_UP);
        String sign = n.signum() < 0 ? "−" : "+";
        String rhs = "평단 " + money(ledger.avgPrice(), amountScale) + " × (1 " + sign + " " + plain(n.abs()) + "%) = " + money(target, amountScale);
        return Optional.of(compare(cond.operator(), prevClose, target, close, rhs));
    }

    private static Evaluation compare(DcaOperator op, BigDecimal left, BigDecimal right, String leftLabel, String rightLabel) {
        boolean passed = op.test(left, right);
        return new Evaluation(passed, passed ? null : leftLabel + " " + negatedSymbol(op) + " " + rightLabel);
    }

    // 미충족 표시용 — 조건의 반대 관계
    private static String negatedSymbol(DcaOperator op) {
        return switch (op) {
            case LTE -> ">";
            case LT -> "≥";
            case GTE -> "<";
            case GT -> "≤";
        };
    }

    private static String dataFailure(DcaCondition cond) {
        return switch (cond.indicator()) {
            case SMA -> "SMA(" + cond.smaPeriod() + ") 계산용 일봉 부족";
            case RSI -> "RSI(" + DcaIndicators.RSI_PERIOD + ") 계산용 일봉 부족";
            case AVG_PRICE -> "보유 평단 조회 실패";
            case FEAR_GREED -> "공포탐욕지수 조회 실패";
        };
    }

    // 가격·금액 표시 — 시장 견적 통화 자릿수
    static String money(BigDecimal v, int scale) { return v.setScale(scale, RoundingMode.HALF_UP).toPlainString(); }

    // 지표값 표시 — 금액이 아니므로 통화 자릿수와 무관
    static String indicator(BigDecimal v) { return v.setScale(INDICATOR_SCALE, RoundingMode.HALF_UP).toPlainString(); }

    static String plain(BigDecimal v) { return v.stripTrailingZeros().toPlainString(); }
}
