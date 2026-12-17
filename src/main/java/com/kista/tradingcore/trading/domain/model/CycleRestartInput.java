package com.kista.tradingcore.trading.domain.model;

import org.jspecify.annotations.Nullable;

// 등록·수정 요청의 재시작 정책 입력 — 각 값이 null이면 기준 정책(등록: STOP, 수정: 현재 값)을 따른다
public record CycleRestartInput(
        @Nullable Boolean autoStart,   // 사이클 종료 후 자동 시작 여부
        @Nullable Integer reinvestRate // 수익 재투자 비율(%) 0~100
) {
    // 아무 값도 지정하지 않았는지 — 미지원 전략(VR·DCA) 거부 판정용
    public boolean isEmpty() {
        return autoStart == null && reinvestRate == null;
    }

    // 기준 정책 위에 지정한 값만 덮어쓴다 — 비율 범위 위반은 CycleRestartPolicy가 IllegalArgumentException
    public CycleRestartPolicy applyTo(CycleRestartPolicy base) {
        return new CycleRestartPolicy(
                autoStart != null ? autoStart : base.autoStart(),
                reinvestRate != null ? reinvestRate : base.reinvestRate());
    }
}
