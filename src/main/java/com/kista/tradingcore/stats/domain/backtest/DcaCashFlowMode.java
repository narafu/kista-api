package com.kista.tradingcore.stats.domain.backtest;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

// DCA 백테스트 현금 흐름 방식 — 운영 DCA엔 없는 백테스트 전용 개념(운영은 시작 예수금·수동 투입만 소진)
@Getter
@RequiredArgsConstructor
public enum DcaCashFlowMode {
    SEED_ONLY("시작 예수금만 사용"),          // 운영과 같음 — 바닥나면 매수 회차를 건너뛴다
    DEPOSIT_PER_ROUND("매수 회차마다 입금");  // 매수 실행일마다 고정 금액 규칙 합계를 입금하고 원금에 더한다

    private final String label; // 한국어 표시 이름
}
