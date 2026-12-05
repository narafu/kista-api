package com.kista.tradingcore.stats.application.service;

import com.kista.tradingcore.stats.domain.backtest.BacktestEngine;
import com.kista.tradingcore.stats.domain.backtest.BacktestCommand;
import com.kista.tradingcore.stats.domain.backtest.BacktestPoint;
import com.kista.tradingcore.stats.domain.backtest.BacktestResult;
import com.kista.tradingcore.stats.domain.backtest.BacktestSummary;
import com.kista.tradingcore.stats.domain.model.DailyCandle;
import com.kista.tradingcore.privacy.domain.model.PrivacyDates;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.stats.domain.model.ReturnMetrics;
import com.kista.tradingcore.matching.domain.model.BootstrapPosition;
import com.kista.tradingcore.trading.application.port.output.StrategyCreationPolicyPort;
import com.kista.tradingcore.trading.domain.creation.VrRampValidator;
import com.kista.tradingcore.trading.domain.creation.StrategyCreationResolver;
import com.kista.tradingcore.trading.domain.model.RecurringMode;
import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.DailyCandleQuery;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.MathContext;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import com.kista.shared.kernel.StrategyType;

// 과거 일봉 기반 전략 시뮬레이션 — 계좌·소유권과 무관(로그인만 필요)
@Service
@RequiredArgsConstructor
public class BacktestService {

    private static final String FILL_MODEL_WARNING =
            "체결은 일봉 시가·고가·저가·종가로 판정합니다. 지정가 주문은 장중 가격이 지정가에 닿으면 전량 체결된 것으로 보고"
                    + "(시가가 더 유리하게 열리면 시가로 체결), LOC·MOC 주문은 종가로 체결합니다. "
                    + "부분 체결과 호가 대기열은 반영하지 않아 실제보다 낙관적일 수 있습니다.";
    private static final String ORDER_TIMING_WARNING =
            "일봉 단위 시뮬레이션이라 장 시작/장 마감 접수 시점 구분은 반영되지 않습니다.";
    private static final String COST_WARNING =
            "수수료·세금·환전 비용과 배당금은 반영하지 않아 실제 수익보다 높거나 낮게 보일 수 있습니다.";
    private static final int MIN_CAGR_DAYS = 365; // 이보다 짧은 구간은 연환산하면 과대·과소 표시되므로 CAGR을 내지 않는다
    private static final String VR_CASH_FLOW_WARNING =
            "적립식/인출식 설정 시 누적 수익률·연평균 수익률·최대 낙폭은 적립·인출 금액을 뺀 시간가중수익률이라 "
                    + "최종 자산을 원금과 비교한 비율과 다를 수 있습니다.";

    private final MarketDataClient marketData;            // 과거 일봉 조달 (공용 시세)
    private final Clock clock;                             // 미정산 당일 봉을 빼는 to 클램프 기준
    private final PrivacyTradePort privacyTradePort;       // PRIVACY 기준 매매표 조회
    private final CycleOrderStrategies cycleOrderStrategies; // 전략 capability 라우터 (엔진에 그대로 위임)
    private final StrategyCreationPolicyPort strategyCreationPolicyPort; // VR bandWidth/intervalWeeks 허용값 — 운영 등록과 동일 정책

    public BacktestResult run(BacktestCommand command) {
        validate(command);

        List<DailyCandle> candles = fetchCandles(command); // 비어 있으면 fetchCandles가 IllegalArgumentException
        // VR 인출식 최소자산은 시작 시점 시장가가 필요해 캔들 조달 뒤에 검증한다
        if (command.type() == StrategyType.VR) validateVrWithdrawal(command, candles.getFirst().close());
        List<String> warnings = new ArrayList<>();

        // PRIVACY만 날짜별 기준 매매표를 미리 조달한다 — 도메인 엔진은 DB I/O를 할 수 없다
        Map<LocalDate, PrivacyTradeBase> privacyBases = Map.of();
        if (command.type().capability().requiresPrivacyBase()) {
            privacyBases = loadPrivacyBases(candles);
            addRangeClampWarning(candles, privacyBases, warnings);
        }

        BacktestEngine engine = new BacktestEngine(cycleOrderStrategies); // 무상태 순수 클래스 — Spring 빈 아님
        BacktestEngine.Output output = command.type().capability().requiresPrivacyBase()
                ? engine.run(candles, command, privacyBases)
                : engine.run(candles, command);

        warnings.addAll(0, output.warnings()); // 엔진 경고를 앞, 항상 붙는 안내를 뒤로
        warnings.add(FILL_MODEL_WARNING);
        warnings.add(ORDER_TIMING_WARNING);
        warnings.add(COST_WARNING);
        if (command.type() == StrategyType.VR && command.vrRecurringAmount() != 0) warnings.add(VR_CASH_FLOW_WARNING);

        return new BacktestResult(output.points(), summarize(output), output.cycleStartDates(), List.copyOf(warnings));
    }

