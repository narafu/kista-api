package com.kista.tradingcore.stats.domain.backtest;

import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.matching.domain.strategy.PlanCommon;
import com.kista.tradingcore.matching.domain.strategy.PrivacyInput;
import com.kista.tradingcore.matching.domain.strategy.VrInput;
import com.kista.tradingcore.matching.domain.strategy.InfiniteInput;
import com.kista.tradingcore.trading.domain.creation.VrRampInput;
import com.kista.tradingcore.stats.domain.backtest.BacktestCommand;
import com.kista.tradingcore.stats.domain.backtest.BacktestPoint;
import com.kista.tradingcore.stats.domain.model.DailyCandle;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase.PrivacyTrade;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.InfinitePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.InfiniteCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.InfiniteStrategy;
import com.kista.tradingcore.matching.domain.strategy.PrivacyCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.PrivacyStrategy;
import com.kista.tradingcore.matching.domain.strategy.ReverseInfiniteStrategy;
import com.kista.tradingcore.matching.domain.strategy.VrCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.VrStrategy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.kista.tradingcore.matching.domain.model.VrPosition;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import com.kista.tradingcore.trading.domain.model.CycleRestartInput;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;

// BacktestEngine VR·INFINITE 경로 — 합성 OHLC 픽스처 기반 결정적 검증 (mock 없음, 기대값은 손계산 상수)
class BacktestEngineTest {

    private final BacktestEngine engine = new BacktestEngine(
            new CycleOrderStrategies(List.of(new VrCycleOrderStrategy(new VrStrategy()))));

    private static final BigDecimal BAND_WIDTH = new BigDecimal("15");

    // --- 픽스처 헬퍼 ---

    private static DailyCandle candle(String date, double open, double high, double low, double close) {
        return new DailyCandle(LocalDate.parse(date), bd(open), bd(high), bd(low), bd(close));
    }

    private static BigDecimal bd(double v) {
        return BigDecimal.valueOf(v);
    }

    // seed·initialValue는 문자열 생성자로 — BigDecimal.valueOf(double)의 소수 자리(예: 300.0)가 경고 문구에 새어나온다
    private static BacktestCommand vrCommand(String seed, String initialValue, int intervalWeeks, int recurringAmount) {
        return new BacktestCommand(StrategyType.VR, StrategyTicker.TQQQ,
                LocalDate.parse("2024-01-01"), LocalDate.parse("2024-12-31"), new BigDecimal(seed),
                null, BAND_WIDTH, intervalWeeks, recurringAmount, new BigDecimal(initialValue), null, null, null, null);
    }

    @Test
    @DisplayName("look-ahead 방지: 당일 생성한 주문은 당일 캔들로 체결되지 않고 다음 캔들에서만 체결된다")
    void 당일_생성_주문은_다음_캔들에서만_체결된다() {
        // seed=2000 → poolLimit=1000.00, V=1000·밴드15% → lowerBand=850.00
        // 1일차 주문: LIMIT BUY 1주 @850.00 (m=3은 누적 1275.00 > 1000.00이라 제외, 캡 = 1일차 종가 900 × 1.05 = 945 미적용)
        // 1일차 캔들 저가(790)는 850을 이미 터치한다 — 엔진이 당일 체결시키면 1일차 총자산이 곧바로 줄어든다
        // 2일차 시가 860 > 850이라 갭 체결(시가 체결) 없이 지정가 850에 체결된다
        BacktestEngine.Output output = engine.run(List.of(
                candle("2024-01-02", 800, 910, 790, 900),
                candle("2024-01-03", 860, 870, 790, 800)
        ), vrCommand("2000", "1000", 4, 0), SeedMarketInputs.NONE);

        // 1일차: 체결 없음 — 예수금 2000 그대로
        assertThat(output.points().getFirst().totalAsset()).isEqualByComparingTo("2000");
        // 2일차: 1일차 주문이 지정가 850.00에 체결 → 예수금 1150.00 + 1주×종가 800 = 1950.00
        assertThat(output.points().get(1).totalAsset()).isEqualByComparingTo("1950");
        assertThat(output.tradeCount()).isEqualTo(1);
        assertThat(output.cycleCount()).isEqualTo(1);
        assertThat(output.warnings()).isEmpty();
    }

    @Test
    @DisplayName("bootstrap 경로: V=0이면 첫날 LOC 매수가 나와 둘째 날 체결되고, 이후 V=0 구간엔 매도 사다리가 없다")
    void V가_0이면_첫날_bootstrap_LOC_매수가_생성된다() {
        // seed=1000 → poolLimit=750.00(거치식 initialPoolLimitRate=0.75), V=0 → bootstrap
        // 1일차 bootstrap: 캡가 = 다음 세션 기준 전일종가(1일차 종가 100) × 1.05 = 105.00, 수량 = 750/105 내림 = 7주
        // 2일차: LOC은 종가 기준 판정 — 종가 100 ≤ 105 → 7주×100 = 700.00 체결 → 현금 300
        // 2일차 총자산(1000)은 체결가·평가가가 둘 다 종가 100이라 매수수량과 무관하게 seed와 같다 — 수량은 3·4일차가 증명한다
        // holdings=7가 되는 순간(2일차 주문생성 단계) V=0이라 사다리 생성이 skip된다(VrStrategy value=0 가드) — 매도 주문 없음, 보유 유지
        // 3일차 = 300 + 7주×90 = 930, 4일차 = 300 + 7주×110 = 1070
        BacktestEngine.Output output = engine.run(List.of(
                candle("2024-01-02", 100, 105, 95, 100),
                candle("2024-01-03", 100, 105, 95, 100),
                candle("2024-01-04", 95, 95, 85, 90),
                candle("2024-01-05", 100, 115, 90, 110)
        ), vrCommand("1000", "0", 52, 0), SeedMarketInputs.NONE);

        assertThat(output.points()).extracting(BacktestPoint::totalAsset)
                .satisfiesExactly(
                        p -> assertThat(p).isEqualByComparingTo("1000"),  // 1일차: 주문만 생성
                        p -> assertThat(p).isEqualByComparingTo("1000"),  // 2일차: 300 + 7주×100
                        p -> assertThat(p).isEqualByComparingTo("930"),   // 3일차: 300 + 7주×90
                        p -> assertThat(p).isEqualByComparingTo("1070")); // 4일차: 매도 사다리 skip → 보유 유지, 300 + 7주×110
        assertThat(output.tradeCount()).isEqualTo(1); // bootstrap 매수 1건뿐 — V=0 구간 매도 사다리 없음
    }

