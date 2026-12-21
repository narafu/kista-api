package com.kista.tradingcore.matching.domain.strategy;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.matching.domain.model.AccountBalance;

import java.time.LocalDate;
import java.util.UUID;

// 전략 계산 공통 입력 — execute/preview/백테스트 공용
// ticker: 거래 종목 — Strategy 전체가 아닌 커널이 실제로 쓰는 값만 주입(matching↔trading 순환 방지)
// accountId: 로그 식별자 (백테스트는 계좌가 없어 null)
public record PlanCommon(AccountBalance balance, StrategyTicker ticker, LocalDate tradeDate, UUID accountId) {}
