package com.kista.tradingcore.stats.domain.model;

import com.kista.shared.kernel.Currency;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

// 사이클 1개의 성과 — 진행 중이면 손익·수익률을 최신 스냅샷 평가액으로 잰다(스냅샷이 없으면 null)
// 이 record가 그대로 응답이라 필드를 바꾸면 API가 바뀐다
// 근사 한계: 수수료 미반영. VR 적립금(recurringAmount)은 V' 목표값 계산과 주문 사이징 입력으로만 쓰이고
// 사이클 도중 deposit에 가산되지 않는다는 전제 — 그런 경로가 생기면 pnl이 과대평가된다
@Schema(name = "CyclePerformanceResponse")
@NullMarked // @Nullable이 아닌 컴포넌트는 OpenAPI required
public record CyclePerformance(
        UUID cycleId,
        UUID accountId,
        String strategyType,             // 전략 유형
        @Nullable String ticker,         // 종목 (없으면 null)
        LocalDate startDate,
        @Nullable LocalDate endDate,     // 진행 중이면 null
        @Nullable BigDecimal pnl,        // 진행 중 + 스냅샷 없으면 null
        @Nullable BigDecimal returnRate, // scale 4, pnl이 없거나 원금이 0 이하면 null
        Currency currency                // 계좌 통화 — pnl 금액 단위
) {}
