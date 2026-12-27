package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.StrategyTicker;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.UUID;

// 종목의 주식분할 1건
public record StockSplit(
        UUID id,                     // PK
        StrategyTicker ticker,       // 종목
        LocalDate exDate,            // 분할 적용일
        @Nullable SplitRatio ratio,  // 분할 비율 (미확인이면 null)
        StockSplitSource source,     // 감지 경로
        @Nullable String externalId, // 외부 공시 식별자
        StockSplitStatus status      // 처리 상태
) {}
