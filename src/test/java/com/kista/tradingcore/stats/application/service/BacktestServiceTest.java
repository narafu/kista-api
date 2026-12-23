package com.kista.tradingcore.stats.application.service;

import com.kista.tradingcore.matching.domain.model.PlanState;
import com.kista.tradingcore.trading.domain.creation.VrRampInput;
import com.kista.tradingcore.stats.domain.backtest.BacktestCommand;
import com.kista.tradingcore.stats.domain.backtest.BacktestResult;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.matching.domain.model.PrivacyPlan;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.BrokerCandle;
import com.kista.tradingcore.broker.domain.model.DailyCandleQuery;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.privacy.application.service.PrivacyTradeValidationService;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import com.kista.tradingcore.trading.application.port.output.StrategyCreationPolicyPort;
import com.kista.tradingcore.trading.domain.model.RecurringMode;
import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import com.kista.tradingcore.trading.domain.model.StrategyFieldSettings;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.matching.domain.strategy.PrivacyInput;
import com.kista.shared.support.FixedClockTestConfig;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;

@ExtendWith(MockitoExtension.class)
class BacktestServiceTest {

    @Mock MarketDataClient candlePort;
    @Mock PrivacyTradePort privacyTradePort;
    @Mock CycleOrderStrategies cycleOrderStrategies;
    @Mock CycleOrderStrategy planner;
    @Mock StrategyCreationPolicyPort strategyCreationPolicyPort;

    private BacktestService service;

    private static final LocalDate FROM = LocalDate.of(2024, 1, 1);
    private static final LocalDate TO = LocalDate.of(2024, 1, 5);
    private static final BigDecimal SEED = new BigDecimal("1000");
    // VR 런타임 생성 정책 — bandWidth 10/15/20(15.00과 scale만 다른 값도 허용돼야 함), intervalWeeks 2/4
    private static final StrategyCreationSettings VR_SETTINGS = new StrategyCreationSettings(true,
            new StrategyFieldSettings<>(true, List.of(StrategyTicker.TQQQ), StrategyTicker.TQQQ),
            new StrategyFieldSettings<>(false, List.of(40), 40),
            new StrategyFieldSettings<>(true, List.of(RecurringMode.HOLD, RecurringMode.DEPOSIT, RecurringMode.WITHDRAW), RecurringMode.HOLD),
            new StrategyFieldSettings<>(true, List.of(new BigDecimal("10"), new BigDecimal("15"), new BigDecimal("20")), new BigDecimal("15")),
            new StrategyFieldSettings<>(true, List.of(2, 4), 4));

    @BeforeEach
    void stubVrPolicy() {
        service = new BacktestService(candlePort, FixedClockTestConfig.FIXED, privacyTradePort, new PrivacyTradeValidationService(), cycleOrderStrategies,
                strategyCreationPolicyPort);
        lenient().when(strategyCreationPolicyPort.find(StrategyType.VR)).thenReturn(Optional.of(VR_SETTINGS));
    }

    private static BacktestCommand infinite(Integer divisionCount) {
        return new BacktestCommand(StrategyType.INFINITE, StrategyTicker.TQQQ, FROM, TO, SEED,
                divisionCount, null, null, 0, null, null, null, null, null);
    }

    private static BacktestCommand vr(BigDecimal bandWidth, Integer intervalWeeks, int recurring, String initialValue) {
        return new BacktestCommand(StrategyType.VR, StrategyTicker.TQQQ, FROM, TO, SEED,
                null, bandWidth, intervalWeeks, recurring,
                initialValue == null ? null : new BigDecimal(initialValue), null, null, null, null);
    }

    private static BacktestCommand privacy() {
        return privacy(FROM, TO);
    }

    private static BacktestCommand privacy(LocalDate from, LocalDate to) {
        return new BacktestCommand(StrategyType.PRIVACY, StrategyTicker.SOXL, from, to, SEED,
                null, null, null, 0, null, null, null, null, null);
    }

    private static BacktestCommand infiniteWithPosition(BigDecimal seed, Integer holdings, BigDecimal avgPrice) {
        return new BacktestCommand(StrategyType.INFINITE, StrategyTicker.TQQQ, FROM, TO, seed,
                null, null, null, 0, null, holdings, avgPrice, null, null);
    }

