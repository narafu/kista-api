package com.kista.tradingcore.trading.application.event;

import com.kista.shared.kernel.StrategyTicker;

import java.math.BigDecimal;

// 다음 사이클 투자금 부족 관리자 알림
public record SeedShortageEvent(String accountNickname, // 계좌 별칭
                                StrategyTicker ticker,  // 종목
                                BigDecimal seed,        // 다음 사이클 투자금
                                boolean started) {}     // true: 최소금액 미달이지만 사이클을 시작함, false: 1주도 못 사 전략을 일시정지함
