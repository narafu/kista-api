package com.kista.tradingcore.trading.adapter.out.heartbeat;

import org.springframework.boot.context.properties.ConfigurationProperties;

// healthchecks.io 매매 배치 체크 핑 URL — 미설정(빈 값)이면 핑 생략
@ConfigurationProperties(prefix = "heartbeat")
public record HeartbeatProperties(String url) {}
