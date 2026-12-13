package com.kista.tradingcore.broker.domain.model;

import org.springframework.modulith.NamedInterface;

// 종목별 판매 가능 수량 — 증권사 공통 응답 타입, account.SellableQuantity 복제(순환 방지)
@NamedInterface("api")
public record SellableQuantity(String symbol, int quantity) {}