    @Test
    @DisplayName("사다리 경로: 매도 사다리가 고가를 터치하지 못한 날은 미체결, 터치한 날에 체결된다")
    void 매도_사다리는_고가_터치_여부로_체결이_갈린다() {
        // 1일차 LIMIT BUY 1주 @850.00(캡 945 미적용) → 2일차 체결(저가 790, 시가 860이라 지정가 체결) → 예수금 1150.00, 1주 보유
        // 2일차부터 매도 사다리 LIMIT SELL 1주 @1150.00 (upperBand=1150.00 ÷ 1주) — 4일차 시가 1000 < 1150이라 지정가 체결
        BacktestEngine.Output output = engine.run(List.of(
                candle("2024-01-02", 800, 910, 790, 900),
                candle("2024-01-03", 860, 870, 790, 800),
                candle("2024-01-04", 850, 1000, 800, 900),
                candle("2024-01-05", 1000, 1200, 1000, 1100)
        ), vrCommand("2000", "1000", 4, 0), SeedMarketInputs.NONE);

        assertThat(output.points()).extracting(BacktestPoint::totalAsset)
                .satisfiesExactly(
                        p -> assertThat(p).isEqualByComparingTo("2000"),  // 1일차
                        p -> assertThat(p).isEqualByComparingTo("1950"),  // 2일차: 매수 체결(1150 + 800)
                        p -> assertThat(p).isEqualByComparingTo("2050"),  // 3일차: 고가 1000 < 1150 미체결(1150 + 900)
                        p -> assertThat(p).isEqualByComparingTo("2300")); // 4일차: 고가 1200 ≥ 1150 체결 → 전액 예수금
        assertThat(output.tradeCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("롤오버: 주기가 도래하면 사이클이 늘고 V′ 공식대로 갱신된 밴드로 다음 주문이 생성된다")
    void 롤오버_시_사이클이_증가하고_갱신된_V로_주문이_생성된다() {
        // 1주 주기, 2024-01-01 시작 → 2024-01-08 도래. G=10(거치식), 평가금 0(보유 없음)
        // V′ = 1000 + 2000/10 + 0 + (0−1000)/(2√10) = 1200 − 158.1138830084 = 1041.89
        // → lowerBand = 1041.89 × 0.85 = 885.61 → 2일차 주문은 LIMIT BUY 1주 @885.61
        // 3일차 저가 880 ≤ 885.61 → 체결 → 예수금 2000 − 885.61 = 1114.39, 1주 보유
        BacktestEngine.Output output = engine.run(List.of(
                candle("2024-01-01", 950, 1000, 900, 950),
                candle("2024-01-08", 950, 1000, 900, 950),
                candle("2024-01-09", 900, 950, 880, 900)
        ), vrCommand("2000", "1000", 1, 0), SeedMarketInputs.NONE);

        assertThat(output.cycleCount()).isEqualTo(2);
        assertThat(output.cycleStartDates()).containsExactly(LocalDate.parse("2024-01-08")); // 두 번째 사이클 시작일만
        assertThat(output.points().get(1).totalAsset()).isEqualByComparingTo("2000"); // 롤오버 당일은 아직 미체결
        // 1114.39 + 1주 × 종가 900 = 2014.39 — 체결가 885.61이 곧 갱신된 V′(1041.89)의 증거
        assertThat(output.points().get(2).totalAsset()).isEqualByComparingTo("2014.39");
        assertThat(output.tradeCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("램프: 입력한 gradient 램프가 롤오버 V′ 계산에 반영된다 (유예 0주·1주마다 G+1)")
    void 램프_파라미터가_롤오버_gradient에_반영된다() {
        // 위 롤오버 테스트와 같은 입력에 gGraceWeeks=0, gStepWeeks=1만 추가 — 01-08은 경과 1주,
        // gradientAt은 유예 경계 주차부터 1단계로 세므로 단계 수 = (1 − 0)/1 + 1 = 2 → G = 10 + 2 = 12
        // (poolLimitRate 램프는 pStepWeeks=0으로 꺼서 gradient 효과만 분리)
        // V′ = 1000 + 2000/12 + 0 + (0−1000)/(2√12) = 1166.6666667 − 144.3375673 = 1022.33
        // → lowerBand = 1022.33 × 0.85 = 868.98 → 3일차 저가 860에 1주 체결 → 2000 − 868.98 + 900 = 2031.02
        // 램프가 무시되면(G=10 고정) 체결가는 885.61이 되어 총자산이 2014.39로 나온다
        BacktestCommand command = new BacktestCommand(StrategyType.VR, StrategyTicker.TQQQ,
                LocalDate.parse("2024-01-01"), LocalDate.parse("2024-12-31"), new BigDecimal("2000"),
                null, BAND_WIDTH, 1, 0, new BigDecimal("1000"), null, null,
                new VrRampInput(null, 0, 1, null, null, null, 0, null), null);

        BacktestEngine.Output output = engine.run(List.of(
                candle("2024-01-01", 950, 1000, 900, 950),
                candle("2024-01-08", 950, 1000, 900, 950),
                candle("2024-01-09", 900, 950, 860, 900)
        ), command, SeedMarketInputs.NONE);

        assertThat(output.cycleCount()).isEqualTo(2);
        assertThat(output.points().get(2).totalAsset()).isEqualByComparingTo("2031.02");
    }

    @Test
    @DisplayName("초기 V 미입력 + 보유분이 있으면 첫 캔들 종가 × 보유수량을 V로 쓴다 (운영 등록과 동일 우선순위)")
    void 초기V_미입력이면_보유분_평가금이_V가_된다() {
        BacktestCommand command = new BacktestCommand(StrategyType.VR, StrategyTicker.TQQQ,
                LocalDate.parse("2024-01-01"), LocalDate.parse("2024-12-31"), BigDecimal.ZERO,
                null, BAND_WIDTH, 4, 0, null, 3, new BigDecimal("80"), null, null);

        assertThat(BacktestEngine.initialVrValue(command, new BigDecimal("100.005"))).isEqualByComparingTo("300.02");
        // 직접 입력(>0)이 있으면 그 값이 우선
        BacktestCommand explicit = new BacktestCommand(StrategyType.VR, StrategyTicker.TQQQ,
                LocalDate.parse("2024-01-01"), LocalDate.parse("2024-12-31"), BigDecimal.ZERO,
                null, BAND_WIDTH, 4, 0, new BigDecimal("500"), 3, new BigDecimal("80"), null, null);
        assertThat(BacktestEngine.initialVrValue(explicit, new BigDecimal("100"))).isEqualByComparingTo("500");
    }

    @Test
    @DisplayName("휴장 due일: 다음 거래일까지 기다리지 않고 직전 거래일에 그날 종가로 미리 롤오버하고, 그날을 새 사이클 시작일로 잡는다")
    void 휴장_due일은_직전_거래일에_미리_롤오버된다() {
        RecordingVr recorder = new RecordingVr();
        BacktestEngine vrEngine = new BacktestEngine(new CycleOrderStrategies(List.of(recorder)));

        // 2주 주기, 01-01 시작 → due 01-15(캔들 없음 = 휴장). 다음 캔들 01-16이 due를 넘으므로 01-12에 미리 롤오버해 평가·시작일 모두 01-12
        // 보유 10주 — 평가금 = 10 × 01-12 종가 100 = 1000 (실행일 01-16 종가 110을 쓰면 1100)
        // 사다리(매수 ≤ 85, 매도 ≥ 115)는 종가 100·110 평탄 캔들에 닿지 않아 체결 없음 → pool 2000 유지
        // V′ = 1000 + 2000/10 + (1000 − 1000)/(2√10) = 1200.00 (01-16 종가로 평가하면 1200 + 100/6.3246 = 1215.81)
        // 다음 due = 01-12 + 2주 = 01-26 → 01-26 캔들에서 세 번째 사이클 (실행일 01-16을 시작일로 쓰면 01-30으로 밀린다)
        BacktestCommand command = new BacktestCommand(StrategyType.VR, StrategyTicker.TQQQ,
                LocalDate.parse("2024-01-01"), LocalDate.parse("2024-12-31"), new BigDecimal("2000"),
                null, BAND_WIDTH, 2, 0, new BigDecimal("1000"), 10, new BigDecimal("100"), null, null);
        BacktestEngine.Output output = vrEngine.run(List.of(
                flat("2024-01-01", 100),
                flat("2024-01-12", 100),
                flat("2024-01-16", 110),
                flat("2024-01-26", 110)
        ), command, SeedMarketInputs.NONE);

        // 01-12 주문부터 새 V′ — 늦게(01-16) 롤오버하면 01-12 주문은 옛 V(1000)로 나간다
        assertThat(recorder.valueOn("2024-01-12")).isEqualByComparingTo("1200.00");
        assertThat(recorder.valueOn("2024-01-16")).isEqualByComparingTo("1200.00");
        assertThat(output.cycleStartDates()).containsExactly(LocalDate.parse("2024-01-12"), LocalDate.parse("2024-01-26"));
        assertThat(output.cycleCount()).isEqualTo(3);
        assertThat(output.tradeCount()).isZero();
    }

    @Test
    @DisplayName("휴장으로 당겨진 사이클의 다음 롤오버도 램프 주수를 일정대로 센다 — 최초 시작부터 25일 due를 3주가 아닌 4주로")
    void 당겨진_사이클의_다음_롤오버도_램프_주수를_일정대로_센다() {
        RecordingVr recorder = new RecordingVr();
        BacktestEngine vrEngine = new BacktestEngine(new CycleOrderStrategies(List.of(recorder)));

        // 위 휴장 테스트와 같은 흐름: 01-01 시작, 01-15 휴장 due를 01-12에 미리 롤오버 → 두 번째 due 01-26 (최초 시작부터 25일)
        // 램프: G 10에서 4주 유예 후 +1 → 일정상 4주째인 01-26 롤오버는 G 11 (25일을 3주로 내림하면 G 10)
        BacktestCommand command = new BacktestCommand(StrategyType.VR, StrategyTicker.TQQQ,
                LocalDate.parse("2024-01-01"), LocalDate.parse("2024-12-31"), new BigDecimal("2000"),
                null, BAND_WIDTH, 2, 0, new BigDecimal("1000"), 10, new BigDecimal("100"),
                new VrRampInput(10, 4, 52, 20, null, null, 0, null), null);
        vrEngine.run(List.of(
                flat("2024-01-01", 100),
                flat("2024-01-12", 100),
                flat("2024-01-16", 110),
                flat("2024-01-26", 110),
                flat("2024-01-29", 110)
        ), command, SeedMarketInputs.NONE);

        // 01-12 롤오버: 2주째라 G 10 → V 1200. 01-26 롤오버: 평가금 10 × 110 = 1100, 체결 없어 pool 2000
        assertThat(recorder.valueOn("2024-01-12")).isEqualByComparingTo("1200.00");
        BigDecimal expected = VrPosition.nextValue(new BigDecimal("1200.00"), new BigDecimal("2000"), 11, 0, new BigDecimal("1100"));
        assertThat(recorder.valueOn("2024-01-26")).isEqualByComparingTo(expected);
    }

    @Test
    @DisplayName("휴장 앞당김이 쌓여도(MLK 3일 + 성금요일 1일 = 4일) 램프 주수는 원래 일정대로 센다 — 16주째 롤오버에 G가 오른다")
    void 휴장_앞당김이_쌓여도_램프_주수는_원래_일정대로_센다() {
        RecordingVr recorder = new RecordingVr();
        BacktestEngine vrEngine = new BacktestEngine(new CycleOrderStrategies(List.of(recorder)));

        // 미국 세션일 기준 2026-12-21(월) 시작 = KST 12-22(화) 시작 2주 전략
        // due 2027-01-18(MLK 휴장) → 01-15(금)에 미리 롤오버(3일 당김), 이후 금요일 사이클
        // due 03-26(성금요일 휴장) → 03-25(목)에 미리 롤오버(1일 더, 누적 4일), 다음 due 04-08
        // 04-08은 원래 일정상 16주째 롤오버지만 최초 시작부터 108일이라 일수 반올림으로는 15주
        // 램프: G 10에서 16주 유예 후 +1 → 04-08 롤오버는 G 11이어야 한다
        // pool 100·보유 10주·종가 100 평탄 — V가 1000 근처에 머물러 사다리(매수 ≤ 0.85V/10, 매도 ≥ 1.15V/10)가 체결되지 않는다
        BacktestCommand command = new BacktestCommand(StrategyType.VR, StrategyTicker.TQQQ,
                LocalDate.parse("2026-12-21"), LocalDate.parse("2027-04-30"), new BigDecimal("100"),
                null, BAND_WIDTH, 2, 0, new BigDecimal("1000"), 10, new BigDecimal("100"),
                new VrRampInput(10, 16, 52, 20, null, null, 0, null), null);
        List<LocalDate> holidays = List.of(LocalDate.parse("2026-12-25"), LocalDate.parse("2027-01-01"),
                LocalDate.parse("2027-01-18"), LocalDate.parse("2027-02-15"), LocalDate.parse("2027-03-26"));
        List<DailyCandle> candles = new ArrayList<>();
        for (LocalDate d = LocalDate.parse("2026-12-21"); !d.isAfter(LocalDate.parse("2027-04-30")); d = d.plusDays(1)) {
            boolean weekend = d.getDayOfWeek().getValue() >= 6;
            if (!weekend && !holidays.contains(d)) candles.add(flat(d.toString(), 100));
        }

        BacktestEngine.Output output = vrEngine.run(candles, command, SeedMarketInputs.NONE);

        assertThat(output.tradeCount()).isZero();
        assertThat(output.cycleStartDates()).contains(LocalDate.parse("2027-01-15"), LocalDate.parse("2027-03-25"),
                LocalDate.parse("2027-04-08"));
        BigDecimal expected = VrPosition.nextValue(recorder.valueOn("2027-03-25"), new BigDecimal("100"), 11, 0,
                new BigDecimal("1000"));
        assertThat(recorder.valueOn("2027-04-08")).isEqualByComparingTo(expected);
    }

    @Test
    @DisplayName("V′≤0이면 롤오버를 보류하고 사이클을 유지하며 경고는 보류 구간당 1건만 남긴다")
    void V프라임이_0이하면_롤오버가_보류된다() {
        // V=100, pool=2000, G=40(인출식 기본값), recurring=−1000 → 인출 반영 예수금 1000 ≥ 0이라 인출 보류는 아니고
        // V′ = 100 + 2000/40 − 1000 + (0 − 100)/(2√40) = −857.91 ≤ 0 → V′ 보류 (사다리 매수는 저가 95 > 85라 미체결, 평가금 0)
        BacktestEngine.Output output = engine.run(List.of(
                candle("2024-01-01", 100, 105, 95, 100),
                candle("2024-01-08", 100, 105, 95, 100),
                candle("2024-01-09", 100, 105, 95, 100),
                candle("2024-01-10", 100, 105, 95, 100)
        ), vrCommand("2000", "100", 1, -1000), SeedMarketInputs.NONE);

        assertThat(output.cycleCount()).isEqualTo(1);
        // 도래일이 3일(01-08·09·10) 이어져도 경고는 1건 — 보류 상태가 풀릴 때까지 중복 기록하지 않는다
        assertThat(output.warnings()).containsExactly("2024-01-08: 다음 주기 목표 평가금(V)이 0 이하로 계산되어 VR 주기 갱신을 보류했습니다.");
        // 보류 시엔 자본 조정도 하지 않는다 — 원금·예수금 불변
        assertThat(output.points()).extracting(BacktestPoint::principal)
                .allSatisfy(p -> assertThat(p).isEqualByComparingTo("2000"));
    }

    @Test
    @DisplayName("적립식: 롤오버 시점에 적립금만큼 원금과 예수금이 함께 증가한다")
    void 적립식은_롤오버_시점에_원금이_증가한다() {
        // recurring=+500 → G=10, poolLimitRate=1.0(적립식 기본값) → poolLimit=1000.00
        // V=1000·밴드15% → lowerBand=850.00 ≤ poolLimit(1000) → 1일차에 사다리 LIMIT BUY 1주 @850.00 생성(bootstrap 아님)
        // 롤오버(01-08): 1주 @850 체결 후 pool 150, 평가금 1×100 → V′ = 1000 + 150/10 + 500 + (100−1000)/(2√10) = 1372.70 > 0 → 롤오버 진행
        // 1일차 종가 900 → 캡 945라 @850 그대로, 2일차 시가 900 > 850이라 지정가 850 체결
        BacktestEngine.Output output = engine.run(List.of(
                candle("2024-01-01", 900, 905, 95, 900),
                candle("2024-01-08", 900, 905, 95, 100),
                candle("2024-01-09", 200, 210, 190, 200)
        ), vrCommand("1000", "1000", 1, 500), SeedMarketInputs.NONE);

        assertThat(output.cycleCount()).isEqualTo(2);
        assertThat(output.points()).extracting(BacktestPoint::principal)
                .satisfiesExactly(
                        p -> assertThat(p).isEqualByComparingTo("1000"),  // 1일차
                        p -> assertThat(p).isEqualByComparingTo("1000"),  // 2일차 기록은 롤오버 판정 전 시점
                        p -> assertThat(p).isEqualByComparingTo("1500")); // 3일차: 적립 500 반영
        // 2일차: 1주 @850 체결(저가 95가 850 아래라 즉시 체결) → 현금 150 + 1주×종가100 = 250.00
        // 3일차: 현금 150 + 적립 500 = 650 + 1주×종가200 = 850.00
        assertThat(output.points().get(1).totalAsset()).isEqualByComparingTo("250.00");
        assertThat(output.points().get(2).totalAsset()).isEqualByComparingTo("850.00");
        assertThat(output.warnings()).isEmpty();
    }

    @Test
    @DisplayName("인출식: 인출 반영 후 예수금이 음수면 V′ 계산 전에 롤오버를 보류한다 (운영 VrCycleRolloverService와 동일)")
    void 인출액이_예수금을_초과하면_롤오버가_보류된다() {
        // seed=300, recurring=−1000 → 300 − 1000 < 0 → 보류(V′ 계산 안 함, 예수금·원금 불변, 경고 1건)
        BacktestEngine.Output output = engine.run(List.of(
                candle("2024-01-01", 100, 105, 95, 100),
                candle("2024-01-08", 100, 105, 95, 100),
                candle("2024-01-09", 100, 105, 95, 100)
        ), vrCommand("300", "5000", 1, -1000), SeedMarketInputs.NONE);

        assertThat(output.cycleCount()).isEqualTo(1);
        assertThat(output.warnings()).containsExactly("2024-01-08: 인출액이 예수금을 초과해 VR 주기 갱신을 보류했습니다.");
        assertThat(output.points()).extracting(BacktestPoint::principal)
                .allSatisfy(p -> assertThat(p).isEqualByComparingTo("300"));
    }

    @Test
    @DisplayName("보류가 여러 주기 이어지다 풀리면 가장 최근 롤오버일로 한 번만 넘기고 인출도 1회만 반영한다 (운영 VrRolloverSchedule과 동일)")
    void 보류가_여러_주기_이어지면_한_번에_넘긴다() {
        // 01-08부터 V′≤0으로 보류 → 01-22 급등으로 V′가 양수가 되며 해제
        BacktestEngine.Output output = engine.run(List.of(
                candle("2024-01-01", 100, 105, 95, 100),
                candle("2024-01-02", 100, 105, 95, 100),
                candle("2024-01-08", 100, 105, 95, 100),
                candle("2024-01-15", 100, 105, 95, 100),
                candle("2024-01-16", 100, 105, 95, 100),
                candle("2024-01-22", 30000, 30100, 29900, 30000),
                candle("2024-01-23", 30000, 30100, 29900, 30000),
                candle("2024-01-24", 30000, 30100, 29900, 30000)
        ), vrCommand("2000", "300", 1, -1000), SeedMarketInputs.NONE);

        assertThat(output.warnings()).anySatisfy(w -> assertThat(w).startsWith("2024-01-08: ").contains("보류"));
        assertThat(output.cycleStartDates()).containsExactly(LocalDate.parse("2024-01-22"));
        assertThat(output.points().getLast().principal()).isEqualByComparingTo("1000"); // 2000 − 1000 한 번
    }

    @Test
    @DisplayName("기준 매매표 없이 PRIVACY를 돌리면 주문 없이 결측 구간 경고 1건만 남긴다")
    void 기준매매표_없는_PRIVACY는_결측_경고만_남긴다() {
        BacktestEngine privacyEngine = new BacktestEngine(new CycleOrderStrategies(List.of(
                new PrivacyCycleOrderStrategy(new PrivacyStrategy()))));

        BacktestEngine.Output output = privacyEngine.run(List.of(
                candle("2024-01-02", 100, 105, 95, 100),
                candle("2024-01-03", 100, 105, 95, 100),
                candle("2024-01-04", 100, 105, 95, 100)
        ), privacyCommand("1000"), SeedMarketInputs.NONE);

        assertThat(output.tradeCount()).isZero();
        assertThat(output.warnings()).containsExactly("2024-01-03 ~ 2024-01-04(총 2일): 기준 매매표가 없어 매매하지 않았습니다.");
    }

    @Test
    @DisplayName("캔들이 비면 빈 결과를 반환한다")
    void 캔들이_없으면_빈_결과다() {
        BacktestEngine.Output output = engine.run(List.of(), vrCommand("1000", "1000", 4, 0), SeedMarketInputs.NONE);

        assertThat(output.points()).isEmpty();
        assertThat(output.tradeCount()).isZero();
        assertThat(output.cycleCount()).isZero();
    }

    @Test
    @DisplayName("V=0인 채로 보유가 생겨도 매도 사다리 생성이 skip되어 보유분이 유지된다")
    void V가_0인_상태에서_보유가_생겨도_매도_사다리가_생성되지_않는다() {
        // VrStrategy의 value=0 가드(commit d0056372)로 upperBand=0인 $0 매도 사다리 생성 자체가 막힌다.
        BacktestEngine.Output output = engine.run(List.of(
                candle("2024-01-02", 100, 105, 95, 100),
                candle("2024-01-03", 100, 105, 95, 100),
                candle("2024-01-04", 100, 105, 95, 100),
                candle("2024-01-05", 100, 105, 95, 100)
        ), vrCommand("1000", "0", 52, 0), SeedMarketInputs.NONE);

        // 1일차 bootstrap LOC 매수 7주가 2일차 종가 100에 체결된 뒤 V=0이라 매도 사다리가 없다 — 3·4일차 = 예수금 300 + 7주×100 = 1000
        assertThat(output.points().get(2).totalAsset()).isEqualByComparingTo("1000");
        assertThat(output.points().get(3).totalAsset()).isEqualByComparingTo("1000");
    }

    // 날짜별 plan() 입력 V값을 붙잡아 두는 VR 기록기 — 롤오버 V′를 주문 가격 역산 없이 직접 단언하기 위함
    private static final class RecordingVr extends VrCycleOrderStrategy {

        private final Map<LocalDate, BigDecimal> valueByDate = new LinkedHashMap<>();

        RecordingVr() {
            super(new VrStrategy());
        }

        @Override
        public Optional<OrderPlan> plan(PlanCommon ctx, VrInput in) {
            valueByDate.put(ctx.tradeDate(), in.value());
            return super.plan(ctx, in);
        }

        BigDecimal valueOn(String date) {
            BigDecimal value = valueByDate.get(LocalDate.parse(date));
            assertThat(value).as("%s VR plan() 호출 기록", date).isNotNull();
            return value;
        }
    }

    // --- INFINITE 픽스처 헬퍼 ---

    // 엔진이 조립해 넘긴 계획 입력을 날짜별로 붙잡아 두는 기록기 — mock이 아니라 실제 전략에 그대로 위임한다
    // Output(points/tradeCount)만으론 리버스모드 플래그·별지점 같은 내부 입력을 직접 단언할 수 없어 필요하다
    private static final class RecordingInfinite extends InfiniteCycleOrderStrategy {

        private final Map<LocalDate, Recorded> byDate = new LinkedHashMap<>();

        RecordingInfinite() {
            super(new InfiniteStrategy(), new ReverseInfiniteStrategy());
        }

        @Override
        public Optional<OrderPlan> plan(PlanCommon ctx, InfiniteInput in) {
            Optional<OrderPlan> result = super.plan(ctx, in);
            byDate.put(ctx.tradeDate(),
                    new Recorded(in, ctx.balance(), result.map(OrderPlan::orders).orElse(List.of())));
            return result;
        }

        Recorded on(String date) {
            Recorded recorded = byDate.get(LocalDate.parse(date));
            assertThat(recorded).as("%s 주문 생성 기록", date).isNotNull();
            return recorded;
        }
    }

    // 하루치 plan() 입력·출력 스냅샷
    private record Recorded(
            InfiniteInput inputs, // 엔진이 조립한 리버스모드·별지점·전일종가
            AccountBalance balance,                               // 체결 반영 후 잔고
            List<PlannedOrder> orders                                    // 캡 보정 전 전략 원본 주문
    ) {
        // 주문 다리 식별자 목록 — 전반/후반/리버스 패턴 판별용
        List<String> legs() {
            return orders.stream().map(PlannedOrder::orderLeg).toList();
        }

        // 전략 계산 시점 포지션 재구성 — currentRound/전후반 판정을 직접 단언하기 위함
        InfinitePosition position(int divisionCount) {
            return new InfinitePosition(balance, StrategyTicker.TQQQ, inputs.prevClosePrice(), divisionCount);
        }
    }

    private static BacktestCommand infiniteCommand(String from, String seed, int divisionCount) {
        return new BacktestCommand(StrategyType.INFINITE, StrategyTicker.TQQQ,
                LocalDate.parse(from), LocalDate.parse("2024-12-31"), new BigDecimal(seed),
                divisionCount, null, null, 0, null, null, null, null, null);
    }

    private static BacktestCommand infiniteCommandWithPosition(String from, String seed, int divisionCount,
                                                                int holdings, String avgPrice) {
        return new BacktestCommand(StrategyType.INFINITE, StrategyTicker.TQQQ,
                LocalDate.parse(from), LocalDate.parse("2024-12-31"), new BigDecimal(seed),
                divisionCount, null, null, 0, null, holdings, new BigDecimal(avgPrice), null, null);
    }

    private static DailyCandle flat(String date, double close) {
        return candle(date, close, close, close, close);
    }

    // --- INFINITE 경로 ---

    @Test
    @DisplayName("첫날부터 오늘 종가를 다음 세션 기준 전일종가로 써서 0회차 주문이 나온다 (워밍업 프리픽스 불필요)")
    void 첫날부터_오늘_종가로_0회차_주문을_만든다() {
        RecordingInfinite recorder = new RecordingInfinite();
        BacktestEngine infiniteEngine = new BacktestEngine(new CycleOrderStrategies(List.of(recorder)));

        // seed=1000, 4분할 → 1일차 종가 100이 다음 세션 주문의 전일종가 — holdings=0이어도 평단가 대용 100으로 계획 가능
        BacktestEngine.Output output = infiniteEngine.run(List.of(
                flat("2024-01-01", 100),
                flat("2024-01-02", 100),
                flat("2024-01-03", 90),
                candle("2024-01-04", 95, 100, 88, 95)
        ), infiniteCommand("2024-01-01", "1000", 4), SeedMarketInputs.NONE);

        assertThat(output.warnings()).isEmpty();
        // 1일차: 기준가 100 → unitAmount=1000/4=250.00, 별지점=100×1.15=115.00 → 첫 매수 단일 LOC @114.99 (접수 전 캡 105로 보정 → floor(250/105)=2주)
        assertThat(recorder.on("2024-01-01").inputs().prevClosePrice()).isEqualByComparingTo("100");
        assertThat(recorder.on("2024-01-01").legs())
                .containsExactly("INFINITE_FIRST_BUY",
                        "INFINITE_CORRECTION_01", "INFINITE_CORRECTION_02", "INFINITE_CORRECTION_03");

        // 2일차 종가 100에 첫 매수 2주(캡 105) 체결 → 예수금 800, 2주
        // 3일차 종가 90에 2일차 LOC 매수 2건(@100 / 109→캡 105) 체결 → 예수금 620, 4주 → 620 + 4×90 = 980
        // 3일차 계획(기준가 90, 캡 94.50): 매수 @95·@98.80은 캡 94.50으로 보정 → 4일차 종가 95 > 94.50 미체결,
        // LOC 매도 @98.81·지정가 매도 @109.25도 미체결 → 620 + 4×95 = 1000
        assertThat(output.points()).extracting(BacktestPoint::totalAsset)
                .satisfiesExactly(
                        p -> assertThat(p).isEqualByComparingTo("1000"),
                        p -> assertThat(p).isEqualByComparingTo("1000"),
                        p -> assertThat(p).isEqualByComparingTo("980"),
                        p -> assertThat(p).isEqualByComparingTo("1000"));
        assertThat(output.tradeCount()).isEqualTo(3); // 첫 매수 1건 + 2일차 매수 2건
        assertThat(output.cycleCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("주문 기준가(전일종가)는 오늘 종가다 — 오늘 만든 주문은 다음 세션에 체결되므로 운영의 S-1 확정 종가와 같다")
    void 주문_기준가는_오늘_종가다() {
        RecordingInfinite recorder = new RecordingInfinite();
        BacktestEngine infiniteEngine = new BacktestEngine(new CycleOrderStrategies(List.of(recorder)));

        // 종가가 100 → 120으로 바뀌는 날 — 하루 묵은 값(100)을 쓰면 캡·0회차 기준가가 전부 어긋난다
        infiniteEngine.run(List.of(flat("2024-01-01", 100), flat("2024-01-02", 120)),
                infiniteCommand("2024-01-01", "1000", 4), SeedMarketInputs.NONE);

        assertThat(recorder.on("2024-01-01").inputs().prevClosePrice()).isEqualByComparingTo("100");
        assertThat(recorder.on("2024-01-02").inputs().prevClosePrice()).isEqualByComparingTo("120");
    }

    @Test
    @DisplayName("initialHoldings/initialAvgPrice로 시작하면 첫날 총자산에 기존 보유분 시장가가 반영된다")
    void 기존_보유분으로_시작하면_첫날_총자산에_반영된다() {
        RecordingInfinite recorder = new RecordingInfinite();
        BacktestEngine infiniteEngine = new BacktestEngine(new CycleOrderStrategies(List.of(recorder)));

        // 보유 5주(평단가 80)로 시작
        BacktestEngine.Output output = infiniteEngine.run(List.of(
                flat("2024-01-02", 100)
        ), infiniteCommandWithPosition("2024-01-02", "0", 4, 5, "80"), SeedMarketInputs.NONE);

        // 첫날(01-02) 총자산 = 예수금 0 + 보유 5주 × 종가 100 = 500
        assertThat(output.points()).extracting(BacktestPoint::totalAsset)
                .satisfiesExactly(p -> assertThat(p).isEqualByComparingTo("500"));
        // 원금 = 시드 0 + 시작 보유분 평가금(5주×첫 캔들 종가 100) = 500 — 수익률 기준(첫날 총자산)과 같은 기준
        assertThat(output.points().getFirst().principal()).isEqualByComparingTo("500");
    }

    @Test
    @DisplayName("initialHoldings>0인데 initialAvgPrice가 없으면 NPE 대신 명확한 예외로 거부한다")
    void 보유_수량만_있고_평단가가_없으면_명확히_거부한다() {
        RecordingInfinite recorder = new RecordingInfinite();
        BacktestEngine infiniteEngine = new BacktestEngine(new CycleOrderStrategies(List.of(recorder)));
        BacktestCommand command = new BacktestCommand(StrategyType.INFINITE, StrategyTicker.TQQQ,
                LocalDate.parse("2024-01-02"), LocalDate.parse("2024-12-31"), new BigDecimal("0"),
                4, null, null, 0, null, 5, null, null, null);

        assertThatThrownBy(() -> infiniteEngine.run(List.of(flat("2024-01-02", 100)), command, SeedMarketInputs.NONE))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("평단가");
    }

    @Test
    @DisplayName("일반모드: currentRound가 divisionCount/2를 넘으면 전반 2건 매수에서 후반 단일 매수로 패턴이 바뀐다")
    void 전반에서_후반으로_주문_패턴이_전환된다() {
        RecordingInfinite recorder = new RecordingInfinite();
        BacktestEngine infiniteEngine = new BacktestEngine(new CycleOrderStrategies(List.of(recorder)));

        // 4분할이라 전후반 경계는 currentRound=2.0 — 종가를 계단식으로 내려 회차를 끌어올린다
        BacktestEngine.Output output = infiniteEngine.run(List.of(
                flat("2024-01-01", 100), flat("2024-01-02", 100), flat("2024-01-03", 90),
                flat("2024-01-04", 85), flat("2024-01-05", 80)
        ), infiniteCommand("2024-01-01", "1000", 4), SeedMarketInputs.NONE);

        // 3일차: 4주·평단 95.0000·예수금 620 → 매입금 380 ÷ 단위금액 250.00 = 1.52회차 (< 2.0) → 전반
        Recorded early = recorder.on("2024-01-03");
        assertThat(early.position(4).currentRound()).isEqualTo(1.52);
        assertThat(early.position(4).isEarlyStage()).isTrue();
        assertThat(early.legs()).containsExactly("INFINITE_EARLY_AVG_BUY", "INFINITE_EARLY_REF_BUY",
                "INFINITE_CORRECTION_01", "INFINITE_CORRECTION_02", "INFINITE_CORRECTION_03",
                "INFINITE_LOC_SELL", "INFINITE_LIMIT_SELL");

        // 4일차: 캡 보정 매수 2주가 종가 85에 체결 → 6주·평단 91.67(550÷6 scale 2)·예수금 450 → 매입금 550.02 ÷ 단위금액 250.01((450+550.02)/4 = 250.005 → 250.01) = 2.19999회차 (≥ 2.0) → 후반
        Recorded late = recorder.on("2024-01-04");
        assertThat(late.position(4).currentRound()).isCloseTo(2.1999920, within(1e-6));
        assertThat(late.position(4).isEarlyStage()).isFalse();
        assertThat(late.legs()).containsExactly("INFINITE_LATE_REF_BUY", "INFINITE_CORRECTION_01", "INFINITE_CORRECTION_02", "INFINITE_CORRECTION_03", "INFINITE_LOC_SELL", "INFINITE_LIMIT_SELL");
        // 후반 매수 = 250.01 ÷ LOC 매수가 90.29(별지점 90.30 − 0.01) 내림 = 2주. offset = 0.15×(1−2×2.199992/4) = −0.0149994(반올림 안 함) → 91.67 × 0.9850006 = 90.29500.. → 별지점 90.30 (반 센트 경계에서 5e-6 위 — 단위금액 반올림 250.01 때문)
        assertThat(late.orders().getFirst().quantity()).isEqualTo(2);
        assertThat(late.orders().getFirst().price()).isEqualByComparingTo("90.29");

        // 5일차 종가 80에 캡(85×1.05=89.25) 보정 매수 3주 체결 → 예수금 450 − 240 = 210 + 9주×80 = 930
        assertThat(output.points().getLast().totalAsset()).isEqualByComparingTo("930");
        assertThat(output.cycleCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("리버스모드 진입: 첫날은 MOC 매도만, 둘째 날부터 별지점 기준 LOC 매도·쿼터매수가 나온다")
    void 리버스모드_진입_첫날은_MOC_매도만_생성된다() {
        RecordingInfinite recorder = new RecordingInfinite();
        BacktestEngine infiniteEngine = new BacktestEngine(new CycleOrderStrategies(List.of(recorder)));

        // 11주·평단 76.7172·예수금 105로 시작 → 단위금액 (105 + 11×76.7172) ÷ 4 = 237.22 > 예수금 105 → 첫날부터 isFinalRound 성립
        // (일반모드에서 진입까지 키우는 시나리오는 캡 보정 매수가 예산 검증에 거절돼 최종회차에 닿지 않는다)
        // 종가는 리버스 종료선(평단 × 0.85 = 65.21) 아래로 둬 2일차에도 리버스모드가 유지되게 한다
        BacktestEngine.Output output = infiniteEngine.run(List.of(
                flat("2024-01-01", 64), flat("2024-01-02", 60)
        ), infiniteCommandWithPosition("2024-01-01", "105", 4, 11, "76.7172"), SeedMarketInputs.NONE);

        Recorded firstDay = recorder.on("2024-01-01");
        assertThat(firstDay.inputs().isReverseMode()).isTrue();
        assertThat(firstDay.inputs().isFirstReverseDay()).isTrue();
        // 진입 첫날은 별지점을 계산하지 않는다(즉시 청산 시작)
        assertThat(firstDay.inputs().starPointPrice()).isNull();
        assertThat(firstDay.legs()).containsExactly("REVERSE_INFINITE_MOC_SELL");
        // MOC 매도 수량 = 11주 ÷ (4분할/2) = 5주
        assertThat(firstDay.orders().getFirst().quantity()).isEqualTo(5);
        assertThat(firstDay.orders().getFirst().orderType()).isEqualTo(OrderType.MOC);

        // 2일차: 별지점 = 최근 종가(64·60) 평균 = 62.00 — 시작 전 종가를 주지 않은 호출이라 창에 2개뿐
        Recorded secondDay = recorder.on("2024-01-02");
        assertThat(secondDay.inputs().isFirstReverseDay()).isFalse();
        assertThat(secondDay.inputs().starPointPrice()).isEqualByComparingTo("62.00");
        assertThat(secondDay.legs()).containsExactly("REVERSE_INFINITE_LOC_BUY", "REVERSE_INFINITE_LOC_SELL");
        // 쿼터매수 = (예수금 405 ÷ 4) ÷ 61.99 내림 = 1주 @별지점−0.01, LOC 매도 = 6주 ÷ 2 = 3주 @별지점
        assertThat(secondDay.orders().getFirst().quantity()).isEqualTo(1);
        assertThat(secondDay.orders().getFirst().price()).isEqualByComparingTo("61.99");
        assertThat(secondDay.orders().get(1).quantity()).isEqualTo(3);
        assertThat(secondDay.orders().get(1).price()).isEqualByComparingTo("62.00");

        // 1일차 MOC 매도 5주가 2일차 종가 60에 체결 → 예수금 105 + 300 = 405 + 6주×60 = 765.00
        assertThat(output.points().getLast().totalAsset()).isEqualByComparingTo("765");
        assertThat(output.cycleCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("리버스모드 종료: 종가가 평단×(1−목표수익률) 이상으로 회복되면 일반모드로 복귀한다")
    void 종가가_회복되면_리버스모드가_종료된다() {
        RecordingInfinite recorder = new RecordingInfinite();
        BacktestEngine infiniteEngine = new BacktestEngine(new CycleOrderStrategies(List.of(recorder)));

        // 5일차: 9주·평단 87.7778·예수금 210 < 단위금액 250 → 리버스모드 진입(MOC 4주)
        // 6일차: MOC 4주가 종가 75에 체결, 회복 임계선 = 평단 87.7778 × (1 − 0.15) = 74.61 → 75 ≥ 74.61이라 복귀
        BacktestEngine.Output output = infiniteEngine.run(List.of(
                flat("2024-01-01", 100), flat("2024-01-02", 100), flat("2024-01-03", 90),
                flat("2024-01-04", 85), flat("2024-01-05", 80), flat("2024-01-06", 75)
        ), infiniteCommand("2024-01-01", "1000", 4), SeedMarketInputs.NONE);

        assertThat(recorder.on("2024-01-05").inputs().isReverseMode()).isTrue();

        Recorded back = recorder.on("2024-01-06");
        assertThat(back.inputs().isReverseMode()).isFalse();
        assertThat(back.inputs().starPointPrice()).isNull();
        // 일반모드 주문 다리로 복귀 — 5주·평단 87.7778·예수금 510 → 단위금액 (510 + 438.89)/4 = 237.22, 1.85회차라 전반
        assertThat(back.position(4).currentRound()).isCloseTo(1.8501033, within(1e-6));
        assertThat(back.legs()).containsExactly("INFINITE_EARLY_AVG_BUY", "INFINITE_EARLY_REF_BUY",
                "INFINITE_CORRECTION_01", "INFINITE_CORRECTION_02", "INFINITE_CORRECTION_03",
                "INFINITE_LOC_SELL", "INFINITE_LIMIT_SELL");

        // 예수금 210 + MOC 4주×75 = 510 + 5주×75 = 885.00
        assertThat(output.points().getLast().totalAsset()).isEqualByComparingTo("885");
        assertThat(output.cycleCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("사이클 종료·재시작: 청산되면 cycleCount가 늘고 리버스모드는 꺼지며 예수금은 그대로 이월된다")
    void 청산되면_새_사이클이_리버스모드_해제_상태로_시작된다() {
        RecordingInfinite recorder = new RecordingInfinite();
        BacktestEngine infiniteEngine = new BacktestEngine(new CycleOrderStrategies(List.of(recorder)));

        // 2분할이면 리버스모드 MOC 매도 수량 = holdings ÷ (2/2) = 전량이라 리버스모드 상태 그대로 청산에 도달한다
        // nextReverseMode()는 holdings=0이면 "유지"를 반환하므로, 새 사이클이 일반모드로 시작되는 건 rotateCycle()의 리셋 덕분이다
        BacktestEngine.Output output = infiniteEngine.run(List.of(
                flat("2024-01-01", 100), flat("2024-01-02", 100), flat("2024-01-03", 99),
                flat("2024-01-04", 95), flat("2024-01-05", 90)
        ), infiniteCommand("2024-01-01", "1000", 2), SeedMarketInputs.NONE);

        // 1일차 매수 5주(@100, 캡 보정분 포함)가 2일차 체결 → 1.0회차(후반) 매수 5주 @99.99(별지점 100 − 0.01)가 3일차 종가 99에 체결
        // 3일차: 10주·평단 99.50·예수금 5 → 단위금액 500.00 > 5 → 리버스모드 진입, 전량(10주) MOC 매도
        Recorded liquidating = recorder.on("2024-01-03");
        assertThat(liquidating.inputs().isReverseMode()).isTrue();
        assertThat(liquidating.inputs().isFirstReverseDay()).isTrue();
        assertThat(liquidating.orders().getFirst().quantity()).isEqualTo(10);

        // 4일차: 10주가 종가 95에 전량 체결 → holdings 0 → 사이클 종료·즉시 재시작
        Recorded restarted = recorder.on("2024-01-04");
        assertThat(output.cycleCount()).isEqualTo(2);
        assertThat(output.cycleStartDates()).containsExactly(LocalDate.parse("2024-01-04")); // 청산 당일 재시작
        assertThat(restarted.balance().holdings()).isZero();
        // 리버스모드 리셋 — 새 사이클은 항상 일반모드 0회차로 시작한다(일반모드라 별지점 없음)
        assertThat(restarted.inputs().isReverseMode()).isFalse();
        assertThat(restarted.inputs().isFirstReverseDay()).isFalse();
        assertThat(restarted.inputs().starPointPrice()).isNull();
        assertThat(restarted.legs()).containsExactly("INFINITE_FIRST_BUY",
                        "INFINITE_CORRECTION_01", "INFINITE_CORRECTION_02", "INFINITE_CORRECTION_03");

        // 자산은 시드로 리셋되지 않고 그대로 이월된다 — 예수금 5 + 매도대금 950 = 955.00
        assertThat(restarted.balance().deposit()).isEqualByComparingTo("955");
        // 5일차: 새 사이클 매수가 종가 90에 체결돼도 총자산은 예수금 + 보유×90 = 955.00
        assertThat(output.points().getLast().totalAsset()).isEqualByComparingTo("955");
        assertThat(output.warnings()).isEmpty();
    }

    @Test
    @DisplayName("별지점은 운영처럼 직전 5거래일 종가 평균 — 사이클 경계에서 비우지 않는다")
    void 별지점_윈도우는_사이클_경계와_무관하다() {
        RecordingInfinite recorder = new RecordingInfinite();
        BacktestEngine infiniteEngine = new BacktestEngine(new CycleOrderStrategies(List.of(recorder)));

        // 사이클 A(01-02~01-04)는 1000달러대 고가 구간, 사이클 B(01-04~)는 그보다 낮은 구간
        BacktestEngine.Output output = infiniteEngine.run(List.of(
                flat("2024-01-02", 1000),
                flat("2024-01-03", 1000),
                candle("2024-01-04", 1100, 1200, 1080, 1160), // 지정가 매도 1주@1150 체결 → 전량 청산 → 사이클 종료
                flat("2024-01-05", 1040),
                candle("2024-01-06", 1100, 1110, 1095, 1100), // 종가가 별지점 매수가보다 높아 매수 미체결
                flat("2024-01-07", 990),                      // 사이클 B 리버스모드 진입(첫날)
                flat("2024-01-08", 800)                       // 사이클 B 리버스모드 둘째 날 — 별지점 산출
        ), infiniteCommand("2024-01-02", "2000", 4), SeedMarketInputs.NONE);

        assertThat(output.cycleCount()).isEqualTo(2);
        // 청산 당일이 곧 사이클 B의 0회차 — 예수금 1000 + 매도대금 1150 = 2150.00이 그대로 이월된다
        assertThat(recorder.on("2024-01-04").balance().holdings()).isZero();
        assertThat(recorder.on("2024-01-04").balance().deposit()).isEqualByComparingTo("2150.00");

        assertThat(recorder.on("2024-01-07").inputs().isFirstReverseDay()).isTrue();

        // 운영 InfiniteKind는 사이클과 무관하게 직전 5거래일 일봉 종가를 쓴다 — 사이클 A 청산일 종가 1160도 들어간다
        // [1160·1040·1100·990·800] 평균 = 5090 ÷ 5 = 1018.00 (사이클 B 종가만 쓰면 982.50)
        Recorded starDay = recorder.on("2024-01-08");
        assertThat(starDay.inputs().isReverseMode()).isTrue();
        assertThat(starDay.inputs().isFirstReverseDay()).isFalse();
        assertThat(starDay.inputs().starPointPrice()).isEqualByComparingTo("1018.00");
    }

    @Test
    @DisplayName("시작 전 종가로 별지점 창을 채워 시작 직후 리버스모드도 5거래일 평균을 쓴다")
    void 시작_전_종가로_별지점_창을_채운다() {
        RecordingInfinite recorder = new RecordingInfinite();
        BacktestEngine infiniteEngine = new BacktestEngine(new CycleOrderStrategies(List.of(recorder)));

        // 리버스모드_진입 시나리오와 같은 시작 포지션 — 1일차 진입, 2일차 별지점
        infiniteEngine.run(List.of(flat("2024-01-01", 64), flat("2024-01-02", 60)),
                infiniteCommandWithPosition("2024-01-01", "105", 4, 11, "76.7172"),
                SeedMarketInputs.closesBeforeStart(List.of(
                        new BigDecimal("80"), new BigDecimal("72"), new BigDecimal("70"), new BigDecimal("68"), new BigDecimal("66"))));

        // 창 5개: 시작 전 [80·72·70·68·66] → 64·60이 들어오며 오래된 값부터 밀려 [70·68·66·64·60] = 328 ÷ 5 = 65.60
        // (채우지 않으면 시작 후 종가 2개 평균 62.00)
        assertThat(recorder.on("2024-01-02").inputs().starPointPrice()).isEqualByComparingTo("65.60");
    }

    // --- PRIVACY 픽스처 헬퍼 ---

    // 날짜별 plan() 결과를 붙잡아 두는 기록기 — 캡 보정 전 전략 원본 주문을 그대로 담는다
    // 기록 키는 계획일(캔들 날짜)이고, 기준 매매표 맵 키는 그 표가 적용되는 세션(= 계획일 다음 캔들) 날짜다
    // 기준 매매표가 없는 날도 엔진이 plan()을 호출하므로 "그날 주문이 비었다"까지 직접 단언할 수 있다
    private static final class RecordingPrivacy extends PrivacyCycleOrderStrategy {

        private final Map<LocalDate, List<PlannedOrder>> byDate = new LinkedHashMap<>();

        private final Map<LocalDate, AccountBalance> balances = new LinkedHashMap<>(); // 계획 시점 전략 잔고

        RecordingPrivacy() {
            super(new PrivacyStrategy());
        }

        @Override
        public Optional<OrderPlan> plan(PlanCommon ctx, PrivacyInput in) {
            Optional<OrderPlan> result = super.plan(ctx, in);
            byDate.put(ctx.tradeDate(), result.map(OrderPlan::orders).orElse(List.of()));
            balances.put(ctx.tradeDate(), ctx.balance());
            return result;
        }

        List<PlannedOrder> on(String date) {
            List<PlannedOrder> orders = byDate.get(LocalDate.parse(date));
            assertThat(orders).as("%s plan() 호출 기록", date).isNotNull();
            return orders;
        }
    }

    private static BacktestEngine privacyEngine(RecordingPrivacy recorder) {
        return new BacktestEngine(new CycleOrderStrategies(List.of(recorder)));
    }

    private static BacktestCommand privacyCommand(String seed) {
        return new BacktestCommand(StrategyType.PRIVACY, StrategyTicker.SOXL,
                LocalDate.parse("2024-01-01"), LocalDate.parse("2024-12-31"), new BigDecimal(seed),
                null, null, null, 0, null, null, null, null, null);
    }

    private static BacktestCommand privacyCommandWithPosition(String seed, int holdings, String avgPrice) {
        return new BacktestCommand(StrategyType.PRIVACY, StrategyTicker.SOXL,
                LocalDate.parse("2024-01-01"), LocalDate.parse("2024-12-31"), new BigDecimal(seed),
                null, null, null, 0, null, holdings, new BigDecimal(avgPrice), null, null);
    }

    // 기준 매매표 픽스처 — FIDA 보유가 있으면 평단 100(테스트 종가와 같아 FIDA 자산 = currentCycleStart)
    private static PrivacyTradeBase privacyBase(String currentCycleStart, int holdings, PrivacyTrade... trades) {
        return privacyBase(currentCycleStart, holdings, holdings > 0 ? "100" : null, trades);
    }

    private static PrivacyTradeBase privacyBase(String currentCycleStart, int holdings, String avgPrice, PrivacyTrade... trades) {
        return new PrivacyTradeBase(null, avgPrice == null ? null : new BigDecimal(avgPrice), holdings, BigDecimal.ZERO,
                new BigDecimal(currentCycleStart), List.of(trades));
    }

    // 가격은 문자열 생성자로 — 배수·캡 결과가 소수 자리 없이 그대로 드러나게 한다
    private static PrivacyTrade trade(String date, OrderType orderType, OrderDirection direction,
                                      Integer quantity, String price) {
        return new PrivacyTrade(LocalDate.parse(date), StrategyTicker.SOXL, orderType, direction,
                quantity, new BigDecimal(price));
    }

    // --- PRIVACY 경로 ---

    @Test
    @DisplayName("초기 보유 포지션이 있으면 배수 산출 자본에 시작일 종가 평가액이 반영된다")
    void 보유_포지션이_있으면_배수_산출에_반영된다() {
        RecordingPrivacy recorder = new RecordingPrivacy();

        // 예수금 0 + 보유 5주 × 첫날 종가 100 = 우리 500 ÷ FIDA(500 − 5×100 + 5×100 = 500) = 배수 1.00 → 기준표 BUY 3주 그대로 유지
        // (보유분 시장가를 빼먹으면 자본이 0이 되어 배수 0.00 → 주문이 통째로 사라진다)
        // 기준표 목표 보유량(5×배수1.00=5)을 현재 보유(5)와 맞춰 보유 보정(diff) 없이 배수 반영만 순수하게 검증한다
        // 01-02 세션 기준표는 그 전날(01-01) 캔들 처리 끝에 계획된다
        BacktestEngine.Output output = privacyEngine(recorder).run(List.of(
                flat("2024-01-01", 100),
                flat("2024-01-02", 100)
        ), privacyCommandWithPosition("0", 5, "70"), SeedMarketInputs.privacy(Map.of(LocalDate.parse("2024-01-02"), privacyBase("500", 5,
                trade("2024-01-02", OrderType.LOC, OrderDirection.BUY, 3, "90")))));

        assertThat(recorder.on("2024-01-01"))
                .filteredOn(o -> o.direction() == OrderDirection.BUY)
                .extracting(PlannedOrder::quantity)
                .containsExactly(3);
    }

    @Test
    @DisplayName("PRIVACY 배수는 전일종가 기준 우리 자산 ÷ FIDA 자산이다")
    void PRIVACY_배수는_전일종가_자산비() {
        RecordingPrivacy recorder = new RecordingPrivacy();

        // 우리 10000(예수금, 보유 0) ÷ FIDA 5000(사이클 시작, 실현 0, 보유 0) = 2.00 → 기준표 BUY 3주가 FIDA 수량 × 2 = 6주
        privacyEngine(recorder).run(List.of(
                flat("2024-01-01", 100),
                flat("2024-01-02", 100)
        ), privacyCommand("10000"), SeedMarketInputs.privacy(Map.of(LocalDate.parse("2024-01-02"), privacyBase("5000", 0,
                trade("2024-01-02", OrderType.LOC, OrderDirection.BUY, 3, "90")))));

        assertThat(recorder.on("2024-01-01"))
                .filteredOn(o -> o.direction() == OrderDirection.BUY)
                .extracting(PlannedOrder::quantity)
                .containsExactly(6);
    }

    @Test
    @DisplayName("PRIVACY 자산 무효 세션은 주문 없이 경고 후 다음 세션은 계속 진행한다")
    void PRIVACY_자산_무효_세션은_주문없이_경고_후_계속() {
        RecordingPrivacy recorder = new RecordingPrivacy();

        // 01-02 세션 기준표: FIDA 보유 3주인데 평단 null → 무효. 01-03 세션 기준표는 정상(우리 1000 ÷ FIDA 500 = 2.00 → 6주)
        BacktestEngine.Output output = privacyEngine(recorder).run(List.of(
                flat("2024-01-01", 100),
                flat("2024-01-02", 100),
                flat("2024-01-03", 100)
        ), privacyCommand("1000"), SeedMarketInputs.privacy(Map.of(
                LocalDate.parse("2024-01-02"), privacyBase("500", 3, (String) null,
                        trade("2024-01-02", OrderType.LOC, OrderDirection.BUY, 3, "90")),
                LocalDate.parse("2024-01-03"), privacyBase("500", 0,
                        trade("2024-01-03", OrderType.LOC, OrderDirection.BUY, 3, "90")))));

        assertThat(recorder.byDate).doesNotContainKey(LocalDate.parse("2024-01-01")); // 무효 세션은 plan()이 예외로 끝나 주문 없음
        assertThat(output.warnings()).anySatisfy(w -> assertThat(w).contains("2024-01-02", "PRIVACY 배수 산출 불가"));
        assertThat(recorder.on("2024-01-02")).filteredOn(o -> o.direction() == OrderDirection.BUY)
                .extracting(PlannedOrder::quantity).containsExactly(6);
    }

    @Test
    @DisplayName("기준 매매표가 있는 날만 주문이 생성되고, 없는 날은 주문 없이 지나가며 결측 구간이 요약된다")
    void 기준매매표가_있는_날만_주문이_생성된다() {
        RecordingPrivacy recorder = new RecordingPrivacy();

        // 우리 자산 1000(예수금, 보유 0) ÷ FIDA 자산 500(사이클 시작) = 배수 2.00 → 기준표 BUY 3주가 6주로 스케일
        // 01-02 세션 기준표만 있다 — 01-01 캔들 처리 끝에 계획, 01-02에 체결 판정
        BacktestEngine.Output output = privacyEngine(recorder).run(List.of(
                flat("2024-01-01", 100),
                flat("2024-01-02", 90),
                flat("2024-01-03", 80),
                flat("2024-01-04", 80)
        ), privacyCommand("1000"), SeedMarketInputs.privacy(Map.of(LocalDate.parse("2024-01-02"), privacyBase("500", 0,
                trade("2024-01-02", OrderType.LOC, OrderDirection.BUY, 3, "90")))));

        // 01-01 계획: 01-02 기준표 → BUY 6주 @90 (캡 = 01-01 종가 100 × 1.05 = 105 미적용)
        assertThat(recorder.on("2024-01-01")).singleElement()
                .satisfies(o -> assertThat(o.quantity()).isEqualTo(6),
                        o -> assertThat(o.price()).isEqualByComparingTo("90"));
        // 01-02·01-03 계획: 다음 세션(01-03·01-04) 기준표 없음 → 주문 자체가 없다 (01-04는 마지막 캔들이라 계획 없음)
        assertThat(recorder.on("2024-01-02")).isEmpty();
        assertThat(recorder.on("2024-01-03")).isEmpty();

        // 01-02 종가 90에 LOC 6주 체결(540) → 예수금 460, 이후엔 신규 주문이 없어 체결도 없다
        assertThat(output.points()).extracting(BacktestPoint::totalAsset)
                .satisfiesExactly(
                        p -> assertThat(p).isEqualByComparingTo("1000"),  // 01-01
                        p -> assertThat(p).isEqualByComparingTo("1000"),  // 01-02: 460 + 6주×90
                        p -> assertThat(p).isEqualByComparingTo("940"),   // 01-03: 460 + 6주×80
                        p -> assertThat(p).isEqualByComparingTo("940"));  // 01-04
        assertThat(output.tradeCount()).isEqualTo(1);
        assertThat(output.cycleCount()).isEqualTo(1);
        // 연속 결측 2일은 개별 경고가 아니라 구간 1건으로 요약된다
        assertThat(output.warnings()).containsExactly("2024-01-03 ~ 2024-01-04(총 2일): 기준 매매표가 없어 매매하지 않았습니다.");
    }

    @Test
    @DisplayName("배수 계약 회귀: 시드를 2배로 올리면 같은 기준표에 대해 주문 수량도 정확히 2배가 된다")
    void 시드를_2배로_올리면_주문_수량도_2배가_된다() {
        // base.holdings=0이라 보유 보정(diff)이 0 — 순수하게 multiple = 우리 자산 ÷ FIDA 자산(currentCycleStart)만 검증한다
        // FIDA 자산 500 기준: 우리 자산 1000 → 배수 2.00 → 3주×2 = 6주 / 우리 자산 2000 → 배수 4.00 → 3주×4 = 12주
        Map<LocalDate, PrivacyTradeBase> bases = Map.of(LocalDate.parse("2024-01-02"), privacyBase("500", 0,
                trade("2024-01-02", OrderType.LOC, OrderDirection.BUY, 3, "90")));
        List<DailyCandle> candles = List.of(flat("2024-01-01", 100), flat("2024-01-02", 100));

        RecordingPrivacy single = new RecordingPrivacy();
        privacyEngine(single).run(candles, privacyCommand("1000"), SeedMarketInputs.privacy(bases));
        RecordingPrivacy doubled = new RecordingPrivacy();
        privacyEngine(doubled).run(candles, privacyCommand("2000"), SeedMarketInputs.privacy(bases));

        // 01-02 세션 기준표는 01-01 계획에서 쓰인다
        assertThat(single.on("2024-01-01")).singleElement()
                .satisfies(o -> assertThat(o.quantity()).isEqualTo(6));
        assertThat(doubled.on("2024-01-01")).singleElement()
                .satisfies(o -> assertThat(o.quantity()).isEqualTo(12));
    }

    @Test
    @DisplayName("사이클 종료·재시작: 청산되면 cycleCount가 늘고 배수 기준 자산이 시드가 아닌 청산 시점 예수금으로 갱신된다")
    void 청산되면_배수_기준_자산이_청산_시점_예수금으로_갱신된다() {
        RecordingPrivacy recorder = new RecordingPrivacy();

        // 01-01 계획 BUY 1주 @100(01-02 기준표) → 01-02 종가 100에 체결(예수금 900)
        // → 01-02 계획 잔량 전량 매도(SELL null quantity, 01-03 기준표) → 01-03 종가 60에 체결 → 예수금 960·보유 0
        // → 01-03 계획에서 사이클 종료·재시작, 개장 자산 = 960
        // 01-04 기준표는 currentCycleStart=96 → 올바르면 배수 960/96 = 10.00 → 10주×10 = 100주
        // 시드(1000)로 잘못 리셋하면 배수 1000/96 = 10.41 → 104주가 되어 값이 어긋난다
        // 그 100주 LOC 매수(@60 = 6,000)는 예수금 960을 넘어 16주로 줄어 접수되고, 01-04 종가 70이라 체결되지 않는다(recorder는 축소 전 원본을 기록)
        BacktestEngine.Output output = privacyEngine(recorder).run(List.of(
                flat("2024-01-01", 100),
                flat("2024-01-02", 100),
                flat("2024-01-03", 60),
                flat("2024-01-04", 70)
        ), privacyCommand("1000"), SeedMarketInputs.privacy(Map.of(
                LocalDate.parse("2024-01-02"), privacyBase("1000", 0,
                        trade("2024-01-02", OrderType.LOC, OrderDirection.BUY, 1, "100")),
                LocalDate.parse("2024-01-03"), privacyBase("1000", 0,
                        trade("2024-01-03", OrderType.LOC, OrderDirection.SELL, null, "50")),
                LocalDate.parse("2024-01-04"), privacyBase("96", 0,
                        trade("2024-01-04", OrderType.LOC, OrderDirection.BUY, 10, "60")))));

        // 01-02 계획: 보유 1주 전량을 잔량 매도로 내보낸다
        assertThat(recorder.on("2024-01-02")).singleElement()
                .satisfies(o -> assertThat(o.direction()).isEqualTo(OrderDirection.SELL),
                        o -> assertThat(o.quantity()).isEqualTo(1));

        assertThat(output.cycleCount()).isEqualTo(2);
        // 마지막 자산 = 예수금 960 (보유 0) — 이 값이 곧 새 사이클의 배수 기준이다
        assertThat(output.points().getLast().totalAsset()).isEqualByComparingTo("960");
        assertThat(recorder.on("2024-01-03")).singleElement()
                .satisfies(o -> assertThat(o.quantity()).isEqualTo(100));
        assertThat(output.tradeCount()).isEqualTo(2);
        assertThat(output.warnings()).isEmpty();
    }

    @Test
    @DisplayName("가격 캡: cap을 넘는 BUY만 가격이 cap으로 치환되고 수량은 그대로, cap 이하 주문은 원본 그대로다")
    void cap을_넘는_BUY만_가격이_치환되고_수량은_유지된다() {
        RecordingPrivacy recorder = new RecordingPrivacy();
        Map<LocalDate, PrivacyTradeBase> bases = Map.of(LocalDate.parse("2024-01-04"), privacyBase("1000", 0,
                trade("2024-01-04", OrderType.LIMIT, OrderDirection.BUY, 1, "200"),
                trade("2024-01-04", OrderType.LIMIT, OrderDirection.BUY, 1, "50")));

        // 01-04 세션 기준표를 01-03에 계획 — 캡 = 01-03 종가 100 × 1.05 = 105.00 → BUY @200은 105.00으로 치환, BUY @50은 그대로
        // PRIVACY 지정가는 LIMIT_VWAP이라 종가로 판정한다 — 종가 105는 캡 경계라 1주만 체결된다
        BacktestEngine.Output atCap = privacyEngine(recorder).run(List.of(
                flat("2024-01-02", 100), flat("2024-01-03", 100), flat("2024-01-04", 105), flat("2024-01-05", 120)),
                privacyCommand("1000"), SeedMarketInputs.privacy(bases));
        // 종가 106은 캡 위 — 캡이 적용되지 않았다면 지정가 200 주문이 종가 106에 체결된다
        BacktestEngine.Output aboveCap = privacyEngine(new RecordingPrivacy()).run(List.of(
                flat("2024-01-02", 100), flat("2024-01-03", 100), flat("2024-01-04", 106)),
                privacyCommand("1000"), SeedMarketInputs.privacy(bases));

        // 종가 50은 두 지정가 이하 — cap 이하 주문(@50)도 수량·가격 그대로 체결된다
        BacktestEngine.Output bothFilled = privacyEngine(new RecordingPrivacy()).run(List.of(
                flat("2024-01-02", 100), flat("2024-01-03", 100), flat("2024-01-04", 50), flat("2024-01-05", 60)),
                privacyCommand("1000"), SeedMarketInputs.privacy(bases));

        // 캡 보정 전 원본 — 배수 1.00이라 수량은 둘 다 1주, 가격은 기준표 그대로(BUY는 고가 우선 정렬)
        assertThat(recorder.on("2024-01-03")).satisfiesExactly(
                o -> assertThat(o.price()).isEqualByComparingTo("200"),
                o -> assertThat(o.price()).isEqualByComparingTo("50"));
        assertThat(recorder.on("2024-01-03")).allSatisfy(o -> assertThat(o.quantity()).isEqualTo(1));

        // 1주 @105 체결 → 895 + 120 = 1015 (수량이 바뀌면 어긋난다)
        assertThat(atCap.tradeCount()).isEqualTo(1);
        assertThat(atCap.points().getLast().totalAsset()).isEqualByComparingTo("1015.00");
        assertThat(aboveCap.tradeCount()).isZero();
        // 2주 @50 체결 → 900 + 120 = 1020
        assertThat(bothFilled.tradeCount()).isEqualTo(2);
        assertThat(bothFilled.points().getLast().totalAsset()).isEqualByComparingTo("1020.00");
    }

    @Test
    @DisplayName("결측 구간 경고는 결측 일수가 아니라 구간 수에 비례한다")
    void 결측_구간_경고는_구간당_1건으로_요약된다() {
        // 결측 20일 → 기준표 1일 → 결측 20일. 일당 1건이면 40건이지만 구간 요약이면 2건이다
        List<DailyCandle> candles = new ArrayList<>();
        LocalDate start = LocalDate.parse("2024-01-01");
        for (int i = 0; i < 41; i++) candles.add(flat(start.plusDays(i).toString(), 100));

        // 유일한 기준표 날의 주문은 LOC BUY @1 — 종가 100에서는 체결되지 않아 잔고에 영향을 주지 않는다
        BacktestEngine.Output output = privacyEngine(new RecordingPrivacy()).run(candles, privacyCommand("1000"),
                SeedMarketInputs.privacy(Map.of(LocalDate.parse("2024-01-21"), privacyBase("1000", 0,
                        trade("2024-01-21", OrderType.LOC, OrderDirection.BUY, 1, "1")))));

        // 결측은 세션 날짜 기준 — 첫 캔들(01-01) 세션은 계획일이 없어 집계 대상이 아니다
        assertThat(output.warnings()).containsExactly(
                "2024-01-02 ~ 2024-01-20(총 19일): 기준 매매표가 없어 매매하지 않았습니다.",   // 구간이 끝나는 기준표 수신일에 flush
                "2024-01-22 ~ 2024-02-10(총 20일): 기준 매매표가 없어 매매하지 않았습니다.");  // 마지막까지 이어진 구간은 루프 종료 후 flush
        assertThat(output.tradeCount()).isZero();
    }

    @Test
    @DisplayName("매수 예산 거절: 줄여도 1주를 못 사는 날은 BUY 전부 거절되고, 연속 3일 거절은 구간당 1건으로 요약된다")
    void 매수_합계가_예수금을_넘으면_그날_매수를_모두_거절한다() {
        // 배수 1.00 고정, 기준표 목표 보유를 크게 잡아(250→400→550) 보유 보정(diff) 매수가 매일 시드를 넘기게 만든다. 시드 50은 1주 @100도 못 산다
        // 마지막 세션(01-05)까지 기준표를 채워 "결측 구간" 경고가 섞이지 않게 한다
        BacktestEngine.Output output = privacyEngine(new RecordingPrivacy()).run(List.of(
                flat("2024-01-02", 100),
                flat("2024-01-03", 100),
                flat("2024-01-04", 100),
                flat("2024-01-05", 100)
        ), privacyCommand("50"), SeedMarketInputs.privacy(Map.of(
                LocalDate.parse("2024-01-03"), privacyBase("50", 250,
                        trade("2024-01-03", OrderType.LOC, OrderDirection.BUY, 1, "100")),
                LocalDate.parse("2024-01-04"), privacyBase("50", 400,
                        trade("2024-01-04", OrderType.LOC, OrderDirection.BUY, 1, "100")),
                LocalDate.parse("2024-01-05"), privacyBase("50", 550,
                        trade("2024-01-05", OrderType.LOC, OrderDirection.BUY, 1, "100")))));

        // 01-03·01-04·01-05 세션 매수(251주·401주·551주 @100)가 모두 예수금 50을 넘고 1주로도 줄일 수 없어 거절 — 운영 배치 예산 배정과 동일
        assertThat(output.warnings()).containsExactly(
                "2024-01-03 ~ 2024-01-05(총 3일): 매수 주문 합계가 예수금을 넘어 그날 매수 주문을 모두 거절했습니다.");
        assertThat(output.tradeCount()).isZero();
        // 없는 돈으로 산 체결이 없으니 자산은 시드 그대로다
        assertThat(output.points()).extracting(BacktestPoint::totalAsset)
                .allSatisfy(asset -> assertThat(asset).isEqualByComparingTo("50"));
    }

    // --- 사이클 재시작 정책 (PRIVACY 청산 시나리오 공용) ---

    // 정책 → 백테스트 요청 입력(두 값 모두 지정, null이면 미입력 = 자동 시작·재투자 100%)
    private static CycleRestartInput input(CycleRestartPolicy policy) {
        return policy == null ? null : new CycleRestartInput(policy.autoStart(), policy.reinvestPercent());
    }

    // 01-02 1주 @100 매수 체결 → 01-03 잔량 매도가 종가 closeOnExit에 체결돼 청산 → 01-03 계획에서 사이클 종료 판정
    // 01-04 기준표는 currentCycleStart=50 → 배수 = 우리 자산 ÷ FIDA 자산(50, 보유 0), 매수 @40은 01-04 종가 70이라 체결되지 않는다
    private static BacktestEngine.Output runPrivacyExit(RecordingPrivacy recorder, CycleRestartPolicy cycleRestart,
                                                        double closeOnExit) {
        return runPrivacyExit(recorder, cycleRestart, closeOnExit, "40", 70, false);
    }

    // observeNextDay: 01-05 캔들을 덧붙여 01-04 체결 직후 계획 시점 잔고를 recorder로 관찰한다(01-05 기준표 결측 경고가 추가된다)
    private static BacktestEngine.Output runPrivacyExit(RecordingPrivacy recorder, CycleRestartPolicy cycleRestart,
                                                        double closeOnExit, String nextBuyPrice, double nextClose,
                                                        boolean observeNextDay) {
        return runPrivacyExit(recorder, cycleRestart, closeOnExit, nextBuyPrice, nextClose, observeNextDay, "1000");
    }

    // seed: 시작 예수금 — 첫 사이클 기준표 currentCycleStart도 seed라 배수 1.00(1주 매수)
    private static BacktestEngine.Output runPrivacyExit(RecordingPrivacy recorder, CycleRestartPolicy cycleRestart,
                                                        double closeOnExit, String nextBuyPrice, double nextClose,
                                                        boolean observeNextDay, String seed) {
        List<DailyCandle> candles = new ArrayList<>(List.of(
                flat("2024-01-01", 100),
                flat("2024-01-02", 100),
                flat("2024-01-03", closeOnExit),
                flat("2024-01-04", nextClose)));
        if (observeNextDay) candles.add(flat("2024-01-05", nextClose));
        BacktestCommand command = new BacktestCommand(StrategyType.PRIVACY, StrategyTicker.SOXL,
                LocalDate.parse("2024-01-01"), LocalDate.parse("2024-12-31"), new BigDecimal(seed),
                null, null, null, 0, null, null, null, null, input(cycleRestart));
        return privacyEngine(recorder).run(candles, command, SeedMarketInputs.privacy(Map.of(
                LocalDate.parse("2024-01-02"), privacyBase(seed, 0,
                        trade("2024-01-02", OrderType.LOC, OrderDirection.BUY, 1, "100")),
                LocalDate.parse("2024-01-03"), privacyBase(seed, 0,
                        trade("2024-01-03", OrderType.LOC, OrderDirection.SELL, null, "50")),
                LocalDate.parse("2024-01-04"), privacyBase("50", 0,
                        trade("2024-01-04", OrderType.LOC, OrderDirection.BUY, 1, nextBuyPrice)))));
    }

    @Test
    @DisplayName("사이클 시드 NONE: 청산되면 새 사이클 없이 매매를 중단한다")
    void 자동_시작_끔이면_청산_후_매매를_중단한다() {
        RecordingPrivacy recorder = new RecordingPrivacy();
        BacktestEngine.Output output = runPrivacyExit(recorder, CycleRestartPolicy.STOP, 150);

        assertThat(recorder.byDate).doesNotContainKey(LocalDate.parse("2024-01-03"));
        assertThat(output.cycleCount()).isEqualTo(1);
        assertThat(output.warnings()).containsExactly("2024-01-03: 사이클이 종료되어 이후 매매를 중단했습니다(사이클 종료 후 재시작 안 함).");
        // 예수금 900 + 매도대금 150 = 1,050이 그대로 남는다
        assertThat(output.points().getLast().totalAsset()).isEqualByComparingTo("1050");
    }

    @Test
    @DisplayName("재투자 0%: 시작 금액으로 재시작하고 초과분은 유휴 현금으로 평가금에만 남는다")
    void 재투자_0퍼센트면_시작_금액으로_재시작한다() {
        RecordingPrivacy recorder = new RecordingPrivacy();
        BacktestEngine.Output output = runPrivacyExit(recorder, TradingFixtures.REINVEST_NONE, 150);

        // 청산 후 예수금 1,050 중 시작 금액 1,000만 전략 잔고 → 배수 1000/50 = 20 → 20주 (재투자 100%였다면 1050/50 = 21주)
        assertThat(recorder.on("2024-01-03")).singleElement()
                .satisfies(o -> assertThat(o.quantity()).isEqualTo(20));
        assertThat(output.cycleCount()).isEqualTo(2);
        assertThat(output.warnings()).isEmpty();
        // 전략 잔고 1,000 + 유휴 현금 50
        assertThat(output.points().getLast().totalAsset()).isEqualByComparingTo("1050");
    }

    @Test
    @DisplayName("재투자 50%: 수익의 절반만 새 사이클에 넣고 나머지는 유휴 현금으로 평가금에만 남는다")
    void 재투자_50이면_수익_절반만_재투자한다() {
        RecordingPrivacy recorder = new RecordingPrivacy();
        // 1주 @100 매수 → @300 청산: 예수금 1,200(수익 200) → 새 시드 1,000 + 100 = 1,100
        BacktestEngine.Output output = runPrivacyExit(recorder, new CycleRestartPolicy(true, 50), 300);

        // 배수 1100/50 = 22 → 22주 (100%였다면 1200/50 = 24주, 0%면 20주)
        assertThat(recorder.on("2024-01-03")).singleElement()
                .satisfies(o -> assertThat(o.quantity()).isEqualTo(22));
        assertThat(output.cycleCount()).isEqualTo(2);
        // 전략 잔고 1,100 + 유휴 현금 100
        assertThat(output.points().getLast().totalAsset()).isEqualByComparingTo("1200");
    }

    @Test
    @DisplayName("재투자 100%: 청산 시점 예수금 전액으로 재시작한다")
    void 재투자_100퍼센트면_전액으로_재시작한다() {
        RecordingPrivacy recorder = new RecordingPrivacy();
        runPrivacyExit(recorder, null, 150); // null = 기본 재투자 100%

        assertThat(recorder.on("2024-01-03")).singleElement()
                .satisfies(o -> assertThat(o.quantity()).isEqualTo(21));
    }

    @Test
    @DisplayName("재투자 0%: 손실로 예수금이 시작 금액보다 적으면 운영처럼 남은 예수금으로 새 사이클을 시작한다")
    void 재투자_0퍼센트인데_예수금이_시작_금액보다_적으면_남은_돈으로_재시작한다() {
        RecordingPrivacy recorder = new RecordingPrivacy();
        BacktestEngine.Output output = runPrivacyExit(recorder, TradingFixtures.REINVEST_NONE, 60);

        // 청산 후 예수금 900 + 60 = 960 → 시드 min(1,000, 960) = 960 → 배수 960/50 = 19.20 → 19주 (운영 CycleRotationService)
        assertThat(recorder.on("2024-01-03")).singleElement()
                .satisfies(o -> assertThat(o.quantity()).isEqualTo(19));
        assertThat(output.cycleCount()).isEqualTo(2);
        assertThat(output.warnings()).isEmpty();
    }

    @Test
    @DisplayName("재투자 0%: 시작 금액을 넘는 유휴 현금은 매수 예산에 쓰지 않는다(운영 원장 상한)")
    void 재투자_0퍼센트_유휴_현금은_매수_예산에_쓰지_않는다() {
        RecordingPrivacy recorder = new RecordingPrivacy();
        // 재시작 후 전략 원장 1,000 + 유휴 50, 20주 @51 = 1,020 > 원장 1,000 → 원장 안의 19주(969)로 줄여 접수(유휴 현금을 썼다면 20주)
        BacktestEngine.Output output = runPrivacyExit(recorder, TradingFixtures.REINVEST_NONE, 150, "51", 51, true);

        assertThat(recorder.balances.get(LocalDate.parse("2024-01-04")).deposit()).isEqualByComparingTo("31");
        assertThat(output.warnings()).noneMatch(w -> w.contains("모두 거절"));
        // 총자산 = 전략 원장 31 + 19주 @51 + 유휴 50
        assertThat(output.points().getLast().totalAsset()).isEqualByComparingTo("1050");
    }

    @Test
    @DisplayName("재투자 0%: 새 시드가 1주 가격 미만이면 운영처럼 새 사이클 없이 매매를 중단한다")
    void 재투자_0퍼센트_시드가_1주_가격_미만이면_중단한다() {
        RecordingPrivacy recorder = new RecordingPrivacy();
        // 시드 100으로 1주 @100 매수 → 150에 청산(원장 150) → 시드 min(100, 150) = 100 < 1주 150
        BacktestEngine.Output output = runPrivacyExit(recorder, TradingFixtures.REINVEST_NONE, 150, "40", 70, false, "100");

        assertThat(recorder.byDate).doesNotContainKey(LocalDate.parse("2024-01-03"));
        assertThat(output.cycleCount()).isEqualTo(1);
        assertThat(output.warnings()).containsExactly(
                "2024-01-03: 새 사이클 시작 금액($100.00)이 1주 가격($150.00)보다 적어 새 사이클을 시작하지 못하고 매매를 중단했습니다.");
    }

    @Test
    @DisplayName("매수 예산 초과: 전략 축소안(fitBuysToBudget)이 예산 안에 들면 거절 대신 축소안을 접수한다(운영 StrategyLedgerBudget.fit)")
    void 매수_예산_초과면_전략_축소안을_먼저_쓴다() {
        // 축소안 = 첫 BUY를 예산으로 살 수 있는 수량까지 줄인다 — 엔진이 축소 훅을 호출하는지만 본다
        PrivacyCycleOrderStrategy trimming = new PrivacyCycleOrderStrategy(new PrivacyStrategy()) {
            @Override
            public List<PlannedOrder> fitBuysToBudget(List<PlannedOrder> buyOrders, BigDecimal budget) {
                PlannedOrder first = buyOrders.getFirst();
                return List.of(first.withQuantity(budget.divide(first.price(), 0, java.math.RoundingMode.DOWN).intValue()));
            }
        };
        // 기준 목표 보유 250 → 보정 매수 251주 @100 = 25,100 > 예수금 1,000 → 축소안 10주
        BacktestEngine.Output output = new BacktestEngine(new CycleOrderStrategies(List.of(trimming))).run(List.of(
                flat("2024-01-02", 100),
                flat("2024-01-03", 100)
        ), privacyCommand("1000"), SeedMarketInputs.privacy(Map.of(LocalDate.parse("2024-01-03"), privacyBase("1000", 250,
                trade("2024-01-03", OrderType.LOC, OrderDirection.BUY, 1, "100")))));

        assertThat(output.warnings()).noneMatch(w -> w.contains("매수 주문 합계"));
        assertThat(output.tradeCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("사이클 시드 NONE(INFINITE): 청산되면 리버스모드 리셋·재시작 없이 매매를 중단한다")
    void INFINITE_자동_시작_끔이면_청산_후_매매를_중단한다() {
        RecordingInfinite recorder = new RecordingInfinite();
        BacktestEngine infiniteEngine = new BacktestEngine(new CycleOrderStrategies(List.of(recorder)));
        BacktestCommand command = new BacktestCommand(StrategyType.INFINITE, StrategyTicker.TQQQ,
                LocalDate.parse("2024-01-01"), LocalDate.parse("2024-12-31"), new BigDecimal("1000"),
                2, null, null, 0, null, null, null, null, input(CycleRestartPolicy.STOP));

        // 청산되면_새_사이클이_리버스모드_해제_상태로_시작된다와 같은 경로 — 01-04에 10주 전량 체결로 청산
        BacktestEngine.Output output = infiniteEngine.run(List.of(
                flat("2024-01-01", 100), flat("2024-01-02", 100), flat("2024-01-03", 99),
                flat("2024-01-04", 95), flat("2024-01-05", 90)
        ), command, SeedMarketInputs.NONE);

        assertThat(recorder.byDate).containsKey(LocalDate.parse("2024-01-03"))
                .doesNotContainKeys(LocalDate.parse("2024-01-04"), LocalDate.parse("2024-01-05"));
        assertThat(output.cycleCount()).isEqualTo(1);
        assertThat(output.warnings()).containsExactly("2024-01-04: 사이클이 종료되어 이후 매매를 중단했습니다(사이클 종료 후 재시작 안 함).");
        // 예수금 5 + 매도대금 950이 그대로 남는다
        assertThat(output.points().getLast().totalAsset()).isEqualByComparingTo("955");
    }

    @Test
    @DisplayName("리버스모드 별지점은 최근 종가 평균을 USD 센트로 HALF_UP 반올림한다")
    void 리버스_별지점은_센트로_반올림된다() {
        RecordingInfinite recorder = new RecordingInfinite();
        BacktestEngine infiniteEngine = new BacktestEngine(new CycleOrderStrategies(List.of(recorder)));

        // 종가(64·60.01) 평균 = 62.005 → 62.01
        infiniteEngine.run(List.of(
                flat("2024-01-01", 64), flat("2024-01-02", 60.01)
        ), infiniteCommandWithPosition("2024-01-01", "105", 4, 11, "76.7172"), SeedMarketInputs.NONE);

        assertThat(recorder.on("2024-01-02").inputs().starPointPrice()).isEqualTo(new BigDecimal("62.01"));
    }

    @Test
    @DisplayName("VR 사이클 매수 상한(poolLimit)은 시작 예수금×poolLimitRate를 USD 센트로 반올림한다")
    void VR_poolLimit은_센트로_반올림된다() {
        List<BigDecimal> poolLimits = new java.util.ArrayList<>();
        VrCycleOrderStrategy capturing = new VrCycleOrderStrategy(new VrStrategy()) {
            @Override
            public Optional<OrderPlan> plan(PlanCommon ctx, VrInput in) {
                poolLimits.add(in.poolLimit());
                return super.plan(ctx, in);
            }
        };
        BacktestEngine vrEngine = new BacktestEngine(new CycleOrderStrategies(List.of(capturing)));

        // seed 1000.55 × 거치식 poolLimitRate 0.75 = 750.4125 → 750.41
        vrEngine.run(List.of(candle("2024-01-02", 800, 910, 790, 900)), vrCommand("1000.55", "1000", 4, 0), SeedMarketInputs.NONE);

        assertThat(poolLimits).isNotEmpty();
        assertThat(poolLimits.getFirst()).isEqualTo(new BigDecimal("750.41"));
    }
}