    // --- 검증 (전부 IllegalArgumentException → ProblemDetailExceptionHandler 400) ---

    private void validate(BacktestCommand command) {
        // DCA는 엔진이 지원하지 않는다 — 과거 일봉(외부 API)을 조회하기 전에 거절
        if (command.type() == StrategyType.DCA) {
            throw new IllegalArgumentException("이 전략은 백테스트를 지원하지 않습니다.");
        }
        if (!command.type().availableTickers().contains(command.ticker())) {
            throw new IllegalArgumentException(
                    "이 전략이 지원하지 않는 종목입니다.");
        }
        if (command.seed() != null && command.seed().signum() < 0) {
            throw new IllegalArgumentException("예수금은 0 이상이어야 합니다.");
        }
        int initialHoldings = BootstrapPosition.validate(command.initialHoldings() == null ? null : BigDecimal.valueOf(command.initialHoldings()),
                command.initialAvgPrice()).intValueExact(); // 정수 보유
        boolean hasSeed = command.seed() != null && command.seed().signum() > 0;
        if (!hasSeed && initialHoldings <= 0) {
            throw new IllegalArgumentException("예수금 또는 기존 보유(수량·평균단가) 중 하나는 있어야 합니다.");
        }
        if (command.from().isAfter(command.to())) {
            throw new IllegalArgumentException("시작일이 종료일보다 늦을 수 없습니다.");
        }
        if (command.type() == StrategyType.INFINITE && command.divisionCount() != null) {
            List<Integer> allowed = cycleOrderStrategies.of(StrategyType.INFINITE).availableDivisionCounts();
            if (!allowed.contains(command.divisionCount())) {
                throw new IllegalArgumentException("분할 수는 " + allowed + " 중 하나여야 합니다.");
            }
        }
        if (command.type() == StrategyType.VR) validateVr(command);
    }

    // 운영 VrRegistration.resolve()와 동일 규칙 — 허용값·램프 (인출식 최소자산은 validateVrWithdrawal)
    private void validateVr(BacktestCommand command) {
        if (command.vrBandWidth() == null || command.vrBandWidth().signum() <= 0) {
            throw new IllegalArgumentException("VR 전략의 밴드 폭은 0보다 커야 합니다.");
        }
        VrRampValidator.requireIntervalWeeks(command.vrIntervalWeeks());
        if (command.vrInitialValue() != null && command.vrInitialValue().signum() < 0) {
            throw new IllegalArgumentException("VR 백테스트의 초기 V값은 0 이상이어야 합니다.");
        }
        validateVrAllowedValues(command);
        command.vrRamp().validate(command.vrIntervalWeeks(), command.vrBandWidth());
    }

    // 인출식 최소자산·거치식 게이트 — 운영과 동일하게 gate는 V값(직접 입력 우선) 기준, 필요자산 비교는 시장가 평가금 기준
    private void validateVrWithdrawal(BacktestCommand command, BigDecimal day0Close) {
        BigDecimal seed = command.seedOrZero();
        BigDecimal stockValue = BacktestEngine.initialStockValue(command, day0Close);
        BigDecimal vrValue = BacktestEngine.initialVrValue(command, day0Close);
        VrRampValidator.validateWithdrawalSufficiency(command.vrRecurringAmount(), command.vrIntervalWeeks(),
                vrValue.add(seed), stockValue.add(seed));
    }

