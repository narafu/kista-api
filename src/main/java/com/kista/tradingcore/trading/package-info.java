// trading 실행 엔진(주문/사이클 실행 이력/주문생성 전략 계열) 모듈 — "domain"(domain.model+domain.creation)·"port"(application.port.output)·"schedule"(adapter.in.schedule)·"event"(application.event)·"api"(application.service의 StrategyService·TradingPolicyService·ManualTradeCorrectionService·AccountLedgerTotalsService) 5개 NamedInterface 공개, 그 밖의 application.service와 adapter.out.*은 internal. 통계·백테스트는 stats, 매매 알림은 notify 모듈로 분리됐다.
@org.springframework.modulith.ApplicationModule(id = "trading")
package com.kista.tradingcore.trading;
