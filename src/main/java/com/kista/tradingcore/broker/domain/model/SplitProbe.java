package com.kista.tradingcore.broker.domain.model;

import org.springframework.modulith.NamedInterface;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.NavigableMap;

// 분할 조정 여부를 가리는 최근 확정 종가 — 키는 미국 세션일, 값은 공급자가 준 그대로(비율 보정 전)
@NamedInterface("api")
public record SplitProbe(
        NavigableMap<LocalDate, BigDecimal> raw,   // 원주가 종가
        NavigableMap<LocalDate, BigDecimal> split  // 분할 조정 종가
) {}
