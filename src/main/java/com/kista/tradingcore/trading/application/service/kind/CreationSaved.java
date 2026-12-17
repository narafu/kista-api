package com.kista.tradingcore.trading.application.service.kind;

import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;

// 신규 전략 공통 저장(strategy·version·cycle·시작 position) 결과 — 종류별 상세 저장이 참조할 id 묶음
public record CreationSaved(Strategy strategy, StrategyVersion version, StrategyCycle cycle, CyclePosition initialPosition) {}
