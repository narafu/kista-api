package com.kista.tradingcore.stats.adapter.in.web.dto;

import com.kista.tradingcore.broker.domain.model.PresentBalanceResult;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// 증권사 보유 현황 응답 — 계좌 상세의 증권사 기준 예수금·평가금만 내린다.
// summary로 감싼 구조와 필드 이름은 배포된 kista-ui가 읽으므로 유지한다
public record PortfolioSummaryResponse(
        @Schema(description = "계좌 증권사 기준 요약")
        SummaryDto summary  // 증권사 기준 예수금·평가금
) {

    @Schema(name = "PortfolioSummaryDto")
    public record SummaryDto(
            @Schema(description = "USD 예수금 (원화 환산분 미포함, 토스는 USD 매수가능금액)")
            BigDecimal deposit,     // USD 예수금 — 원화 예수금은 depositKrw로 따로 내린다
            @Schema(description = "KRW 예수금 (원화 그대로, 토스는 KRW 매수가능금액)")
            BigDecimal depositKrw,  // KRW 예수금 — 달러로 환산하지 않는다
            @Schema(description = "USD 평가금 (종목별 현재가 × 보유 수량 합계, 현재가를 모르는 종목이 있으면 null)")
            @Nullable BigDecimal posEvalUsd   // USD 평가금 — 일부만 더한 값을 내리지 않는다
    ) {}

    public static PortfolioSummaryResponse from(PresentBalanceResult balance) {
        return new PortfolioSummaryResponse(
                new SummaryDto(balance.depositUsd(), balance.depositKrw(), balance.evaluationUsd()));
    }
}
