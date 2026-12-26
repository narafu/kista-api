package com.kista.tradingcore.stats.domain.backtest;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.modulith.NamedInterface;

// DCA 백테스트 현금 흐름 방식 — 운영 DCA엔 없는 백테스트 전용 개념(운영은 시작 예수금·수동 투입만 소진)
@Getter
@RequiredArgsConstructor
@NamedInterface("api")
public enum DcaCashFlowMode {
    // 운영과 같음 — 바닥나면 매수 회차를 건너뛴다
    SEED_ONLY("시작 예수금만 사용", "예수금 안에서만 매수하고, 바닥나면 그 회차를 건너뜁니다."),
    // 매수 실행일마다 고정 금액 규칙 합계를 입금하고 원금에 더한다 — 계획 수량 × 기준가에 모자라면 부족분도 넣는다(지정가는 예수금에 맞춰 낮춘다)
    DEPOSIT_PER_ROUND("매수 회차마다 입금",
            "매수하는 날마다 금액 규칙의 합계를 새로 넣습니다. 예수금이 지정가 여유분(5%)까지 채우지 못하면 지정가를 낮춰 계획 수량을 냅니다. 조건이 안 맞아 사지 않은 날의 입금은 현금으로 남습니다. 예수금은 비워도 됩니다.");

    // 요청에서 생략했을 때 쓰는 값 — 적립식의 보통 의미(사용자 결정 2026-12-15). 메타 dcaCashFlowModeDefault도 이 값을 내보낸다
    public static final DcaCashFlowMode DEFAULT = DEPOSIT_PER_ROUND;

    private final String label;       // 한국어 표시 이름
    private final String description; // 선택 시 보이는 설명 — 메타 dcaCashFlowModes[].description
}
