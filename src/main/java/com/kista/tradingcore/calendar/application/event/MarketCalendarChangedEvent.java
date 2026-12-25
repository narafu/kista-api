package com.kista.tradingcore.calendar.application.event;

// 이미 적재된 오늘 이후 날짜의 개장 여부·시각이 갱신으로 바뀌었다 — 바뀐 날은 예약이 조용히 취소·변경되므로 관리자가 대조하게 한다.
public record MarketCalendarChangedEvent(String message) {}
