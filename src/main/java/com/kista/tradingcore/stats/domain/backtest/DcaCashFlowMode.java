package com.kista.tradingcore.stats.domain.backtest;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.springframework.modulith.NamedInterface;

// DCA 백테스트 현금 흐름 방식 — 운영 DCA엔 없는 백테스트 전용 개념(운영은 시작 예수금·수동 투입만 소진)
@Getter
@RequiredArgsConstructor
@NamedInterface("api")
public enum DcaCashFlowMode {
    SEED_ONLY("시작 예수금만 사용"),          // 운영과 같음 — 바닥나면 매수 회차를 건너뛴다
    DEPOSIT_PER_ROUND("매수 회차마다 입금");  // 매수 실행일마다 고정 금액 규칙 합계를 입금하고 원금에 더한다

    // 요청에서 생략했을 때 쓰는 값 — 적립식의 보통 의미(사용자 결정 2026-12-15). 메타 dcaCashFlowModeDefault도 이 값을 내보낸다
    public static final DcaCashFlowMode DEFAULT = DEPOSIT_PER_ROUND;

    private final String label; // 한국어 표시 이름
}
