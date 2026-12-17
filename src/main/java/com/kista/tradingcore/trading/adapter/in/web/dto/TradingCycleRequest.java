package com.kista.tradingcore.trading.adapter.in.web.dto;

import com.kista.tradingcore.trading.domain.creation.VrRampInput;
import com.kista.tradingcore.trading.domain.model.RegisterStrategyCommand;
import com.kista.tradingcore.trading.domain.model.UpdateStrategyCommand;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;

import java.math.BigDecimal;
import java.time.LocalDate;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.CycleRestartInput;
import org.jspecify.annotations.Nullable;

public record TradingCycleRequest(
        @Schema(description = "전략 종류 (등록 시 필수)", example = "INFINITE")
        @NotNull(message = "전략 종류는 필수입니다.") StrategyType type,
        @Schema(description = "거래 종목 (null이면 런타임 기본값, PRIVACY=SOXL/VR=TQQQ 외 명시값은 400)", example = "TQQQ")
        @Nullable StrategyTicker ticker,
        @Schema(description = "초기 입금액 (PRIVACY: 배수 자동 산출 기준, VR: 예수금=초기 pool, DCA: 시작 원장 예수금 — 계좌 통화, 0 이상, 생략=0)", example = "2000.00")
        @Nullable BigDecimal initialDeposit,
        @Schema(description = "사이클 종료 후 새 사이클 자동 시작 여부 (등록: null이면 false, 수정: null이면 유지 — VR·DCA는 false만 허용)", example = "true")
        @Nullable Boolean cycleAutoStart,
        @Schema(description = "새 사이클에 넣을 직전 사이클 수익 비율(%) 0~100 — 100=수익 전액 재투자, 0=시작 금액 유지(손실 땐 남은 금액). 등록: null이면 100, 수정: null이면 유지 — VR·DCA는 지정 불가", example = "100", minimum = "0", maximum = "100")
        @Nullable Integer cycleReinvestPercent,
        @Schema(description = "분할 수 (null이면 런타임 기본값)", example = "20")
        @Nullable Integer divisionCount,
        @Schema(description = "중간부터 시작 — 등록 시점 기존 보유 수량 (null/0이면 빈 포지션에서 시작, 정수 — 숫자 또는 소수 문자열)", example = "10")
        @Nullable BigDecimal initialHoldings,
        @Schema(description = "중간부터 시작 — 등록 시점 기존 평단가 (initialHoldings>0이면 필수)", example = "45.50")
        @Nullable BigDecimal initialAvgPrice,
        // VR 전용 필드 (비VR 등록 시 null — 필수 제약 없음, 서비스 검증)
        @Schema(description = "VR: 리밸런싱 주기 (주 단위, 1 이상)", example = "4")
        @Nullable Integer intervalWeeks,
        @Schema(description = "VR: 매수·매도 사다리 밴드 폭 (%, 예: 15.00)", example = "15.00")
        @Nullable BigDecimal bandWidth,
        @Schema(description = "VR: 주기당 추가 예수금 (USD, 음수=인출, 0=없음)", example = "0")
        @Nullable Integer recurringAmount,
        // VR 램프 파라미터 (모두 생략 가능 — 생략 시 recurringAmount 부호 파생 기본값 + 52주 유예 + 단계 주기 gradient 52주/poolLimitRate 26주 적용)
        @Schema(description = "VR: 램프 시작 시점 gradient(G) 값 (생략 시 인출식=40, 그 외=10)", example = "10")
        @Nullable Integer initialGradient,
        @Schema(description = "VR: gradient 램프 시작 전 유예 주수 (생략 시 52)", example = "52")
        @Nullable Integer gGraceWeeks,
        @Schema(description = "VR: gradient가 한 단계(1) 상승하는 주기 (생략 시 52)", example = "52")
        @Nullable Integer gStepWeeks,
        @Schema(description = "VR: gradient 램프 상한값 (생략 시 적립식/거치식=20, 인출식=50)", example = "20")
        @Nullable Integer gMax,
        @Schema(description = "VR: 램프 시작 시점 poolLimitRate 값 (생략 시 적립식=1.0/거치식=0.75/인출식=0.1)", example = "0.75")
        @Nullable BigDecimal initialPoolLimitRate,
        @Schema(description = "VR: poolLimitRate 램프 시작 전 유예 주수 (생략 시 52)", example = "52")
        @Nullable Integer pGraceWeeks,
        @Schema(description = "VR: poolLimitRate가 한 단계(5%p) 하강하는 주기 (생략 시 26)", example = "26")
        @Nullable Integer pStepWeeks,
        @Schema(description = "VR: poolLimitRate 램프 하한값 (생략 시 적립식/거치식=0.5, 인출식=0.1)", example = "0.50")
        @Nullable BigDecimal poolLimitFloor,
        @Schema(description = "시작예정일, 기본값=오늘, 오늘 이후만 허용", example = "2026-08-01")
        @Nullable LocalDate scheduledStartDate,
        @Schema(description = "VR: 초기 V값 직접 지정 (지정 시 전일종가×보유수량 계산을 대체, 생략 시 평가금 기준. 첫 매수 후 산정하려면 평가금·예수금과 함께 생략)", example = "5000.00")
        @Nullable BigDecimal initialVrValue,
        @Schema(description = "DCA 설정 (type=DCA일 때 필수, 그 외 무시)")
        @Valid @Nullable DcaConfigRequest dca
) {
    public RegisterStrategyCommand toRegisterCommand() {
        return new RegisterStrategyCommand(type, ticker, initialDeposit, cycleRestart(),
                divisionCount,
                initialHoldings, initialAvgPrice,
                intervalWeeks, bandWidth,
                recurringAmount,
                new VrRampInput(initialGradient, gGraceWeeks, gStepWeeks, gMax,
                        initialPoolLimitRate, pGraceWeeks, pStepWeeks, poolLimitFloor),
                scheduledStartDate, initialVrValue,
                dca != null ? dca.toDomain() : null);
    }

    public UpdateStrategyCommand toUpdateCommand() {
        return new UpdateStrategyCommand(cycleRestart(), initialDeposit);
    }

    // 두 필드를 그대로 묶는다 — null 해석(등록 기본값·수정 유지)은 서비스가 한다
    private CycleRestartInput cycleRestart() {
        return new CycleRestartInput(cycleAutoStart, cycleReinvestPercent);
    }
}
