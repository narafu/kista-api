package com.kista.stats.domain.model;

import com.kista.kernel.Currency;
import com.kista.trading.domain.model.CyclePositionHistoryEntry;

// 전략별 최신 포지션 + 계좌 통화 (관리자 /status)
public record PortfolioPosition(CyclePositionHistoryEntry position, Currency currency) {}