    private static BacktestCommand vrWithPosition(BigDecimal seed, int recurring, String initialValue,
                                                   Integer holdings, BigDecimal avgPrice) {
        return new BacktestCommand(StrategyType.VR, StrategyTicker.TQQQ, FROM, TO, seed,
                null, new BigDecimal("15"), 4, recurring,
                initialValue == null ? null : new BigDecimal(initialValue), holdings, avgPrice, null, null);
    }

    private static BrokerCandle candle(int day, String close) {
        return new BrokerCandle(LocalDate.of(2024, 1, day), new BigDecimal(close), new BigDecimal(close),
                new BigDecimal(close), new BigDecimal(close), 0L);
    }

    // --- 검증 ---

    @Test
    void 전략이_지원하지_않는_종목이면_거부한다() {
        BacktestCommand command = new BacktestCommand(StrategyType.VR, StrategyTicker.SOXL, FROM, TO, SEED,
                null, new BigDecimal("15"), 4, 0, new BigDecimal("1000"), null, null, null, null);

        assertThatThrownBy(() -> service.run(command))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("지원하지 않는 종목");
        verify(candlePort, never()).dailyCandles(anyString(), any());
    }

    @Test
    void 시드가_0이하면_거부한다() {
        BacktestCommand command = new BacktestCommand(StrategyType.INFINITE, StrategyTicker.TQQQ, FROM, TO,
                BigDecimal.ZERO, null, null, null, 0, null, null, null, null, null);

        assertThatThrownBy(() -> service.run(command))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("예수금");
    }

    @Test
    void 음수_시드는_보유_포지션이_있어도_거부한다() {
        BacktestCommand command = infiniteWithPosition(new BigDecimal("-1"), 10, new BigDecimal("50"));

        assertThatThrownBy(() -> service.run(command))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("예수금");
        verify(candlePort, never()).dailyCandles(anyString(), any());
    }

    @Test
    void 예수금_없이_기존_보유만으로_시작할_수_있다() {
        when(cycleOrderStrategies.of(StrategyType.INFINITE)).thenReturn(planner);
        when(planner.planChecked(any(), any())).thenReturn(Optional.empty());
        when(candlePort.dailyCandles(anyString(), any()))
                .thenReturn(List.of(candle(1, "100"), candle(5, "100")));

        BacktestCommand command = infiniteWithPosition(BigDecimal.ZERO, 10, new BigDecimal("50"));

        assertThatCode(() -> service.run(command)).doesNotThrowAnyException();
    }

    @Test
    void 보유_수량이_있는데_평단가가_없으면_거부한다() {
        BacktestCommand command = infiniteWithPosition(SEED, 10, null);

        assertThatThrownBy(() -> service.run(command))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("평단가");
        verify(candlePort, never()).dailyCandles(anyString(), any());
    }

    @Test
    void 보유_수량이_음수면_거부한다() {
        BacktestCommand command = infiniteWithPosition(SEED, -1, new BigDecimal("50"));

        assertThatThrownBy(() -> service.run(command))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("보유 수량");
    }

    @Test
    void 시작일이_종료일보다_늦으면_거부한다() {
        BacktestCommand command = new BacktestCommand(StrategyType.INFINITE, StrategyTicker.TQQQ, TO, FROM, SEED,
                null, null, null, 0, null, null, null, null, null);

        assertThatThrownBy(() -> service.run(command))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("종료일");
    }

