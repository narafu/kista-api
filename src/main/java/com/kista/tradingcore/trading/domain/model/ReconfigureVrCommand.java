package com.kista.tradingcore.trading.domain.model;

import com.kista.tradingcore.trading.domain.creation.VrRampInput;

import java.math.BigDecimal;

// VR 전략 운영 중 재설정 인바운드 파라미터 — 모두 nullable(미지정=현재 활성 버전 값 상속). 투자금 추가·인출은 capital-injection/withdrawal 경로(CapitalLedgerService)
public record ReconfigureVrCommand(
        BigDecimal bandWidth,             // 밴드 폭 (%) — 미지정 시 현재값 유지
        Integer intervalWeeks,            // 리밸런싱 주기 (주) — 미지정 시 현재값 유지
        Integer recurringAmount,          // 주기당 추가 예수금 (USD, 음수=인출) — 미지정 시 현재값 유지
        VrRampInput vrRamp                // 램프 8파라미터 — 미지정 필드는 현재값 유지 (null이면 NONE)
) {
    public ReconfigureVrCommand {
        if (vrRamp == null) {
            vrRamp = VrRampInput.NONE; // 램프 전부 현재값 유지
        }
    }
}