    // bandWidth/intervalWeeks/입출금 방향이 런타임 생성 정책 허용값 안인지 — enabled 여부는 백테스트에선 보지 않는다
    // StrategyFieldSettings.resolve()는 영어 메시지라 쓰지 않고 같은 비교(BigDecimal은 compareTo)를 한국어 문구로 직접 수행한다
    private void validateVrAllowedValues(BacktestCommand command) {
        StrategyCreationSettings settings = strategyCreationPolicyPort.find(StrategyType.VR)
                .orElseThrow(() -> new IllegalArgumentException("VR 전략 생성 정책이 없어 백테스트를 실행할 수 없습니다."));
        List<BigDecimal> bandWidths = settings.bandWidth().allowedValues();
        if (bandWidths.stream().noneMatch(v -> v.compareTo(command.vrBandWidth()) == 0)) {
            throw new IllegalArgumentException("밴드 폭은 " + bandWidths + " 중 하나여야 합니다.");
        }
        // 적립/거치/인출 방향도 운영 VrCreationResolver와 같은 정책 — 고정 정책이면 allowedValues=[HOLD]라 같은 비교로 막힌다
        RecurringMode mode = StrategyCreationResolver.recurringModeOf(command.vrRecurringAmount());
        if (!settings.recurringMode().allowedValues().contains(mode)) {
            throw new IllegalArgumentException("지원하지 않는 입출금 방식입니다.");
        }
        List<Integer> intervals = settings.intervalWeeks().allowedValues();
        if (!intervals.contains(command.vrIntervalWeeks())) {
            throw new IllegalArgumentException("리밸런싱 주기는 " + intervals + " 중 하나여야 합니다.");
        }
    }

    // --- 캔들 조달 ---

    private List<DailyCandle> fetchCandles(BacktestCommand command) {
        // to는 뉴욕 어제까지로 클램프 — 진행 중인 당일 봉 배제. 분할만 수정(배당 수정은 FIDA 기준표·평단가 입력의 원가격과 어긋난다)
        LocalDate latestAllowed = LocalDate.now(clock.withZone(TimeZones.NY)).minusDays(1);
        LocalDate to = command.to().isAfter(latestAllowed) ? latestAllowed : command.to();
        if (command.from().isAfter(to)) { // 시작일이 조회 가능한 마지막 날보다 늦으면 외부 호출 없이 거절
            throw new IllegalArgumentException("해당 기간의 과거 일봉 데이터가 없습니다.");
        }
        List<DailyCandle> candles = marketData.dailyCandles(command.ticker().name(),
                        DailyCandleQuery.range(command.from(), to, DailyCandleQuery.Adjustment.SPLIT)).stream()
                .map(bar -> new DailyCandle(bar.date(), bar.open(), bar.high(), bar.low(), bar.close()))
                .toList();
        if (candles.isEmpty()) {
            throw new IllegalArgumentException("해당 기간의 과거 일봉 데이터가 없습니다.");
        }
        return candles;
    }

    // --- PRIVACY 기준 매매표 조달 ---

    private Map<LocalDate, PrivacyTradeBase> loadPrivacyBases(List<DailyCandle> candles) {
        Map<LocalDate, PrivacyTradeBase> bases = new HashMap<>();
        // 첫 캔들 세션은 엔진이 계획할 전날이 없어 쓰이지 않는다 — 두 번째 캔들부터 조회
        for (DailyCandle candle : candles.subList(Math.min(1, candles.size()), candles.size())) {
            // 캔들 날짜는 US 세션일이고 findTodayTrade의 파라미터는 KST 거래일이다 — 세션 D에 적용되는 기준표는
            // 발행일이 D인 표(= KST 거래일 D+1)이므로 발행일→거래일 헬퍼로 기준을 맞춰 조회·판별한다
            LocalDate applied = PrivacyDates.tradeDateOf(candle.date());
            privacyTradePort.findTodayTrade(applied)
                    .filter(base -> !base.trades().isEmpty()) // 주문 없는 표는 무의미
                    .ifPresent(base -> bases.put(candle.date(), base)); // 맵 키는 엔진이 읽는 캔들 날짜 그대로
        }
        return bases;
    }

