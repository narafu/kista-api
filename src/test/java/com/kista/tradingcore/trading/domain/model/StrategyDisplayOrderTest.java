package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class StrategyDisplayOrderTest {

    @Test
    void sorts_by_type_then_ticker_name_then_id() {
        Strategy dca = strategy(StrategyType.DCA, StrategyTicker.QLD, 1);
        Strategy vr = strategy(StrategyType.VR, StrategyTicker.TQQQ, 1);
        Strategy infiniteSoxl = strategy(StrategyType.INFINITE, StrategyTicker.SOXL, 1);
        Strategy infiniteMagx = strategy(StrategyType.INFINITE, StrategyTicker.MAGX, 2);
        Strategy infiniteMagxEarlier = strategy(StrategyType.INFINITE, StrategyTicker.MAGX, 1);
        Strategy privacy = strategy(StrategyType.PRIVACY, StrategyTicker.SOXL, 3);

        assertThat(List.of(dca, vr, infiniteSoxl, infiniteMagx, infiniteMagxEarlier, privacy).stream().sorted(Strategy.DISPLAY_ORDER).toList())
                .containsExactly(privacy, infiniteMagxEarlier, infiniteMagx, infiniteSoxl, vr, dca);
    }

    // 접수 순서는 종목명이 아니라 등록순으로 동률을 가른다 — 먼저 등록한 전략이 남은 예수금·수량을 먼저 쓴다
    @Test
    void placement_order_sorts_by_type_then_registration_order() {
        Strategy dca = strategy(StrategyType.DCA, StrategyTicker.QLD, 1);
        Strategy vr = strategy(StrategyType.VR, StrategyTicker.TQQQ, 1);
        Strategy infiniteSoxlEarlier = strategy(StrategyType.INFINITE, StrategyTicker.SOXL, 1);
        Strategy infiniteMagxLater = strategy(StrategyType.INFINITE, StrategyTicker.MAGX, 2);
        Strategy privacy = strategy(StrategyType.PRIVACY, StrategyTicker.SOXL, 3);

        assertThat(List.of(dca, vr, infiniteMagxLater, infiniteSoxlEarlier, privacy).stream().sorted(Strategy.PLACEMENT_ORDER).toList())
                .containsExactly(privacy, infiniteSoxlEarlier, infiniteMagxLater, vr, dca);
    }

    private static Strategy strategy(StrategyType type, StrategyTicker ticker, long idSeq) {
        return new Strategy(new UUID(idSeq, 0), UUID.randomUUID(), type, StrategyStatus.ACTIVE, ticker, StrategyCycleSeedType.NONE);
    }
}
