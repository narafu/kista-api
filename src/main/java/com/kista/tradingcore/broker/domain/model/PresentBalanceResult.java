package com.kista.tradingcore.broker.domain.model;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyTicker;

import java.math.BigDecimal;
import java.util.List;
import org.springframework.modulith.NamedInterface;

// 증권사 보유 현황 — 종목별 보유와 통화별 예수금. 화면 평가금은 evaluationUsd()로 계산한다
@NamedInterface("api")
public record PresentBalanceResult(
        List<Item> items,      // 종목별 보유 — 전략 종목·1주 이상만
        BigDecimal depositUsd, // USD 예수금 — 원화 환산분 미포함 (Meritz: 외화추정예수금, Toss: USD 매수가능금액, Mock: 원장 예수금 합)
        BigDecimal depositKrw  // KRW 예수금 — 원화 그대로 (Meritz: 기준 예수금, Toss: KRW 매수가능금액, Mock: 0)
) {
    public PresentBalanceResult {
        items = List.copyOf(items);
        // 예수금은 통화 자릿수로 맞춘다 — 원화를 달러로 환산해 섞지 않는다(환율에 따라 달러 예수금이 흔들린다)
        depositUsd = Currency.USD.round(depositUsd);
        depositKrw = Currency.KRW.round(depositKrw);
    }

    @NamedInterface("api")
    public record Item(
            StrategyTicker ticker,   // 종목
            int holdings,            // 보유 수량(정수 주)
            BigDecimal currentPrice  // 현재가 (USD)
    ) {
        // 종목 평가금 — 현재가 × 수량을 달러 자릿수로 반올림
        BigDecimal evaluationUsd() {
            return Currency.USD.round(currentPrice.multiply(BigDecimal.valueOf(holdings)));
        }
    }

    // USD 평가금 — 종목별 금액을 먼저 반올림한 뒤 더한다(합한 뒤 반올림하지 않는다). 보유가 없으면 0
    public BigDecimal evaluationUsd() {
        return items.stream().map(Item::evaluationUsd).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
