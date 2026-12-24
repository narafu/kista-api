package com.kista.tradingcore.trading.application.event;

import java.util.UUID;

// 사용자별 장 마감 알림 (UserNotificationPort.notifyMarketClose) — MarketHolidayEvent(관리자·휴장 알림)와는 별개 이벤트
public record MarketCloseEvent(UUID userId) {}
