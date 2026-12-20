package com.kista.tradingcore.stats.adapter.in.web.dto;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.stats.domain.backtest.BacktestCommand;
import com.kista.tradingcore.trading.domain.creation.VrRampInput;
import com.kista.tradingcore.trading.domain.model.CycleRestartInput;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import org.jspecify.annotations.Nullable;
import org.springframework.format.annotation.DateTimeFormat;

import java.math.BigDecimal;
import java.time.LocalDate;

// 시드 전략 백테스트 쿼리(GET /api/backtest) — 컨트롤러가 @ParameterObject로 받아 커맨드로 바꾼다. 쿼리 이름이 곧 와이어 계약이다
// 기본값은 정하지 않는다(생략은 null, 스펙에선 선택 파라미터가 nullable로 나온다 — DateRangeQuery와 같은 관례) — 시드·입출금액 0, 램프·재시작 정책 기본값은 BacktestCommand가 정한다
public record BacktestQuery(
        @NotNull(message = "전략 종류는 필수입니다.") @Schema(requiredMode = Schema.RequiredMode.REQUIRED) StrategyType type,     // 전략 종류
        @NotNull(message = "종목은 필수입니다.") @Schema(requiredMode = Schema.RequiredMode.REQUIRED) StrategyTicker ticker, // 종목
        @NotNull(message = "시작일은 필수입니다.") @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,                       // 시작일
        @NotNull(message = "종료일은 필수입니다.") @Schema(requiredMode = Schema.RequiredMode.REQUIRED)
        @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,                         // 종료일
        @Schema(defaultValue = "0") @Nullable BigDecimal seed,                // 시작 예수금 (생략 0)
        @Nullable Integer divisionCount,                                      // INFINITE 분할 수
        @Nullable BigDecimal vrBandWidth,                                     // VR 밴드 폭
        @Nullable Integer vrIntervalWeeks,                                    // VR 리밸런싱 주기
        @Schema(defaultValue = "0") @Nullable Integer vrRecurringAmount,      // VR 주기당 입출금액 (생략 0)
        @Nullable BigDecimal vrInitialValue,                                  // VR 초기 V값
        @Nullable Integer initialHoldings,                                    // 시작 보유 수량
        @Nullable BigDecimal initialAvgPrice,                                 // 시작 평단가
        // VR 램프 8파라미터 — 미지정 시 운영 전략 등록과 같은 recurringAmount별 기본값
        @Nullable Integer vrInitialGradient,
        @Nullable Integer vrGGraceWeeks,
        @Nullable Integer vrGStepWeeks,
        @Nullable Integer vrGMax,
        @Nullable BigDecimal vrInitialPoolLimitRate,
        @Nullable Integer vrPGraceWeeks,
        @Nullable Integer vrPStepWeeks,
        @Nullable BigDecimal vrPoolLimitFloor,
        // INFINITE/PRIVACY 사이클 종료 후 재시작 정책 — 미지정 시 자동 시작·수익 전액 재투자, VR은 무시
        @Nullable Boolean cycleAutoStart,
        @Nullable Integer cycleReinvestPercent) {

    public BacktestCommand toCommand() {
        VrRampInput ramp = new VrRampInput(vrInitialGradient, vrGGraceWeeks, vrGStepWeeks, vrGMax,
                vrInitialPoolLimitRate, vrPGraceWeeks, vrPStepWeeks, vrPoolLimitFloor);
        return new BacktestCommand(type, ticker, from, to, seed, divisionCount, vrBandWidth, vrIntervalWeeks,
                vrRecurringAmount, vrInitialValue, initialHoldings, initialAvgPrice, ramp,
                new CycleRestartInput(cycleAutoStart, cycleReinvestPercent));
    }
}
