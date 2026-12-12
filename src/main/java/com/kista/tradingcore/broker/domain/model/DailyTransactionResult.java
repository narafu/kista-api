package com.kista.tradingcore.broker.domain.model;

import java.util.List;
import org.springframework.modulith.NamedInterface;

@NamedInterface("api")
public record DailyTransactionResult(
        List<DailyTransaction> items   // 일별거래 목록
) {}
