package com.kista.tradingcore.trading.adapter.in.web.dto;

import com.kista.tradingcore.trading.domain.creation.VrRampInput;
import com.kista.tradingcore.trading.domain.model.ReconfigureVrCommand;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

// VR 전략 운영 중 재설정 요청 — 모든 필드 optional(미지정=현재 활성 버전 값 상속), 강한 검증은 서비스 계층에서 수행
public record VrConfigRequest(
        @Schema(description = "밴드 폭 (%) — 미지정 시 현재값 유지", example = "15.00")
        @Nullable BigDecimal bandWidth,
        @Schema(description = "리밸런싱 주기 (주) — 미지정 시 현재값 유지", example = "4")
        @Nullable Integer intervalWeeks,
        @Schema(description = "주기당 추가 예수금 (USD, 음수=인출) — 미지정 시 현재값 유지", example = "0")
        @Nullable Integer recurringAmount,
        @Schema(description = "램프: 경과 0주 gradient — 미지정 시 현재값 유지", example = "10")
        @Nullable Integer initialGradient,
        @Schema(description = "램프: gradient 유예 주수 — 미지정 시 현재값 유지", example = "52")
        @Nullable Integer gGraceWeeks,
        @Schema(description = "램프: gradient 단계 주기 — 미지정 시 현재값 유지", example = "26")
        @Nullable Integer gStepWeeks,
        @Schema(description = "램프: gradient 상한 — 미지정 시 현재값 유지", example = "20")
        @Nullable Integer gMax,
        @Schema(description = "램프: 경과 0주 poolLimitRate — 미지정 시 현재값 유지", example = "0.75")
        @Nullable BigDecimal initialPoolLimitRate,
        @Schema(description = "램프: poolLimitRate 유예 주수 — 미지정 시 현재값 유지", example = "52")
        @Nullable Integer pGraceWeeks,
        @Schema(description = "램프: poolLimitRate 단계 주기 — 미지정 시 현재값 유지", example = "26")
        @Nullable Integer pStepWeeks,
        @Schema(description = "램프: poolLimitRate 하한 — 미지정 시 현재값 유지", example = "0.50")
        @Nullable BigDecimal poolLimitFloor,
        @Schema(deprecated = true, description = "투자금 추가: 매수단가 편입할 주식 수 (null=추가 없음) — capital-injection/capital-withdrawal 사용. ui S9 배포 뒤 제거", example = "10")
        @Min(value = 0, message = "추가할 주식 수는 0 이상이어야 합니다.") @Nullable Integer injectShares,
        @Schema(deprecated = true, description = "투자금 추가: 위 주식의 매수단가 (injectShares>0이면 필수) — capital-injection/capital-withdrawal 사용. ui S9 배포 뒤 제거", example = "45.50")
        @Nullable BigDecimal injectSharePrice,
        @Schema(deprecated = true, description = "투자금 추가: 추가 예수금 (USD, null/0=추가 없음) — capital-injection/capital-withdrawal 사용. ui S9 배포 뒤 제거", example = "500.00")
        @Nullable BigDecimal injectDeposit,
        @Schema(deprecated = true, description = "투자금 인출: 보유 수량에서 차감할 주식 수 (null=인출 없음, 보유 수량 초과 불가) — capital-injection/capital-withdrawal 사용. ui S9 배포 뒤 제거", example = "5")
        @Min(value = 0, message = "인출할 주식 수는 0 이상이어야 합니다.") @Nullable Integer withdrawShares,
        @Schema(deprecated = true, description = "투자금 인출: 예수금 차감액 (USD, null/0=인출 없음, 보유 예수금 초과 불가) — capital-injection/capital-withdrawal 사용. ui S9 배포 뒤 제거", example = "200.00")
        @Nullable BigDecimal withdrawDeposit
) {
    public ReconfigureVrCommand toCommand() {
        return new ReconfigureVrCommand(bandWidth, intervalWeeks, recurringAmount,
                new VrRampInput(initialGradient, gGraceWeeks, gStepWeeks, gMax,
                        initialPoolLimitRate, pGraceWeeks, pStepWeeks, poolLimitFloor),
                injectShares, injectSharePrice, injectDeposit,
                withdrawShares, withdrawDeposit);
    }
}
