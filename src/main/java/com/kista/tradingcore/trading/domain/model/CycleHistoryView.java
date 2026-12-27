package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.Currency;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.modulith.NamedInterface;

import java.math.BigDecimal;

// 사이클 이력 한 행 — 전략 이력(trading)·계좌 이력(stats)이 함께 쓰고, 이 record가 그대로 응답이라 필드를 바꾸면 API가 바뀐다
@NamedInterface("api")
@Schema(name = "CycleHistoryResponse")
@NullMarked // 응답으로 그대로 나간다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record CycleHistoryView(
        @Schema(description = "기록 시각 (ISO-8601)")
        String createdAt,        // ISO-8601 문자열
        @Schema(description = "종목 코드", example = "TQQQ")
        @Nullable String ticker,           // 종목 코드 (TQQQ, SOXL 등)
        @Schema(description = "전략 유형 (전략 삭제 등으로 알 수 없으면 null) — DCA도 원장 예수금 기준이다(원장 전환 전 행과 전환 전 등록 후 투자금 추가가 없는 사이클은 deposit 0)", example = "INFINITE")
        @Nullable String strategyType,     // 전략 유형 (INFINITE/PRIVACY/VR/DCA)
        @Schema(description = "보유 수량")
        BigDecimal holdings,     // 보유 수량
        @Schema(description = "종가 (null 가능)")
        @Nullable BigDecimal closingPrice, // 종가 (null 가능)
        @Schema(description = "평균 매입 단가 (보유수량 0이면 null)")
        @Nullable BigDecimal avgPrice,     // 평균 매입 단가 (보유수량 0이면 null)
        @Schema(description = "통합주문가능금액")
        BigDecimal deposit,   // 통합주문가능금액
        @Schema(description = "주식분할 반영이 추가한 환산 행이면 true — 매매가 아니라 보유 수량·평단을 분할 비율로 바꾼 기록이다(끝수 대금 행은 false)")
        boolean splitConversion  // 분할 환산 행 여부
) {
    // 예수금만 계좌 통화 자릿수로 반올림한다(가격·수량은 그대로)
    public static CycleHistoryView of(CyclePositionHistoryEntry e, Currency currency) {
        return new CycleHistoryView(
                e.createdAt().toString(),
                e.ticker() != null ? e.ticker().name() : null,
                e.strategyType() != null ? e.strategyType().name() : null,
                e.holdings(),
                e.closingPrice(),
                e.avgPrice(),
                currency.round(e.deposit()),
                e.splitConversion()
        );
    }
}
