package com.kista.api.benchmark.domain.model;

import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.stats.domain.model.InvestmentPointsResult;

import java.time.LocalDate;
import java.util.List;

// 벤치마크 비교 입력인 투자 성과 시리즈 — trading-core 조회 결과(InvestmentPointsResult)를 benchmark 모델로 한 번에 옮긴다
public record InvestmentSeries(
        List<InvestmentPoint> points,
        LocalDate effectiveFrom,
        LocalDate effectiveTo,
        StrategyRef selectedStrategy,   // STRATEGY scope일 때만 채워진다
        Currency currency               // 투자 통화 — STRATEGY=전략 계좌 통화, PORTFOLIO=요청 통화
) {

    public static InvestmentSeries from(InvestmentPointsResult r) {
        List<InvestmentPoint> points = r.points().stream()
                .map(p -> new InvestmentPoint(p.baseDate(), p.investmentIndex(), p.periodReturn()))
                .toList();
        // Strategy 필드 중 벤치마크 화면이 쓰는 id/type/ticker만 싣고 통화는 계좌 통화(result.currency)를 쓴다
        StrategyRef strategy = r.selectedStrategy() == null ? null
                : new StrategyRef(r.selectedStrategy().id(), r.selectedStrategy().type(), r.selectedStrategy().ticker(), r.currency());
        return new InvestmentSeries(points, r.effectiveFrom(), r.effectiveTo(), strategy, r.currency());
    }
}
