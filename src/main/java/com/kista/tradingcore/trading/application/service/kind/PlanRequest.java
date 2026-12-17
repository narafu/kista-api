package com.kista.tradingcore.trading.application.service.kind;

import com.kista.tradingcore.matching.domain.strategy.DcaInput;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;

import java.math.BigDecimal;
import java.time.LocalDate;

// 종류별 입력 조립 요청 — CycleOrderComputer.compute의 인자 중 입력 조립에 쓰이는 것만 묶는다
// cycle: 진행 중 사이클(INFINITE·PRIVACY는 없을 수 있음), currentPrice: 실주문 기준가(미리보기는 null)
// privacyBase: PRIVACY 기준매매표(없으면 null), dcaInputs: 호출부가 수집한 DCA 회차 입력(없으면 null)
public record PlanRequest(Strategy strategy, StrategyCycle cycle, LocalDate tradeDate,
                          BigDecimal prevClosePrice, BigDecimal currentPrice,
                          PrivacyTradeBase privacyBase, DcaInput dcaInputs) {
}
