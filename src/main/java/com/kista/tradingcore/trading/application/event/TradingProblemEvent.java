package com.kista.tradingcore.trading.application.event;

import java.util.UUID;

// 매매 문제 사용자 알림 — 단계 실패·주문 건너뜀·사이클 전환 보류. 증권사 응답 같은 내부 정보를 넣지 않은 고정 문장만 싣는다
public record TradingProblemEvent(UUID userId,       // 알림 수신 사용자
                                  String title,      // 알림 제목
                                  String message) {} // 계좌·종목을 붙인 본문
