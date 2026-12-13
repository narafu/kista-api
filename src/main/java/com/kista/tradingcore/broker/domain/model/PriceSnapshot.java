package com.kista.tradingcore.broker.domain.model;

import java.math.BigDecimal;
import org.springframework.modulith.NamedInterface;

// 현재가(current)와 전일종가(prevClose)를 함께 보유하는 가격 스냅샷 — 증권사 공용
@NamedInterface("api")
public record PriceSnapshot(BigDecimal current, BigDecimal prevClose) {

    // snapshot이 null일 때 안전하게 current를 반환
    public static BigDecimal currentOrNull(PriceSnapshot snapshot) {
        return snapshot != null ? snapshot.current() : null;
    }

    // snapshot이 null일 때 안전하게 prevClose를 반환 — 반복 삼항 통일
    public static BigDecimal prevCloseOrNull(PriceSnapshot snapshot) {
        return snapshot != null ? snapshot.prevClose() : null;
    }
}
