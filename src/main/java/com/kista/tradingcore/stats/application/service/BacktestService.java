package com.kista.tradingcore.stats.application.service;

import com.kista.tradingcore.stats.domain.backtest.BacktestEngine;
import com.kista.tradingcore.stats.domain.backtest.BacktestCommand;
import com.kista.tradingcore.stats.domain.backtest.BacktestResult;
import com.kista.tradingcore.stats.domain.backtest.BacktestSummary;
import com.kista.tradingcore.stats.domain.backtest.SeedMarketInputs;
import com.kista.tradingcore.stats.domain.model.DailyCandle;
import com.kista.tradingcore.privacy.domain.model.PrivacyDates;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.matching.domain.model.BootstrapPosition;
import com.kista.tradingcore.trading.application.port.output.StrategyCreationPolicyPort;
import com.kista.tradingcore.trading.domain.creation.VrRampValidator;
import com.kista.tradingcore.trading.domain.model.RecurringMode;
import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.BrokerCandle;
import com.kista.tradingcore.broker.domain.model.DailyCandleQuery;
import com.kista.shared.platform.time.DailyBarSettlement;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.privacy.application.service.PrivacyTradeValidationService;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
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
    private static final String VR_CASH_FLOW_WARNING =
            "적립식/인출식 설정 시 누적 수익률·연평균 수익률·최대 낙폭은 적립·인출 금액을 뺀 시간가중수익률이라 "
                    + "최종 자산을 원금과 비교한 비율과 다를 수 있습니다.";

    private final MarketDataClient marketData;            // 과거 일봉 조달 (공용 시세)
    private final Clock clock;                             // 미확정 당일 봉을 빼는 to 클램프 기준
    private final PrivacyTradePort privacyTradePort;       // PRIVACY 기준 매매표 조회
    private final PrivacyTradeValidationService privacyTradeValidation; // 운영 장전 점검과 같은 기준표 규칙
    private final CycleOrderStrategies cycleOrderStrategies; // 전략 capability 라우터 (엔진에 그대로 위임)
    private final StrategyCreationPolicyPort strategyCreationPolicyPort; // VR bandWidth/intervalWeeks 허용값 — 운영 등록과 동일 정책

    public BacktestResult run(BacktestCommand command) {
        validate(command);

        // to는 확정 봉이 있는 마지막 뉴욕 날짜까지로 클램프 — 진행 중인 당일 봉 배제
        LocalDate to = DailyBarSettlement.clampToSettled(command.to(), clock.instant());
        List<DailyCandle> candles = fetchCandles(command, to); // 비어 있으면 IllegalArgumentException
        // VR 인출식 최소자산은 시작 시점 시장가가 필요해 캔들 조달 뒤에 검증한다
        if (command.type() == StrategyType.VR) validateVrWithdrawal(command, candles.getFirst().close());
        List<String> warnings = new ArrayList<>();

        // 엔진 외부 입력을 미리 조달한다 — 도메인 엔진은 DB·시세 I/O를 할 수 없다
        SeedMarketInputs inputs = SeedMarketInputs.NONE;
        if (command.type().capability().requiresPrivacyBase()) { // PRIVACY: 날짜별 기준 매매표
            Map<LocalDate, PrivacyTradeBase> privacyBases = loadPrivacyBases(candles, warnings);
            addRangeClampWarning(candles, privacyBases, warnings);
            inputs = SeedMarketInputs.privacy(privacyBases);
        } else if (command.type() == StrategyType.INFINITE) {    // INFINITE: 별지점 창을 채울 시작 전 종가
            inputs = SeedMarketInputs.closesBeforeStart(closesBeforeStart(command, candles.getFirst().date()));
        }

        BacktestEngine engine = new BacktestEngine(cycleOrderStrategies); // 무상태 순수 클래스 — Spring 빈 아님
        BacktestEngine.Output output = engine.run(candles, command, inputs);

        warnings.addAll(0, output.warnings()); // 엔진 경고를 앞, 항상 붙는 안내를 뒤로
        // 종료일 클램프 안내는 엔진 경고보다 앞, 맨 첫 줄(DcaBacktestService와 같은 자리)
        if (to.isBefore(command.to())) warnings.addFirst(BacktestSummaries.endDateClampWarning(command.to(), candles.getLast().date()));
        warnings.add(FILL_MODEL_WARNING);
        warnings.add(ORDER_TIMING_WARNING);
        warnings.add(BacktestSummaries.COST_WARNING);
        if (command.type() == StrategyType.VR && command.vrRecurringAmount() != 0) warnings.add(VR_CASH_FLOW_WARNING);

        BacktestSummary summary = BacktestSummaries.summarize(output);
        return new BacktestResult(output.points(), summary, output.cycleStartDates(), List.copyOf(warnings));
    }

    // --- 검증 (전부 IllegalArgumentException → ProblemDetailExceptionHandler 400) ---

    private void validate(BacktestCommand command) {
        // DCA는 규칙 목록이 필요해 전용 요청(POST /api/backtest/dca)으로만 받는다 — 과거 일봉(외부 API)을 조회하기 전에 거절
        if (command.type() == StrategyType.DCA) {
            throw new IllegalArgumentException("DCA 백테스트는 전용 요청으로 실행해야 합니다.");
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
        // 적립/거치/인출 방향도 운영 VrKind 생성 해석과 같은 정책 — 고정 정책이면 allowedValues=[HOLD]라 같은 비교로 막힌다
        RecurringMode mode = RecurringMode.ofAmount(command.vrRecurringAmount());
        if (!settings.recurringMode().allowedValues().contains(mode)) {
            throw new IllegalArgumentException("지원하지 않는 입출금 방식입니다.");
        }
        List<Integer> intervals = settings.intervalWeeks().allowedValues();
        if (!intervals.contains(command.vrIntervalWeeks())) {
            throw new IllegalArgumentException("리밸런싱 주기는 " + intervals + " 중 하나여야 합니다.");
        }
    }

    // --- 캔들 조달 ---

    private List<DailyCandle> fetchCandles(BacktestCommand command, LocalDate to) {
        // 분할만 수정(배당 수정은 FIDA 기준표·평단가 입력의 원가격과 어긋난다)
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

    // 첫 캔들 이전 확정 종가 STAR_POINT_WINDOW개(분할 수정, 오름차순) — 운영 별지점이 보는 직전 5거래일과 같은 창
    private List<BigDecimal> closesBeforeStart(BacktestCommand command, LocalDate firstSession) {
        return marketData.dailyCandles(command.ticker().name(),
                        DailyCandleQuery.lastBefore(firstSession, SeedMarketInputs.CLOSES_BEFORE_START, DailyCandleQuery.Adjustment.SPLIT))
                .stream().map(BrokerCandle::close).toList();
    }

    // --- PRIVACY 기준 매매표 조달 ---

    private Map<LocalDate, PrivacyTradeBase> loadPrivacyBases(List<DailyCandle> candles, List<String> warnings) {
        // 첫 캔들 세션은 엔진이 계획할 전날이 없어 쓰이지 않는다 — 두 번째 캔들부터
        if (candles.size() < 2) return Map.of();
        // 캔들 날짜는 US 세션일이고 포트 키는 KST 거래일이다 — 세션 D에 적용되는 기준표는
        // 발행일이 D인 표(= KST 거래일 D+1)이므로 발행일→거래일 헬퍼로 기준을 맞춰 한 번에 조회한다
        Map<LocalDate, PrivacyTradeBase> byTradeDate = privacyTradePort.findTradesBetween(
                PrivacyDates.tradeDateOf(candles.get(1).date()), PrivacyDates.tradeDateOf(candles.getLast().date()));
        Map<LocalDate, PrivacyTradeBase> bases = new HashMap<>();
        int blockedDays = 0; // 운영이라면 장전 점검에 걸려 신규 주문을 만들지 않았을 날
        for (DailyCandle candle : candles.subList(1, candles.size())) {
            PrivacyTradeBase base = byTradeDate.get(PrivacyDates.tradeDateOf(candle.date()));
            if (base == null || base.trades().isEmpty()) continue; // 주문 없는 표는 무의미
            if (privacyTradeValidation.inspect(base).hasIssues()) {
                blockedDays++; // 운영 PrivacyBaseGuard와 같이 경고 사유도 막는다
                continue;
            }
            bases.put(candle.date(), base); // 맵 키는 엔진이 읽는 캔들 날짜 그대로
        }
        if (blockedDays > 0) {
            warnings.add("기준 매매표 점검에 걸린 " + blockedDays + "일은 실제 매매처럼 주문하지 않았습니다.");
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
}