    // 요청 구간이 실제 기준표 데이터보다 이르면 1건만 요약 경고 — 시작일은 조회 결과에서 계산(상수 하드코딩 금지)
    private void addRangeClampWarning(List<DailyCandle> candles, Map<LocalDate, PrivacyTradeBase> bases,
                                      List<String> warnings) {
        if (bases.isEmpty()) return; // 구간 전체 결측은 엔진이 기준 매매표 결측 구간 경고로 이미 요약한다
        LocalDate dataStart = Collections.min(bases.keySet());
        // 매매 가능한 첫 세션 = 두 번째 캔들(첫 캔들 처리 끝에 계획한 주문이 처음 체결되는 세션)
        if (candles.size() < 2) return;
        LocalDate simulationStart = candles.get(1).date();
        if (dataStart.isAfter(simulationStart)) {
            warnings.add("기준 매매표 데이터가 " + dataStart + "부터 존재해 그 이전 구간은 매매하지 않았습니다.");
        }
    }

    // --- 성과 요약 ---

    // 수익률 지표는 적립·인출을 뺀 시간가중수익률(TWR) — 벤치마크 화면(InvestmentIndexCalculator)과 같은 정의
    private BacktestSummary summarize(BacktestEngine.Output output) {
        List<BacktestPoint> points = output.points();
        if (points.isEmpty()) throw new IllegalStateException("백테스트 구간에 시뮬레이션 가능한 거래일이 없습니다.");

        List<BigDecimal> indices = investmentIndices(points);
        BigDecimal lastIndex = indices.getLast(); // 100 기준 지수
        BigDecimal mdd = ReturnMetrics.maxDrawdown(indices);

        long days = ChronoUnit.DAYS.between(points.getFirst().date(), points.getLast().date());
        BigDecimal cagr = days < MIN_CAGR_DAYS ? null : ReturnMetrics.annualizedReturn(lastIndex, 365.0 / days);

        return new BacktestSummary(points.getLast().totalAsset(), points.getLast().principal(),
                ReturnMetrics.cumulativeReturn(lastIndex), cagr, mdd,
                output.tradeCount(), output.cycleCount());
    }

    // 100 기준 투자지수 — 흐름이 없으면 기준 자산(base)이 첫 자산 그대로라 단순 비율(끝 ÷ 첫)과 같다
    // 엔진은 롤오버 날 D 포인트를 기록한 뒤 적립·인출을 반영하므로 흐름(principal 증감)은 D+1 포인트에서 처음 보인다
    // InvestmentIndexCalculator의 장 마감 흐름 규칙대로 D 장 마감 흐름으로 보면 D+1 수익률 = 자산(D+1) ÷ (자산(D) + 흐름)
    private static List<BigDecimal> investmentIndices(List<BacktestPoint> points) {
        List<BigDecimal> indices = new ArrayList<>();
        BigDecimal base = points.getFirst().totalAsset(); // 지수 100에 대응하는 자산 — 흐름마다 같은 비율로 조정
        for (int i = 0; i < points.size(); i++) {
            BacktestPoint point = points.get(i);
            if (i > 0) {
                BigDecimal previousAsset = points.get(i - 1).totalAsset();
                BigDecimal flow = point.principal().subtract(points.get(i - 1).principal());
                BigDecimal postFlowAsset = previousAsset.add(flow);
                // 흐름 직전·직후 자산이 0 이하면 수익률을 정의할 수 없어 기준을 그대로 둔다(계산기의 분모 0 이하 건너뜀과 동일)
                // ponytail: 자산 0 뒤 적립은 지수가 0에서 튄다 — 인출 보류·V′>0 판정상 무보유 전액 인출만 닿는 경로라 미처리, 실사례가 나오면 0 자산 구간 뒤 기준을 재설정
                if (flow.signum() != 0 && previousAsset.signum() > 0 && postFlowAsset.signum() > 0) {
                    // 흐름 직후 자산이 직전 지수를 그대로 잇도록 기준을 같은 비율로 조정한다
                    base = base.multiply(postFlowAsset).divide(previousAsset, MathContext.DECIMAL128);
                }
            }
            indices.add(ReturnMetrics.normalize(point.totalAsset(), base));
        }
        return indices;
    }
}
