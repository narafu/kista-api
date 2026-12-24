package com.kista.tradingcore.broker.adapter.out.internal;

// OAuth로 갓 발급된 토큰 — expiresInSeconds는 OAuth 응답의 상대 만료 시간. 메리츠·토스 토큰 캐시가 함께 쓴다
public record IssuedToken(String accessToken, long expiresInSeconds) {}
