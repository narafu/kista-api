package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.StrategyTicker;

import java.time.LocalDate;

// 관리자가 주식분할을 직접 등록하는 요청
public record RegisterSplitCommand(
        StrategyTicker ticker, // 종목
        LocalDate exDate,      // 분할 적용일 (미국 세션일)
        SplitRatio ratio       // 분할 비율
) {}
