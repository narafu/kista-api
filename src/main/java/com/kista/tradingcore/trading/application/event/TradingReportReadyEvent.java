package com.kista.tradingcore.trading.application.event;

import com.kista.tradingcore.trading.domain.model.TradeLegSummary;
import com.kista.tradingcore.trading.domain.model.TradingReport;

import java.util.List;
import java.util.UUID;

// 매매 리포트/SSE 알림 발행 이벤트 — 결산 수신 여부는 notify가 설정으로 정하고, SSE는 항상 executions를 순회 발송
// notify 리스너가 재조회 없이 바로 소비할 수 있도록 Account 대신 accountNickname, List<Execution> 대신 TradeLegSummary를 담는다
// strategyId는 SSE 이벤트 대상 전략 식별용
public record TradingReportReadyEvent(UUID userId, UUID accountId, UUID strategyId, String accountNickname,
                                       TradingReport report, List<TradeLegSummary> executions) {}
