// trading 모듈의 공개 계약 일부 — 매매 알림 이벤트 15종 + stats 캐시 무효화용 StrategyCapitalChanged(CycleCompleted/CycleRotationFailed/DcaRoundSkipped/InsufficientBalance/MarketClose/MarketHoliday/MarketOpen/NewCycleStarted/OrderCancelFailed/PreOpenShortageWarning/SeedShortage/StrategyAutoPaused/TradingError/TradingProblem/TradingReportReady).
// StrategyCapitalChanged는 stats만 구독하고(사용자 캐시 무효화), 나머지 15종은 이 모듈의 adapter/out/notify가 구독한다(TradingReportReady는 stats도 캐시 무효화용으로 구독). "events" 이름으로 공개된다.
@org.springframework.modulith.NamedInterface("events")
package com.kista.tradingcore.trading.application.event;
