package com.kista.tradingcore.trading.domain.model;

import java.time.LocalDate;

// 감지하거나 해제한 주식분할의 날짜와 비율을 확정하는 요청
public record ConfirmSplitCommand(
        LocalDate exDate, // 분할 적용일 (미국 세션일)
        SplitRatio ratio  // 분할 비율
) {}
