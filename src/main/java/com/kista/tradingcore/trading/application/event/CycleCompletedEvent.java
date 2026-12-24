package com.kista.tradingcore.trading.application.event;

import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;

import java.util.UUID;

// 사이클 종료(holdings=0) 이벤트, 배치와 관리자 수동 체결 보정이 발행 — 발행처 트랜잭션 유무와 무관하게 리스너에서 알림 채널 라우팅 처리
// notify 리스너가 재조회 없이 바로 소비할 수 있도록 Account/Strategy 대신 필요한 스칼라만 담는다
public record CycleCompletedEvent(UUID userId, UUID accountId, String accountNickname,
                                   StrategyType strategyType, StrategyTicker ticker, CycleRestartPolicy cycleRestart,
                                   boolean manualCorrection) {} // 관리자 수동 체결 보정으로 종료 — 자동 시작이 켜져 있어도 전략이 일시정지된다