    @Test
    void VR_밴드폭이_없으면_거부한다() {
        assertThatThrownBy(() -> service.run(vr(null, 4, 0, "1000")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("밴드 폭");
    }

    @Test
    void VR_리밸런싱_주기가_없거나_0이하면_거부한다() {
        assertThatThrownBy(() -> service.run(vr(new BigDecimal("15"), null, 0, "1000")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("리밸런싱 주기");
        assertThatThrownBy(() -> service.run(vr(new BigDecimal("15"), 0, 0, "1000")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("리밸런싱 주기");
    }

    @Test
    void INFINITE_허용되지_않는_분할수는_거부한다() {
        when(cycleOrderStrategies.of(StrategyType.INFINITE)).thenReturn(planner);
        when(planner.availableDivisionCounts()).thenReturn(List.of(20, 30, 40));

        assertThatThrownBy(() -> service.run(infinite(25)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("분할 수");
    }

    @Test
    void VR_인출식_최소자산에_미달하면_거부한다() {
        when(candlePort.dailyCandles(anyString(), any()))
                .thenReturn(List.of(candle(1, "100"), candle(5, "100")));
        // required = 30 × 100 × 4 / 4주 = 3000.00 > 시장가 평가금 0 + 시드 1000 (초기 V 1000은 필요자산 비교에 쓰지 않는다)
        assertThatThrownBy(() -> service.run(vr(new BigDecimal("15"), 4, -30, "1000")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("3000.00");
    }

    @Test
    void VR_인출식_최소자산_검증은_보유분_시장가_평가금을_합산한다() {
        when(cycleOrderStrategies.of(StrategyType.VR)).thenReturn(planner);
        when(planner.planChecked(any(), any())).thenReturn(Optional.empty());
        when(candlePort.dailyCandles(anyString(), any()))
                .thenReturn(List.of(candle(1, "100"), candle(5, "100")));

        // required = 3000.00, seed=0이지만 보유 50주 × 첫 캔들 종가 100 = 5000 ≥ 3000 → 통과(평단가 60 기준 취득원가는 무관)
        BacktestCommand command = vrWithPosition(BigDecimal.ZERO, -30, null, 50, new BigDecimal("60"));

        assertThatCode(() -> service.run(command)).doesNotThrowAnyException();
    }

    @Test
    void VR_인출식_최소자산_검증은_초기V_직접입력으로_우회할_수_없다() {
        when(candlePort.dailyCandles(anyString(), any()))
                .thenReturn(List.of(candle(1, "100"), candle(5, "100")));

        // 보유 10주 × 100 = 1000 + 시드 0 < 3000 — 초기 V를 10000으로 부풀려도 필요자산 비교는 시장가 기준
        BacktestCommand command = vrWithPosition(BigDecimal.ZERO, -30, "10000", 10, new BigDecimal("60"));

        assertThatThrownBy(() -> service.run(command))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("3000.00");
    }

    @Test
    void VR_초기V값이_음수면_거부한다() {
        assertThatThrownBy(() -> service.run(vr(new BigDecimal("15"), 4, 0, "-1")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("초기 V값");
    }

    @Test
    void VR_초기V값_미입력이면_보유분_없이_bootstrap으로_시작한다() {
        when(cycleOrderStrategies.of(StrategyType.VR)).thenReturn(planner);
        when(planner.planChecked(any(), any())).thenReturn(Optional.empty());
        when(candlePort.dailyCandles(anyString(), any()))
                .thenReturn(List.of(candle(1, "100"), candle(5, "100")));

        assertThatCode(() -> service.run(vr(new BigDecimal("15"), 4, 0, null))).doesNotThrowAnyException();
        assertThatCode(() -> service.run(vr(new BigDecimal("15"), 4, 0, "0"))).doesNotThrowAnyException();
    }

    @Test
    void VR_허용값_밖의_밴드폭이나_주기는_거부한다() {
        assertThatThrownBy(() -> service.run(vr(new BigDecimal("12"), 4, 0, "1000")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("밴드 폭");
        assertThatThrownBy(() -> service.run(vr(new BigDecimal("15"), 3, 0, "1000")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("리밸런싱 주기");
        verify(candlePort, never()).dailyCandles(anyString(), any());
    }

    @Test
    void VR_정책이_허용하지_않는_입출금_방식은_거부한다() {
        StrategyCreationSettings holdOnly = new StrategyCreationSettings(true,
                VR_SETTINGS.ticker(), VR_SETTINGS.divisionCount(),
                new StrategyFieldSettings<>(false, List.of(RecurringMode.HOLD), RecurringMode.HOLD),
                VR_SETTINGS.bandWidth(), VR_SETTINGS.intervalWeeks());
        when(strategyCreationPolicyPort.find(StrategyType.VR)).thenReturn(Optional.of(holdOnly));

        assertThatThrownBy(() -> service.run(vr(new BigDecimal("15"), 4, 100, "1000")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("입출금 방식");
    }

    @Test
    void VR_밴드폭은_scale이_달라도_허용값과_같으면_통과한다() {
        when(cycleOrderStrategies.of(StrategyType.VR)).thenReturn(planner);
        when(planner.planChecked(any(), any())).thenReturn(Optional.empty());
        when(candlePort.dailyCandles(anyString(), any()))
                .thenReturn(List.of(candle(1, "100"), candle(5, "100")));

        assertThatCode(() -> service.run(vr(new BigDecimal("15.00"), 4, 0, "1000"))).doesNotThrowAnyException();
    }

    @Test
    void VR_램프_파라미터는_운영_등록과_같은_규칙으로_검증한다() {
        // poolLimitFloor(0.9) > initialPoolLimitRate(0.75 — 거치식 기본값) → 운영 VrRampValidator와 같은 메시지로 거부
        BacktestCommand command = new BacktestCommand(StrategyType.VR, StrategyTicker.TQQQ, FROM, TO, SEED,
                null, new BigDecimal("15"), 4, 0, new BigDecimal("1000"), null, null,
                new VrRampInput(null, null, null, null, null, null, null, new BigDecimal("0.9")), null);

        assertThatThrownBy(() -> service.run(command))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("pool 한도율 하한");
    }

    // --- 캔들 조달 범위 ---

    @Test
    void INFINITE도_요청_구간_그대로_조회한다() {
        // 주문 기준가가 오늘 종가(= 다음 세션의 전일종가)라 첫날부터 계획할 수 있다 — 워밍업 프리픽스 불필요
        when(cycleOrderStrategies.of(StrategyType.INFINITE)).thenReturn(planner);
        when(planner.planChecked(any(), any())).thenReturn(Optional.empty());
        when(candlePort.dailyCandles(anyString(), any()))
                .thenReturn(List.of(candle(1, "100"), candle(5, "100")));

        service.run(infinite(null));

        verify(candlePort).dailyCandles("TQQQ", DailyCandleQuery.range(FROM, TO, DailyCandleQuery.Adjustment.SPLIT));
        // 별지점 창용 — 첫 캔들 이전 확정 종가 5개
        verify(candlePort).dailyCandles("TQQQ", DailyCandleQuery.lastBefore(LocalDate.of(2024, 1, 1), 5, DailyCandleQuery.Adjustment.SPLIT));
    }

    @Test
    void 종료일이_미래면_마지막_확정일로_클램프하고_안내한다() {
        when(cycleOrderStrategies.of(StrategyType.INFINITE)).thenReturn(planner);
        when(planner.planChecked(any(), any())).thenReturn(Optional.empty());
        when(candlePort.dailyCandles(anyString(), any()))
                .thenReturn(List.of(candle(1, "100"), candle(5, "100")));
        BacktestCommand future = new BacktestCommand(StrategyType.INFINITE, StrategyTicker.TQQQ, FROM, LocalDate.of(2030, 1, 1), SEED,
                null, null, null, 0, null, null, null, null, null);

        BacktestResult result = service.run(future);

        // 고정 시계 2026-01-06 03:00Z = 뉴욕 2026-01-05 22:00 — 16:16이 지나 그날 봉이 확정됐다
        verify(candlePort).dailyCandles("TQQQ", DailyCandleQuery.range(FROM, LocalDate.of(2026, 1, 5), DailyCandleQuery.Adjustment.SPLIT));
        // 실제 마지막 일봉(목 데이터 1/5) 날짜로 안내한다
        // 엔진 경고보다 앞, 맨 첫 줄 — DCA 백테스트와 같은 자리
        assertThat(result.warnings().getFirst()).isEqualTo("종료일 2030-01-01의 일봉은 아직 확정되지 않아 2024-01-05까지 계산했습니다.");
    }

    @Test
    void 시작일이_클램프된_종료일보다_늦으면_조회_없이_거절한다() {
        BacktestCommand future = new BacktestCommand(StrategyType.INFINITE, StrategyTicker.TQQQ, LocalDate.of(2030, 1, 1),
                LocalDate.of(2030, 2, 1), SEED, null, null, null, 0, null, null, null, null, null);

        assertThatThrownBy(() -> service.run(future))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("해당 기간의 과거 일봉 데이터가 없습니다.");
        verify(candlePort, never()).dailyCandles(anyString(), any());
    }

    @Test
    void VR은_요청_구간_그대로_조회한다() {
        when(cycleOrderStrategies.of(StrategyType.VR)).thenReturn(planner);
        when(planner.planChecked(any(), any())).thenReturn(Optional.empty());
        when(candlePort.dailyCandles(anyString(), any()))
                .thenReturn(List.of(candle(1, "100"), candle(5, "100")));

        service.run(vr(new BigDecimal("15"), 4, 0, "1000"));

        verify(candlePort).dailyCandles("TQQQ", DailyCandleQuery.range(FROM, TO, DailyCandleQuery.Adjustment.SPLIT));
    }

    @Test
    void PRIVACY도_요청_구간_그대로_조회한다() {
        when(cycleOrderStrategies.of(StrategyType.PRIVACY)).thenReturn(planner);
        when(planner.planChecked(any(), any())).thenReturn(Optional.empty());
        when(candlePort.dailyCandles(anyString(), any()))
                .thenReturn(List.of(candle(1, "100"), candle(5, "100")));
        when(privacyTradePort.findTradesBetween(any(), any())).thenReturn(Map.of());

        service.run(privacy());

        verify(candlePort).dailyCandles("SOXL", DailyCandleQuery.range(FROM, TO, DailyCandleQuery.Adjustment.SPLIT));
    }

    @Test
    void DCA는_전용_요청으로_보내라고_과거_일봉을_조회하기_전에_거부한다() {
        BacktestCommand command = new BacktestCommand(StrategyType.DCA, StrategyTicker.QLD, FROM, TO, SEED,
                null, null, null, 0, null, null, null, null, null);

        assertThatThrownBy(() -> service.run(command))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("DCA 백테스트는 전용 요청으로 실행해야 합니다.");
        verify(candlePort, never()).dailyCandles(anyString(), any());
    }

    // --- PRIVACY 기준 매매표 ---

    @Test
    void PRIVACY_기준표_시작일_이전_구간은_실측_시작일로_경고한다() {
        when(cycleOrderStrategies.of(StrategyType.PRIVACY)).thenReturn(planner);
        when(planner.planChecked(any(), any())).thenReturn(Optional.empty());
        when(candlePort.dailyCandles(anyString(), any()))
                .thenReturn(List.of(candle(1, "100"), candle(3, "100"), candle(5, "100")));
        // 1/5 세션 적용분(적용 거래일 1/6)만 존재 — 그 이전 거래일 조회는 정확 일치 실패로 empty
        PrivacyTradeBase base = baseFor(LocalDate.of(2024, 1, 6));
        when(privacyTradePort.findTradesBetween(any(), any())).thenReturn(Map.of(base.trades().getFirst().tradeDate(), base));

        BacktestResult result = service.run(privacy());

        // 매매 가능한 첫 세션은 1/3(두 번째 캔들) — 그보다 늦은 1/5부터 데이터가 있으니 경고
        assertThat(result.warnings()).anyMatch(w -> w.contains("기준 매매표 데이터가 2024-01-05부터 존재"));
    }

    @Test
    void PRIVACY_기준표가_매매_가능한_첫_세션부터_있으면_시작일_경고가_없다() {
        when(cycleOrderStrategies.of(StrategyType.PRIVACY)).thenReturn(planner);
        when(planner.planChecked(any(), any())).thenReturn(Optional.empty());
        when(candlePort.dailyCandles(anyString(), any()))
                .thenReturn(List.of(candle(1, "100"), candle(3, "100"), candle(5, "100")));
        // 1/3 세션 적용분(적용 거래일 1/4) — 첫 캔들(1/1) 세션은 계획일이 없어 원래 매매 불가라 건너뛴 구간이 없다
        when(privacyTradePort.findTradesBetween(any(), any())).thenReturn(Map.of(LocalDate.of(2024, 1, 4), baseFor(LocalDate.of(2024, 1, 4))));

        BacktestResult result = service.run(privacy());

        assertThat(result.warnings()).noneMatch(w -> w.contains("기준 매매표 데이터가"));
    }

    @Test
    void PRIVACY_장전_점검에_걸리는_기준표는_운영처럼_제외하고_경고한다() {
        when(cycleOrderStrategies.of(StrategyType.PRIVACY)).thenReturn(planner);
        when(planner.planChecked(any(), any())).thenReturn(Optional.empty());
        when(candlePort.dailyCandles(anyString(), any())).thenReturn(List.of(candle(1, "100"), candle(3, "100")));
        // 보유 10주인데 매도 계획이 없다(MISSING_SELL 경고) — 운영 PrivacyBaseGuard가 신규 주문을 막는 표
        when(privacyTradePort.findTradesBetween(any(), any())).thenReturn(Map.of(LocalDate.of(2024, 1, 4), new PrivacyTradeBase(UUID.randomUUID(), bd("100"), 10,
                BigDecimal.ZERO, bd("100"), baseFor(LocalDate.of(2024, 1, 4)).trades())));

        BacktestResult result = service.run(privacy());

        ArgumentCaptor<PlanInput> input = ArgumentCaptor.forClass(PlanInput.class);
        verify(planner).planChecked(any(), input.capture());
        assertThat(((PrivacyInput) input.getValue()).privacyPlan()).isNull();
        assertThat(result.warnings()).anyMatch(w -> w.contains("점검에 걸린 1일"));
    }

    @Test
    void PRIVACY_월요일_세션도_그날_발행분_기준표를_적용한다() {
        when(cycleOrderStrategies.of(StrategyType.PRIVACY)).thenReturn(planner);
        when(planner.planChecked(any(), any())).thenReturn(Optional.empty());
        // 캔들 날짜는 US 세션일 — 목(1/4)·금(1/5)·월(1/8). 직전 달력일이 일요일이라 월요일엔 "전날 발행분"이 존재하지 않는다
        // 세션 1/5 주문은 1/4 캔들에서, 세션 1/8 주문은 1/5 캔들에서 계획된다
        when(candlePort.dailyCandles(anyString(), any()))
                .thenReturn(List.of(candle(4, "100"), candle(5, "100"), candle(8, "100")));
        // 실제 어댑터 재현 — 발행일 1/4·1/5·1/8 표를 적용 거래일(발행일 + 1일) 키로 반환
        when(privacyTradePort.findTradesBetween(any(), any())).thenReturn(Map.of(
                LocalDate.of(2024, 1, 5), baseFor(LocalDate.of(2024, 1, 5)),
                LocalDate.of(2024, 1, 6), baseFor(LocalDate.of(2024, 1, 6)),
                LocalDate.of(2024, 1, 9), baseFor(LocalDate.of(2024, 1, 9))));

        service.run(privacy(LocalDate.of(2024, 1, 4), LocalDate.of(2024, 1, 8)));

        // 기준표는 두 번째 캔들(1/5)~마지막 캔들(1/8) 세션의 적용 거래일 구간을 한 번만 조회한다
        verify(privacyTradePort).findTradesBetween(LocalDate.of(2024, 1, 6), LocalDate.of(2024, 1, 9));
        ArgumentCaptor<PlanInput> ctxCaptor = ArgumentCaptor.forClass(PlanInput.class);
        verify(planner, org.mockito.Mockito.times(2)).planChecked(any(), ctxCaptor.capture()); // 1/8은 마지막 캔들이라 계획 없음
        // 금요일 세션 1/5 → 1/5 발행분(적용 거래일 1/6)
        assertThat(appliedBaseTradeDate(ctxCaptor.getAllValues().getFirst())).isEqualTo(LocalDate.of(2024, 1, 6));
        // 월요일 세션 1/8 → 1/8 발행분(적용 거래일 1/9). 캔들 날짜로 그대로 조회하면 이 날은 통째로 매매 없음이 된다
        assertThat(appliedBaseTradeDate(ctxCaptor.getAllValues().get(1))).isEqualTo(LocalDate.of(2024, 1, 9));
    }

    // --- 요약 산수 ---

    @Test
    void 요약은_시작끝_두_지점만으로_수익률을_계산한다() {
        when(cycleOrderStrategies.of(StrategyType.INFINITE)).thenReturn(planner);
        when(candlePort.dailyCandles(anyString(), any())).thenReturn(List.of(
                new BrokerCandle(LocalDate.of(2024, 1, 1), bd("100"), bd("100"), bd("100"), bd("100"), 0L),
                new BrokerCandle(LocalDate.of(2024, 1, 2), bd("100"), bd("110"), bd("90"), bd("100"), 0L),
                new BrokerCandle(LocalDate.of(2024, 1, 3), bd("80"), bd("80"), bd("80"), bd("80"), 0L),
                new BrokerCandle(LocalDate.of(2024, 1, 4), bd("120"), bd("120"), bd("120"), bd("120"), 0L),
                new BrokerCandle(LocalDate.of(2024, 1, 5), bd("110"), bd("110"), bd("110"), bd("110"), 0L)));
        // 1/1에 계획한 지정가 100 매수 1주가 1/2 저가 90에 체결(시가 100 = 지정가라 체결가 100) → 예수금 900 + 1주
        // 1/2 = 900 + 100, 1/3 = 900 + 80, 1/4 = 900 + 120, 1/5 = 900 + 110
        when(planner.planChecked(any(), any())).thenReturn(Optional.of(buyOnePlan()), Optional.empty());

        BacktestResult result = service.run(infinite(null));

        assertThat(result.points()).extracting(p -> p.totalAsset().toPlainString())
                .containsExactly("1000", "1000", "980", "1020", "1010");
        assertThat(result.summary().finalAsset()).isEqualByComparingTo("1010");
        assertThat(result.summary().totalInvested()).isEqualByComparingTo("1000"); // INFINITE는 외부 현금흐름 없음
        assertThat(result.summary().totalReturnRate()).isEqualByComparingTo("0.01"); // 1000 → 1010
        assertThat(result.summary().mdd()).isEqualByComparingTo("-0.02"); // 고점 1000 → 980
        // 4일 구간은 365일 미만 — 연환산하면 +148%로 과대 표시되므로 CAGR을 내지 않는다
        assertThat(result.summary().cagr()).isNull();
        assertThat(result.summary().tradeCount()).isEqualTo(1);
    }

    @Test
    void 구간이_365일_이상이면_cagr을_연환산한다() {
        when(cycleOrderStrategies.of(StrategyType.INFINITE)).thenReturn(planner);
        when(candlePort.dailyCandles(anyString(), any())).thenReturn(List.of(
                new BrokerCandle(LocalDate.of(2024, 1, 1), bd("100"), bd("100"), bd("100"), bd("100"), 0L),
                new BrokerCandle(LocalDate.of(2024, 1, 2), bd("100"), bd("100"), bd("100"), bd("100"), 0L),
                new BrokerCandle(LocalDate.of(2025, 1, 2), bd("121"), bd("121"), bd("121"), bd("121"), 0L)));
        // 1/1 계획 매수 1주 @100이 1/2 체결 → 마지막 자산 900 + 121 = 1,021
        when(planner.planChecked(any(), any())).thenReturn(Optional.of(buyOnePlan()), Optional.empty());

        BacktestResult result = service.run(infinite(null));

        // 367일간 +2.1% → 연환산 (1.021^(365/367) − 1)
        assertThat(result.summary().cagr()).isCloseTo(bd("0.02088"), within(bd("0.0001")));
    }

    @Test
    void 거래일이_하루뿐이면_cagr은_null이다() {
        // 캔들이 하루뿐이면 그날 만든 주문은 체결 기회가 없다 — 자산 곡선은 시작점 하나뿐
        when(cycleOrderStrategies.of(StrategyType.INFINITE)).thenReturn(planner);
        when(planner.planChecked(any(), any())).thenReturn(Optional.empty());
        when(candlePort.dailyCandles(anyString(), any())).thenReturn(List.of(candle(1, "100")));

        BacktestResult result = service.run(infinite(null));

        assertThat(result.summary().cagr()).isNull();
        assertThat(result.summary().totalReturnRate()).isEqualByComparingTo("0");
    }

    @Test
    void 항상_체결모델과_주문타이밍_안내를_덧붙인다() {
        when(cycleOrderStrategies.of(StrategyType.INFINITE)).thenReturn(planner);
        when(planner.planChecked(any(), any())).thenReturn(Optional.empty());
        when(candlePort.dailyCandles(anyString(), any()))
                .thenReturn(List.of(candle(1, "100"), candle(5, "100")));

        BacktestResult result = service.run(infinite(null));

        assertThat(result.warnings()).anyMatch(w -> w.contains("일봉 시가·고가·저가·종가"));
        assertThat(result.warnings()).anyMatch(w -> w.contains("장 시작/장 마감 접수 시점"));
        assertThat(result.warnings()).anyMatch(w -> w.contains("수수료·세금·환전 비용과 배당금"));
        assertThat(result.warnings()).noneMatch(w -> w.contains("적립식/인출식"));
    }

    // --- VR 적립·인출 시간가중수익률(TWR) ---

    @Test
    void VR_적립만_하고_가격이_그대로면_누적수익률은_0이다() {
        when(cycleOrderStrategies.of(StrategyType.VR)).thenReturn(planner);
        when(planner.planChecked(any(), any())).thenReturn(Optional.empty());
        // 1/29 = 시작일 + 4주 롤오버 → 그날 포인트 기록 뒤 +100 적립 → 1/30 포인트부터 반영
        when(candlePort.dailyCandles(anyString(), any()))
                .thenReturn(List.of(candle(1, "100"), candle(29, "100"), candle(30, "100")));

        BacktestResult result = service.run(vr(new BigDecimal("15"), 4, 100, "1000"));

        assertThat(result.points()).extracting(p -> p.totalAsset().toPlainString())
                .containsExactly("1000", "1000", "1100");
        assertThat(result.summary().finalAsset()).isEqualByComparingTo("1100");
        assertThat(result.summary().totalInvested()).isEqualByComparingTo("1100");
        // 끝 ÷ 첫 비율이면 +10%지만 적립금은 성과가 아니다
        assertThat(result.summary().totalReturnRate()).isEqualByComparingTo("0");
        assertThat(result.summary().mdd()).isEqualByComparingTo("0");
        assertThat(result.warnings()).anyMatch(w -> w.contains("적립식/인출식") && w.contains("시간가중수익률"));
    }

    @Test
    void VR_인출은_최대낙폭으로_잡히지_않는다() {
        when(cycleOrderStrategies.of(StrategyType.VR)).thenReturn(planner);
        when(planner.planChecked(any(), any())).thenReturn(Optional.empty());
        when(candlePort.dailyCandles(anyString(), any()))
                .thenReturn(List.of(candle(1, "100"), candle(29, "100"), candle(30, "100")));

        // 인출 10 → 필요자산 10 × 100 × 4 ÷ 4 = 1000 = 시드 → 검증 통과
        BacktestResult result = service.run(vr(new BigDecimal("15"), 4, -10, "1000"));

        assertThat(result.points()).extracting(p -> p.totalAsset().toPlainString())
                .containsExactly("1000", "1000", "990");
        // 1000 → 990은 인출이지 손실이 아니다(끝 ÷ 첫이면 누적 −1%, MDD −1%)
        assertThat(result.summary().mdd()).isEqualByComparingTo("0");
        assertThat(result.summary().totalReturnRate()).isEqualByComparingTo("0");
    }

    @Test
    void VR_적립_다음날_수익률은_적립_직후_자산을_기준으로_계산한다() {
        when(cycleOrderStrategies.of(StrategyType.VR)).thenReturn(planner);
        when(planner.planChecked(any(), any())).thenReturn(Optional.empty());
        when(candlePort.dailyCandles(anyString(), any()))
                .thenReturn(List.of(candle(1, "100"), candle(29, "110"), candle(30, "121")));

        // 시드 1000 + 10주: 1/1 = 1000 + 1000, 1/29 = 1000 + 1100, +100 적립, 1/30 = 1100 + 1210
        BacktestResult result = service.run(vrWithPosition(SEED, 100, null, 10, new BigDecimal("100")));

        assertThat(result.points()).extracting(p -> p.totalAsset().toPlainString())
                .containsExactly("2000", "2100", "2310");
        // 2100 ÷ 2000 = 1.05, 2310 ÷ (2100 + 100) = 1.05 → 1.1025 − 1
        // 끝 ÷ 첫이면 +15.5%. 흐름을 롤오버 다음 날(1/30) 장 마감에 넣은 것으로 잘못 보면 1/30 수익률이 (2310 − 100) ÷ 2100이 돼 +10.5%로 나온다
        assertThat(result.summary().totalReturnRate()).isEqualByComparingTo("0.1025");
        assertThat(result.summary().mdd()).isEqualByComparingTo("0");
    }

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }

    // 엔진에 실제로 전달된 기준표의 적용 거래일 — null이면 그날은 매매 없음으로 떨어진 것
    private static LocalDate appliedBaseTradeDate(PlanInput input) {
        PrivacyPlan plan = ((PrivacyInput) input).privacyPlan();
        return plan == null ? null : plan.trades().getFirst().tradeDate();
    }

    // 적용 거래일이 tradeDate인 기준 매매표 (주문 명세는 비워도 tradeDate 판별에는 1건이면 충분)
    private static PrivacyTradeBase baseFor(LocalDate tradeDate) {
        return new PrivacyTradeBase(UUID.randomUUID(), bd("100"), 0, BigDecimal.ZERO, bd("100"),
                List.of(new PrivacyTradeBase.PrivacyTrade(tradeDate, StrategyTicker.SOXL,
                        OrderType.LOC, OrderDirection.BUY, 1, bd("100"))));
    }

    // 지정가 100 매수 1주 — position=null이라 엔진의 캡 재산정 대상에서 제외된다
    private static CycleOrderStrategy.OrderPlan buyOnePlan() {
        PlannedOrder order = PlannedOrder.of(LocalDate.of(2024, 1, 1), StrategyTicker.TQQQ, OrderType.LIMIT,
                OrderDirection.BUY, 1, bd("100"), OrderTiming.AT_OPEN);
        return new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of(order));
    }
}
