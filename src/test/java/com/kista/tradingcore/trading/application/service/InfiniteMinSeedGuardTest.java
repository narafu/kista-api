package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.InfiniteCycleOrderStrategy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@DisplayName("InfiniteMinSeedGuard 단위 테스트")
class InfiniteMinSeedGuardTest {

    private final MarketDataClient marketData = mock(MarketDataClient.class);
    private final InfiniteMinSeedGuard guard = new InfiniteMinSeedGuard(marketData,
            new CycleOrderStrategies(List.of(new InfiniteCycleOrderStrategy(null, null))), null);

    @Test
    @DisplayName("최소 시드 = 전일종가 × 분할 수 × 2, 이미 아는 가격이 있으면 시세를 조회하지 않는다")
    void minSeed_usesKnownPriceOrFetches() {
        assertThat(guard.minSeed(StrategyTicker.SOXL, 20, new BigDecimal("50"))).isEqualByComparingTo("2000");
        verifyNoInteractions(marketData);

        when(marketData.requireLatestClose(StrategyTicker.SOXL)).thenReturn(new BigDecimal("60"));
        assertThat(guard.minSeed(StrategyTicker.SOXL, 20, null)).isEqualByComparingTo("2400");
        assertThat(guard.minSeed(StrategyTicker.SOXL, 40, null)).isEqualByComparingTo("4800");
    }

    @Test
    @DisplayName("전일종가 조회가 실패하면 null이고, null이면 검사를 건너뛴다")
    void minSeed_priceFailure_skipsCheck() {
        when(marketData.requireLatestClose(StrategyTicker.SOXL)).thenThrow(new RuntimeException("시세 장애"));

        BigDecimal minSeed = guard.minSeed(StrategyTicker.SOXL, 20, null);

        assertThat(minSeed).isNull();
        assertThatCode(() -> InfiniteMinSeedGuard.requireAtLeast(minSeed, new BigDecimal("100"))).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("시드가 최소 시드와 같으면 통과, 1센트라도 모자라면 거절한다")
    void requireAtLeast_boundary() {
        BigDecimal minSeed = new BigDecimal("2400");

        assertThatCode(() -> InfiniteMinSeedGuard.requireAtLeast(minSeed, new BigDecimal("2400.00"))).doesNotThrowAnyException();
        assertThatThrownBy(() -> InfiniteMinSeedGuard.requireAtLeast(minSeed, new BigDecimal("2399.99")))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("최소 투자금 $2,400.00 이상이 필요합니다.");
    }
}
