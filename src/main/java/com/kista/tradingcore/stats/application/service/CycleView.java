package com.kista.tradingcore.stats.application.service;

import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

// 사이클 + 소속 전략 조인 뷰 — 원금 = 개장 시가 평가 + 추가·인출 합계(매매 계약 startAmount는 쓰지 않음), 자산 = 예수금 + 보유 평가액(시드 점유 전략 공통)
record CycleView(StrategyCycle cycle, Strategy strategy, List<CycleCapitalEvent> events, Currency currency) {

    boolean closed() {
        return cycle.isEnded();
    }

    BigDecimal principal() {
        return cycle.openAmount().add(CapitalLedgerTimeline.principalDeltaTotal(events));
    }

    // date(KST) 시점의 원금 — 그 뒤 추가·인출분을 현재 원금에서 되돌린다
    BigDecimal principalOn(LocalDate date) {
        return principal().subtract(CapitalLedgerTimeline.principalDeltaAfter(events, date));
    }

    // 구간 손익(종료 − 시작) — 종료 사이클 전용(진행 중이면 endAmount가 null). 평균 수익률·성과 목록·체인 보정 기준
    BigDecimal periodPnl() {
        return cycle.endAmount().subtract(principal());
    }
}
