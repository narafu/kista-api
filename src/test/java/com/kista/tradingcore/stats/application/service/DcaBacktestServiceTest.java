package com.kista.tradingcore.stats.application.service;

import com.kista.shared.kernel.DcaFrequency;
import com.kista.shared.kernel.DcaIndicator;
import com.kista.shared.kernel.DcaOperator;
import com.kista.shared.kernel.DcaShortfallPolicy;
import com.kista.shared.kernel.DcaSizingType;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.BrokerCandle;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.matching.domain.model.DcaCondition;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.DcaSizing;
import com.kista.tradingcore.matching.domain.model.DcaStrategyConfig;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.DcaCycleOrderStrategy;
import com.kista.tradingcore.stats.application.port.output.FearGreedHistoryPort;
import com.kista.tradingcore.stats.domain.backtest.BacktestResult;
import com.kista.tradingcore.stats.domain.backtest.DcaBacktestCommand;
import com.kista.tradingcore.stats.domain.backtest.DcaCashFlowMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DcaBacktestServiceTest {

    @Mock MarketDataClient marketData;
    @Mock MarketCalendarPort marketCalendarPort;
    @Mock FearGreedHistoryPort fearGreedHistoryPort;

    private DcaBacktestService service;

    private static final LocalDate FROM = LocalDate.of(2025, 3, 3);
    private static final LocalDate TO = LocalDate.of(2025, 3, 7);

    @BeforeEach
    void setUp() {
        service = new DcaBacktestService(marketData, FixedClockTestConfig.FIXED,
                new CycleOrderStrategies(List.of(new DcaCycleOrderStrategy())), marketCalendarPort, fearGreedHistoryPort);
    }

    private static DcaRule dailyBuy(DcaCondition... conditions) {
        return new DcaRule("rule-1", OrderDirection.BUY, DcaFrequency.DAILY, null, null, OrderType.MOC,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal("200"), null), DcaShortfallPolicy.PARTIAL, List.of(conditions));
    }

    private static DcaBacktestCommand command(StrategyTicker ticker, LocalDate from, String seed, DcaCashFlowMode mode, DcaRule rule) {
        return new DcaBacktestCommand(ticker, from, TO, new BigDecimal(seed), null, null, mode, new DcaStrategyConfig(List.of(rule)));
    }

    // 2025-02-28(시작 직전 세션) + 03-03~03-07, 종가 50 고정 — 분할·배당 수정 모두 같은 값
    private static List<BrokerCandle> flatCandles() {
        BigDecimal p = new BigDecimal("50");
        List<LocalDate> dates = IntStream.rangeClosed(0, 4).mapToObj(FROM::plusDays).collect(Collectors.toList());
        dates.addFirst(LocalDate.of(2025, 2, 28));
        return dates.stream().map(d -> new BrokerCandle(d, p, p, p, p, 0L)).toList();
    }

    @Test
    void 회차마다_입금으로_시드_없이_돌리고_입금_안내를_붙인다() {
        when(marketData.dailyCandles(anyString(), any())).thenReturn(flatCandles());

        BacktestResult result = service.run(command(StrategyTicker.UPRO, FROM, "0", null, dailyBuy()));

        assertThat(result.dca().cashFlowMode()).isEqualTo(DcaCashFlowMode.DEPOSIT_PER_ROUND); // 미입력 기본값
        assertThat(result.dca().totalDeposited()).isEqualByComparingTo("1000"); // 5회차 × 200 — 지정가를 낮춰 부족분 충전 없음
        assertThat(result.summary().totalReturnRate()).isEqualByComparingTo("0"); // 입금은 수익이 아니다
        assertThat(result.points()).hasSize(5);
        assertThat(result.warnings()).anyMatch(w -> w.startsWith("회차마다 입금한 금액은 원금에 더해집니다."));
    }

    @Test
    void 종료일이_미래면_마지막_확정_일봉까지_계산하고_안내한다() {
        when(marketData.dailyCandles(anyString(), any())).thenReturn(flatCandles());
        DcaBacktestCommand future = new DcaBacktestCommand(StrategyTicker.UPRO, FROM, LocalDate.of(2030, 1, 1), BigDecimal.ZERO,
                null, null, null, new DcaStrategyConfig(List.of(dailyBuy())));

        BacktestResult result = service.run(future);

        assertThat(result.warnings().getFirst()).isEqualTo("종료일 2030-01-01의 일봉은 아직 확정되지 않아 2025-03-07까지 계산했습니다.");
    }

    @Test
    void DCA_지원_종목이_아니면_일봉을_조회하기_전에_거부한다() {
        assertThatThrownBy(() -> service.run(command(StrategyTicker.TQQQ, FROM, "1000", null, dailyBuy())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("이 전략이 지원하지 않는 종목입니다.");
        verifyNoInteractions(marketData);
    }

    @Test
    void 시작_예수금만_쓰는데_예수금과_보유가_없으면_거부한다() {
        assertThatThrownBy(() -> service.run(command(StrategyTicker.UPRO, FROM, "0", DcaCashFlowMode.SEED_ONLY, dailyBuy())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("예수금 또는 기존 보유(수량·평균단가) 중 하나는 있어야 합니다.");
    }

    @Test
    void 공포탐욕_조건은_이력_시작_전_기간을_거부한다() {
        // 2021-01-22 장 마감(뉴욕 16:00 = UTC 21:00) 값부터 있다 → 다음 날부터 시작 가능
        when(fearGreedHistoryPort.earliest()).thenReturn(Instant.parse("2021-01-22T21:00:00Z"));
        DcaCondition fearful = new DcaCondition(DcaIndicator.FEAR_GREED, DcaOperator.LT, null, new BigDecimal("30"));

        assertThatThrownBy(() -> service.run(command(StrategyTicker.UPRO, LocalDate.of(2021, 1, 4), "1000", null, dailyBuy(fearful))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("공포탐욕 조건이 있으면 시작일은 2021-01-23 이후여야 합니다.");
        verifyNoInteractions(marketData);
    }

    @Test
    void 공포탐욕_이력이_없으면_시작일은_null() {
        when(fearGreedHistoryPort.earliest()).thenReturn(null);

        assertThat(service.fearGreedStartDate()).isNull();
    }
}
