package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.application.event.TradingProblemEvent;
import static org.mockito.Mockito.doThrow;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.crypto.AesCryptoService;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.application.port.output.BrokerOrderCorrectionPort;
import com.kista.tradingcore.broker.application.port.output.BrokerPricePort;
import com.kista.tradingcore.broker.application.port.output.ExecutionPort;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.broker.domain.model.BrokerCandle;
import com.kista.tradingcore.broker.domain.model.CancelOutcome;
import com.kista.tradingcore.broker.domain.model.DailyCandleQuery;
import com.kista.tradingcore.broker.domain.model.Execution;
import com.kista.tradingcore.broker.domain.model.OrderInstruction;
import com.kista.tradingcore.broker.domain.model.OrderResult;
import com.kista.tradingcore.broker.domain.model.SplitProbe;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.application.event.TradingReportReadyEvent;
import com.kista.tradingcore.trading.adapter.out.persistence.StockSplitStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.SplitApplication;
import com.kista.tradingcore.trading.domain.model.SplitApplicationStatus;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import com.kista.tradingcore.trading.domain.model.SplitValues;
import com.kista.tradingcore.trading.domain.model.StockSplit;
import com.kista.tradingcore.trading.domain.model.StockSplitSource;
import com.kista.tradingcore.trading.domain.model.StockSplitStatus;
import com.kista.tradingcore.trading.domain.model.TradingBatchJob;
import com.kista.tradingcore.trading.domain.model.TradingBatchPhase;
import com.kista.tradingcore.trading.domain.model.WithdrawCapitalCommand;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.PayloadApplicationEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.notNull;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// 06 T2 리포트 동등성 IT — 옛 정상 경로(executeBatch)의 결과를 골든으로 고정하고 CLOSE_PLACE→CLOSE_REPORT가 같은 결과를 내는지 본다.
// 시나리오마다 시드 1벌로 placeClose(계획·접수) → reportClose(.., true, false)(예약 실행과 같음)를 돌려
// 원장(cycle_position·strategy_cycle)·주문 상태·발행 이벤트를 옛 정상 경로의 명시값과 비교한다.
@Tag("integration")
@SpringBootTest(properties = "spring.data.redis.url=redis://localhost:6379")
@DirtiesContext // 브로커·시세·캘린더 대체 컨텍스트 — 다른 테스트에 재사용되지 않게 폐기
@org.springframework.context.annotation.Import(com.kista.tradingcore.support.MockErrorReportConfig.class) // 관리자 텔레그램 대체
@ActiveProfiles("test")
@org.junit.jupiter.api.parallel.Execution(ExecutionMode.SAME_THREAD) // 실 DB 커밋
// 기동 재개 끄기 — 개장 판정이 세션만 보게 된 뒤(06 T3) "세션 진행 중" stub과 경합하면 개장 배치가 돌아 이벤트 대조를 흐린다
@com.kista.tradingcore.support.MockTradingBatchScheduler
class CloseReportEquivalenceIT {

    private static final BigDecimal PREV_CLOSE = new BigDecimal("20.00"); // 전일 종가
    private static final BigDecimal CURRENT = new BigDecimal("20.40");    // 계좌 현재가(계획·접수)
    private static final BigDecimal CLOSE = new BigDecimal("20.20");      // 확정 종가(리포트·MOC 체결가)
    private static final String DCA_RULE_KEY = "11111111-1111-1111-1111-111111111111"; // DCA 주문 leg(DCA_{ruleKey}) 고정

    @Autowired TradingService tradingService;
    @Autowired TradingBatchRunStore batchRunStore;
    @Autowired JdbcTemplate jdbc;
    @Autowired AesCryptoService crypto;
    @Autowired StrategyStore strategyStore;
    @Autowired StrategyCycleStore strategyCycleStore;
    @Autowired StockSplitStore splitStore;
    @Autowired AccountPort accountPort;
    @Autowired CapitalAdjustmentService capitalAdjustment;
    @Autowired TransactionTemplate transactionTemplate;
    @Autowired Clock clock;
    @Autowired EventCollector collector;

    // BrokerRouter(@Primary, 6개 포트 구현) 하나를 spy — 접수·취소·체결·현재가만 stub하고 나머지는 실제 라우팅
    @MockitoSpyBean(name = "brokerRouter") ExecutionPort broker;
    @MockitoBean MarketDataClient marketData;              // 전일·확정 종가 공용 시세
    @MockitoSpyBean MarketCalendarPort calendar;           // 오늘을 개장일·세션 진행 중으로 — 어댑터가 휴장일 저장 포트도 구현해 mock 대체 불가, spy
    @MockitoBean PrivacyTradePort privacyTradePort;        // PRIVACY 기준 매매표
    @MockitoBean TradingUserProfilePort userProfilePort;   // api.user 사용자 조회 대체
    @MockitoSpyBean TradingOrderExecutor orderExecutor;      // (d) 접수 예외 주입

    private final UUID userId = UUID.randomUUID();
    private final List<UUID> accountIds = new ArrayList<>();
    private final Set<UUID> failingPlacement = ConcurrentHashMap.newKeySet(); // 접수 예외를 던질 전략
    private volatile Function<FillTarget, Integer> fillRule = CloseReportEquivalenceIT::defaultFill;
    private volatile PrivacyTradeBase privacyBase;                            // findTodayTrade 응답
    private final AtomicInteger missingCloseCalls = new AtomicInteger();      // (b) 확정 종가를 비울 남은 조회 수
    private LocalDate today;
    private Instant now;

    @TestConfiguration
    static class EventCollector {
        // 병렬 러너(가상 스레드)에서 발행된 이벤트도 받도록 스레드 무관 동기 리스너로 수집 — @RecordApplicationEvents는 스레드 로컬
        final List<Object> events = new CopyOnWriteArrayList<>();

        @EventListener
        void on(Object event) {
            Object payload = event instanceof PayloadApplicationEvent<?> p ? p.getPayload() : event;
            if (payload.getClass().getName().startsWith("com.kista.")) events.add(payload);
        }
    }

    // 체결 규칙 입력 — 접수된 주문 한 건
    record FillTarget(String externalOrderId, OrderDirection direction, OrderType orderType, BigDecimal price, int quantity) {}

    // 기본 체결: BUY 전량, SELL 절반(내림) — 부분 체결(PARTIALLY_FILLED)과 미체결(CANCELLED)을 함께 만든다
    private static Integer defaultFill(FillTarget t) {
        return t.direction() == OrderDirection.BUY ? t.quantity() : t.quantity() / 2;
    }

    // 한 경로 결과 — ID·타임스탬프 없는 비교용 문자열
    record Outcome(List<String> ledger, List<String> orders, List<String> events, String phase) {}

    @BeforeEach
    void setUp() {
        now = clock.instant();
        today = LocalDate.now(clock);

        // 캘린더: 오늘 개장, 세션 마감은 1시간 뒤(접수 마감 10분 전 검사 통과), US 세션일 = KST - 1일
        doReturn(true).when(calendar).isMarketOpen(any());
        doReturn(true).when(calendar).isUsSessionOpen(any());
        doReturn(Optional.of(new MarketSessionTimes(now.minus(Duration.ofHours(6)), now.plus(Duration.ofHours(1))))).when(calendar).findSession(any());
        doAnswer(inv -> inv.<LocalDate>getArgument(0).minusDays(1)).when(calendar).usSessionDateOf(any());
        doAnswer(inv -> inv.<LocalDate>getArgument(0).plusDays(1)).when(calendar).kstTradeDateOf(any());

        // 시세: 전일 종가·확정 종가 — (b)는 missingCloseCalls만큼 확정 봉을 비운다
        when(marketData.closesBefore(anyCollection(), any())).thenAnswer(inv -> priceMap(inv.getArgument(0), PREV_CLOSE));
        when(marketData.closesOn(anyCollection(), any())).thenAnswer(inv -> priceMap(inv.getArgument(0), PREV_CLOSE));
        when(marketData.latestCloses(anyCollection())).thenAnswer(inv -> priceMap(inv.getArgument(0), PREV_CLOSE));
        when(marketData.requireConfirmedClose(any(), any())).thenReturn(CLOSE);
        // 분할 검사 — 어제 세션의 원주가와 조정가가 같다(분할 없음)
        when(marketData.probeSplits(anyCollection(), any())).thenAnswer(inv -> {
            TreeMap<LocalDate, BigDecimal> closes = new TreeMap<>(Map.of(inv.<LocalDate>getArgument(1).minusDays(1), PREV_CLOSE));
            return inv.<Collection<StrategyTicker>>getArgument(0).stream().collect(Collectors.toMap(t -> t, _ -> new SplitProbe(closes, closes)));
        });
        // DCA 규칙 지표용 일봉 — 직전 US 세션(오늘 - 2일)으로 끝나는 연속 봉
        when(marketData.dailyCandles(any(), any())).thenAnswer(inv -> {
            DailyCandleQuery query = inv.getArgument(1);
            int count = query.count() == null ? 1 : query.count();
            LocalDate last = today.minusDays(2);
            List<BrokerCandle> candles = new ArrayList<>();
            for (int i = count - 1; i >= 0; i--) candles.add(new BrokerCandle(last.minusDays(i), PREV_CLOSE, PREV_CLOSE, PREV_CLOSE, PREV_CLOSE, 1000));
            return candles;
        });
        when(marketData.confirmedBars(anyCollection(), any())).thenAnswer(inv -> {
            if (missingCloseCalls.getAndUpdate(n -> Math.max(0, n - 1)) > 0) return Map.of();
            Map<StrategyTicker, BrokerCandle> bars = new LinkedHashMap<>();
            for (StrategyTicker t : inv.<Collection<StrategyTicker>>getArgument(0)) bars.put(t, new BrokerCandle(today, CLOSE, CLOSE, CLOSE, CLOSE, 1000));
            return bars;
        });

        // 브로커: 현재가·접수(외부번호 = EXT-주문id)·취소(이미 만료)·체결(DB의 접수 주문에 체결 규칙 적용)
        doAnswer(inv -> priceMap(inv.getArgument(1), CURRENT)).when((BrokerPricePort) broker).currentPrices(any(), anyCollection());
        doAnswer(inv -> new OrderResult("EXT-" + inv.<OrderInstruction>getArgument(0).clientOrderId()))
                .when((BrokerOrderCorrectionPort) broker).place(any(), any());
        doReturn(CancelOutcome.ALREADY_CANCELED).when((BrokerOrderCorrectionPort) broker).cancel(any(), any());
        doAnswer(inv -> executions(inv.getArgument(0), inv.getArgument(2), inv.getArgument(3)))
                .when(broker).getExecutions(any(), any(), any(), any());

        when(privacyTradePort.findTodayTrade(any())).thenAnswer(inv -> Optional.ofNullable(privacyBase));
        TradingUserProfile profile = profile();
        when(userProfilePort.findAllActive()).thenReturn(List.of(profile));
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));

        // (d) 접수 예외 — 대상 전략이 아니면 실제 메서드
        doAnswer(inv -> {
            if (failingPlacement.contains(inv.<Strategy>getArgument(5).id())) throw new IllegalStateException("주입된 접수 실패");
            return inv.callRealMethod();
        }).when(orderExecutor).placeOrders(any(), any(), any(), any(), any(), any());
    }

    @AfterEach
    void tearDown() {
        for (UUID accountId : accountIds) {
            jdbc.update("DELETE FROM trading.trading_batch_report WHERE strategy_id IN (SELECT id FROM trading.strategy WHERE account_id = ?)", accountId);
            jdbc.update("DELETE FROM public.event_publication WHERE serialized_event LIKE ?", "%" + accountId + "%");
            jdbc.update("DELETE FROM trading.accounts WHERE id = ?", accountId); // 전략·버전·사이클·포지션·주문·DCA 회차는 FK CASCADE
        }
        // 전략별 반영 기록은 계좌와 함께 지워졌다. 지난 거래일 시나리오가 당긴 today도 이 범위 안이다
        jdbc.update("DELETE FROM trading_ref.stock_split WHERE ex_date >= ?", today.minusDays(1));
        jdbc.update("DELETE FROM trading.trading_batch_run WHERE trade_date IN (?, ?)", today, today.plusDays(1)); // 지난 거래일 시나리오는 today를 하루 당긴다
        jdbc.update("DELETE FROM public.event_publication WHERE serialized_event LIKE ?", "%" + userId + "%");
    }

    // ── 시나리오 ──────────────────────────────────────────────────────────────
    // 기대값 읽는 법: ledger "s0 c{n}"은 전략의 n번째 사이클(시작일순), pos는 생성순 — 첫 행이 시드, 이후가 리포트 스냅샷. startDay/endDay는 오늘 기준 일수
    // 공통 시세: 전일 종가 20.00, 현재가 20.40, 확정 종가 20.20. 기본 체결: BUY 전량·SELL 절반(내림), 지정가는 주문가·MOC는 확정 종가

    // 마감 알림(MarketCloseEvent + "장 마감" 발송 요청) — 활성 대상이 있는 날 reportClose 첫 실행이 1회 보낸다
    private static final List<String> MARKET_CLOSE = List.of(
            "MarketCloseEvent MarketCloseEvent[userId=<id>]",
            "UserNotificationRequestedEvent UserNotificationRequestedEvent[userId=<id>, type=MARKET_ALERT, title=장 마감");
    private static final String REPORT_PUSH = "UserNotificationRequestedEvent UserNotificationRequestedEvent[userId=<id>, type=TRADING_ALERT, title=매매 결산";

    // INFINITE 일반(시드: 예수금 8000·보유 100·평단 19.50, AT_OPEN 지정가 매도 25주 @23 선접수)의 옛 정상 경로 결과 — (b)도 같은 시드
    private static final List<String> INFINITE_LEDGER = List.of(
            "s0 status=ACTIVE reported=1",
            "s0 c0 cycle start=10000 open=10000 end=null startDay=-30 endDay=null",
            "s0 c0 pos deposit=8000 holdings=100 avg=19.5 close=20 reverse=false",
            "s0 c0 pos deposit=7991.87 holdings=103 avg=19.69 close=20.2 reverse=false");
    private static final List<String> INFINITE_ORDERS = List.of(
            "s0 c0 AT_CLOSE BUY LOC INFINITE_CORRECTION_01 price=19.9 qty=1 FILLED filled=1@19.9 submitted=true",
            "s0 c0 AT_CLOSE BUY LOC INFINITE_CORRECTION_02 price=19.13 qty=1 FILLED filled=1@19.13 submitted=true",
            "s0 c0 AT_CLOSE BUY LOC INFINITE_CORRECTION_03 price=18.42 qty=1 FILLED filled=1@18.42 submitted=true",
            "s0 c0 AT_CLOSE BUY LOC INFINITE_EARLY_AVG_BUY price=19.5 qty=13 FILLED filled=13@19.5 submitted=true",
            "s0 c0 AT_CLOSE BUY LOC INFINITE_EARLY_REF_BUY price=21.42 qty=11 FILLED filled=11@21.42 submitted=true",
            "s0 c0 AT_CLOSE SELL LOC INFINITE_LOC_SELL price=21.87 qty=25 PARTIALLY_FILLED filled=12@21.87 submitted=true",
            "s0 c0 AT_OPEN SELL LIMIT INFINITE_LIMIT_SELL price=23 qty=25 PARTIALLY_FILLED filled=12@23 submitted=true");
    private static final List<String> INFINITE_EVENTS = with(MARKET_CLOSE,
            "TradingReportReadyEvent bought=546.57 sold=538.44 legs=7",
            REPORT_PUSH);

    @Test
    void infinite_일반() throws Exception {
        Outcome r = run(() -> infiniteWithOpenSell(false, "8000", "100", "19.50"));

        assertOutcome(r, "DONE", INFINITE_LEDGER, INFINITE_ORDERS, INFINITE_EVENTS);
    }

    // INFINITE 리버스 — 직전 포지션 리버스모드·예수금 150·보유 400 @24(종가 아래) → MOC 매도(REVERSE_INFINITE_MOC_SELL), 체결 후 일반 모드 복귀
    @Test
    void infinite_리버스() throws Exception {
        Outcome r = run(() -> seedInfinite(StrategyTicker.SOXL, "ACTIVE", TradingFixtures.REINVEST_NONE, "10000", "150", "400", "24.00", true).strategyId());

        assertOutcome(r, "DONE",
                List.of(
                        "s0 status=ACTIVE reported=1",
                        "s0 c0 cycle start=10000 open=10000 end=null startDay=-30 endDay=null",
                        "s0 c0 pos deposit=150 holdings=400 avg=24 close=20 reverse=true",
                        "s0 c0 pos deposit=554 holdings=380 avg=24 close=20.2 reverse=false"),
                List.of(
                        "s0 c0 AT_CLOSE SELL MOC REVERSE_INFINITE_MOC_SELL price=0 qty=40 PARTIALLY_FILLED filled=20@20.2 submitted=true"),
                with(MARKET_CLOSE, "TradingReportReadyEvent bought=0 sold=404.00 legs=1", REPORT_PUSH));
    }

    // VR — 사이클 시작 14일 전·2주 간격이라 오늘이 롤오버 도래일, AT_OPEN 사다리 매수 10주 @19.80 선접수
    // 리포트 스냅샷 저장 뒤 rollIfDue가 옛 사이클 종료(end = 예수금 + 260 × 20.20) + 새 사이클(V′) + 승계 스냅샷을 만든다
    @Test
    void vr_롤오버_도래일() throws Exception {
        Outcome r = run(() -> {
            Seeded s = seedVr("6000", "5000", "250", "20.00");
            preplaced(s, "AT_OPEN", "BUY", "LIMIT", "VR_BUY_01", "19.80", 10); // 개장 배치가 선접수한 사다리 매수
            return s.strategyId();
        });

        assertOutcome(r, "DONE",
                List.of(
                        "s0 status=ACTIVE reported=1",
                        "s0 c0 cycle start=10000 open=10000 end=10054 startDay=-14 endDay=0",
                        "s0 c0 vr value=6000 gradient=10 pool=0.5",
                        "s0 c0 pos deposit=5000 holdings=250 avg=20 close=20 reverse=null",
                        "s0 c0 pos deposit=4802 holdings=260 avg=19.99 close=20.2 reverse=null",
                        "s0 c1 cycle start=10054 open=10054 end=null startDay=0 endDay=null",
                        "s0 c1 vr value=6361.93 gradient=10 pool=0.5",
                        "s0 c1 pos deposit=4802 holdings=260 avg=19.99 close=20.2 reverse=null"),
                List.of(
                        "s0 c0 AT_OPEN BUY LIMIT VR_BUY_01 price=19.8 qty=10 FILLED filled=10@19.8 submitted=true"),
                with(MARKET_CLOSE,
                        "NewCycleStartedEvent NewCycleStartedEvent[userId=<id>, accountId=<id>, accountNickname=동등성IT, strategyType=VR, ticker=TQQQ, initialDeposit=4802.00]",
                        "TradingReportReadyEvent bought=198.00 sold=0 legs=1",
                        REPORT_PUSH,
                        "UserNotificationRequestedEvent UserNotificationRequestedEvent[userId=<id>, type=CYCLE_ALERT, title=새 사이클 시작"));
    }

    // PRIVACY — 정상 기준표(BUY 10주 @19.80 + 잔량 SELL @21.50). 이 시드에서 계획 결과는 잔량 SELL 100주 1건, 절반 체결
    @Test
    void privacy_일반() throws Exception {
        privacyBase = privacyBase(true, "10000");
        Outcome r = run(() -> seedBase("PRIVACY", StrategyTicker.SOXL, "ACTIVE", TradingFixtures.REINVEST_NONE, "10000", 30, "5000", "100", "19.50").strategyId());

        assertOutcome(r, "DONE",
                List.of(
                        "s0 status=ACTIVE reported=1",
                        "s0 c0 cycle start=10000 open=10000 end=null startDay=-30 endDay=null",
                        "s0 c0 pos deposit=5000 holdings=100 avg=19.5 close=20 reverse=null",
                        "s0 c0 pos deposit=6075 holdings=50 avg=19.5 close=20.2 reverse=null"),
                List.of(
                        "s0 c0 AT_CLOSE SELL LOC PRIVACY_SELL_01 price=21.5 qty=100 PARTIALLY_FILLED filled=50@21.5 submitted=true"),
                with(MARKET_CLOSE, "TradingReportReadyEvent bought=0 sold=1075.00 legs=1", REPORT_PUSH));
    }

    // 주식 DCA — 매일 MOC 500달러 매수: 수량은 현재가 20.40 기준 내림 24주, 주문가는 캡 21.42. 확정 종가 20.20에 전량 체결
    @Test
    void dca_주식_매수() throws Exception {
        Outcome r = run(() -> seedDca().strategyId());

        assertOutcome(r, "DONE",
                List.of(
                        "s0 status=ACTIVE reported=1",
                        "s0 c0 cycle start=5000 open=5000 end=null startDay=-30 endDay=null",
                        "s0 c0 pos deposit=3000 holdings=10 avg=20 close=20 reverse=null",
                        "s0 c0 pos deposit=2515.2 holdings=34 avg=20.14 close=20.2 reverse=null"),
                List.of(
                        "s0 c0 AT_CLOSE BUY MOC DCA_" + DCA_RULE_KEY + " price=21.42 qty=24 FILLED filled=24@20.2 submitted=true"),
                with(MARKET_CLOSE, "TradingReportReadyEvent bought=484.80 sold=0 legs=1", REPORT_PUSH));
    }

    // 정지 전략 — 당일 접수 주문 보유. 정지 전략만 있으면 placeClose는 PLACED만 기록하고 reportClose가 리포트한다(마감 알림 없음)
    @Test
    void paused_당일접수분() throws Exception {
        Outcome r = run(() -> {
            Seeded s = seedInfinite(StrategyTicker.SOXL, "PAUSED", TradingFixtures.REINVEST_NONE, "10000", "8000", "100", "19.50", false);
            preplaced(s, "AT_CLOSE", "BUY", "LOC", "INFINITE_EARLY_AVG_BUY", "19.50", 10);
            preplaced(s, "AT_CLOSE", "SELL", "LOC", "INFINITE_LOC_SELL", "21.87", 25);
            return s.strategyId();
        });

        assertOutcome(r, "DONE",
                List.of(
                        "s0 status=PAUSED reported=1",
                        "s0 c0 cycle start=10000 open=10000 end=null startDay=-30 endDay=null",
                        "s0 c0 pos deposit=8000 holdings=100 avg=19.5 close=20 reverse=false",
                        "s0 c0 pos deposit=8067.44 holdings=98 avg=19.5 close=20.2 reverse=false"),
                List.of(
                        "s0 c0 AT_CLOSE BUY LOC INFINITE_EARLY_AVG_BUY price=19.5 qty=10 FILLED filled=10@19.5 submitted=true",
                        "s0 c0 AT_CLOSE SELL LOC INFINITE_LOC_SELL price=21.87 qty=25 PARTIALLY_FILLED filled=12@21.87 submitted=true"),
                List.of("TradingReportReadyEvent bought=195.00 sold=262.44 legs=2", REPORT_PUSH));
    }

    // (a) PRIVACY 기준표가 장전 가드(MISSING_SELL)로 비워지는 날 — 선접수 SELL 100주 전량 체결로 청산 → 재투자 0% 로테이션.
    // 리포트도 기준표를 같은 가드(알림 없이)로 점검해 null로 보므로 로테이션 최소금액 미달(SeedShortageEvent)은 나오지 않는다. 가드 알림은 접수 때 1회만
    @Test
    void a_privacy_기준표_차단일_로테이션() throws Exception {
        privacyBase = privacyBase(false, "100000"); // 보유 중인데 SELL 없음 → 가드가 null, 최소금액 = 100000/2
        fillRule = FillTarget::quantity;            // 전량 체결 → 청산
        Outcome r = run(() -> {
            Seeded s = seedBase("PRIVACY", StrategyTicker.SOXL, "ACTIVE", TradingFixtures.REINVEST_NONE, "10000", 30, "5000", "100", "19.50");
            preplaced(s, "AT_CLOSE", "SELL", "LOC", "PRIVACY_SELL_01", "21.00", 100);
            return s.strategyId();
        });

        String guard = "[PRIVACY] 마감 배치 장전 가드 발동 — 기준 매매표 이상으로 신규 PRIVACY 주문 생성 skip (거래일 <today>): [MISSING_SELL] 보유가 있는데 매도 주문이 없습니다.";
        assertOutcome(r, "DONE",
                List.of(
                        "s0 status=ACTIVE reported=1",
                        "s0 c0 cycle start=10000 open=10000 end=7100 startDay=-30 endDay=0",
                        "s0 c0 pos deposit=5000 holdings=100 avg=19.5 close=20 reverse=null",
                        "s0 c0 pos deposit=7100 holdings=0 avg=null close=20.2 reverse=null",
                        "s0 c1 cycle start=7100 open=7100 end=null startDay=0 endDay=null",
                        "s0 c1 pos deposit=7100 holdings=0 avg=null close=20.2 reverse=null"),
                List.of(
                        "s0 c0 AT_CLOSE SELL LOC PRIVACY_SELL_01 price=21 qty=100 FILLED filled=100@21 submitted=true"),
                with(MARKET_CLOSE,
                        "AppErrorRaisedEvent AppErrorRaisedEvent[errorType=RuntimeException, message=" + guard,
                        "AdminNotificationRequestedEvent AdminNotificationRequestedEvent[type=ERROR, error=true, message=" + guard + "]",
                        "TradingErrorEvent " + guard,
                        "CycleCompletedEvent CycleCompletedEvent[userId=<id>, accountId=<id>, accountNickname=동등성IT, strategyType=PRIVACY, ticker=SOXL, cycleRestart=CycleRestartPolicy[autoStart=true, reinvestPercent=0], manualCorrection=false]",
                        "NewCycleStartedEvent NewCycleStartedEvent[userId=<id>, accountId=<id>, accountNickname=동등성IT, strategyType=PRIVACY, ticker=SOXL, initialDeposit=7100.00]",
                        "TradingReportReadyEvent bought=0 sold=2100.00 legs=1",
                        REPORT_PUSH,
                        "UserNotificationRequestedEvent UserNotificationRequestedEvent[userId=<id>, type=CYCLE_ALERT, title=사이클 종료",
                        "UserNotificationRequestedEvent UserNotificationRequestedEvent[userId=<id>, type=CYCLE_ALERT, title=새 사이클 시작"));
    }

    // (b) 확정 종가가 첫 조회에서 빠짐 — 1차 reportClose(예약 실행)는 그 종목을 보류로 반환하고 PLACED를 유지하며 보류 알림을 내지 않는다.
    // 종가가 채워진 뒤 2차 reportClose(10분 뒤 재시도: notifyClose=false, alertDeferred=true)가 골든과 같은 결과를 만든다(마감 알림 추가 없음)
    @Test
    void b_확정종가_첫조회_누락() throws Exception {
        UUID id = infiniteWithOpenSell(false, "8000", "100", "19.50");
        missingCloseCalls.set(1);
        collector.events.clear();
        tradingService.placeClose(contexts(List.of(id)), today);
        Set<StrategyTicker> deferred = tradingService.reportClose(contexts(List.of(id)), today, true, false);

        assertThat(deferred).containsExactly(StrategyTicker.SOXL);
        assertOutcome(outcome(List.of(id)), "PLACED",
                List.of(
                        "s0 status=ACTIVE reported=0",
                        "s0 c0 cycle start=10000 open=10000 end=null startDay=-30 endDay=null",
                        "s0 c0 pos deposit=8000 holdings=100 avg=19.5 close=20 reverse=false"),
                INFINITE_ORDERS.stream().map(o -> o.replaceAll(" (FILLED|PARTIALLY_FILLED) filled=\\S+", " PLACED filled=null@null")).toList(),
                MARKET_CLOSE); // 보류 알림 없음 — 마감 알림만

        assertThat(tradingService.reportClose(contexts(List.of(id)), today, false, true)).isEmpty();
        assertOutcome(outcome(List.of(id)), "DONE", INFINITE_LEDGER, INFINITE_ORDERS, INFINITE_EVENTS);
    }

    // (e) 체결 조회 실패 — DONE을 남기지 않고 미리포트로 잡히며, 다시 돌리면 골든과 같은 원장이 된다(당일 재시도·지난 거래일 재리포트가 같은 경로)
    @Test
    void e_리포트_실패_후_재리포트() throws Exception {
        UUID id = infiniteWithOpenSell(false, "8000", "100", "19.50");
        UUID markerOnly = UUID.randomUUID(); // 미리포트 판정 하한(첫 마커 날짜)
        batchRunStore.markReported(today, markerOnly);
        try {
            tradingService.placeClose(contexts(List.of(id)), today);
            doThrow(new IllegalStateException("주입된 체결 조회 실패")).when(broker).getExecutions(any(), any(), any(), any());
            assertThat(tradingService.reportClose(contexts(List.of(id)), today, true, false)).containsExactly(StrategyTicker.SOXL);
            assertThat(outcome(List.of(id)).phase()).isEqualTo("PLACED");
            assertThat(batchRunStore.hasUnreportedBefore(today.plusDays(1), id)).isTrue();

            doAnswer(inv -> executions(inv.getArgument(0), inv.getArgument(2), inv.getArgument(3))).when(broker).getExecutions(any(), any(), any(), any());
            assertThat(tradingService.reportClose(contexts(List.of(id)), today, false, true)).isEmpty();
            Outcome recovered = outcome(List.of(id));
            assertThat(recovered.ledger()).containsExactlyElementsOf(INFINITE_LEDGER);
            assertThat(recovered.orders()).containsExactlyInAnyOrderElementsOf(INFINITE_ORDERS);
            assertThat(recovered.phase()).isEqualTo("DONE");
            assertThat(batchRunStore.hasUnreportedBefore(today.plusDays(1), id)).isFalse();
        } finally {
            jdbc.update("DELETE FROM trading.trading_batch_report WHERE strategy_id = ?", markerOnly);
        }
    }

    // (f) 전략 하나만 실패 — 성공한 전략은 다시 반영하지 않고, 실패한 전략만 재시도한 뒤 DONE이 된다
    @Test
    void f_전략_하나만_실패하면_그_전략만_재시도하고_DONE() throws Exception {
        UUID ok = infiniteWithOpenSell(false, "8000", "100", "19.50");
        UUID failing = infiniteWithOpenSell(false, "8000", "100", "19.50");
        UUID failingAccount = strategyStore.findById(failing).orElseThrow().accountId();
        List<UUID> ids = List.of(ok, failing);
        tradingService.placeClose(contexts(ids), today);
        doAnswer(inv -> {
            if (inv.<BrokerAccountRef>getArgument(3).id().equals(failingAccount)) throw new IllegalStateException("주입된 체결 조회 실패");
            return executions(inv.getArgument(0), inv.getArgument(2), inv.getArgument(3));
        }).when(broker).getExecutions(any(), any(), any(), any());

        tradingService.reportClose(contexts(ids), today, true, false);
        assertThat(outcome(List.of(ok)).ledger()).containsExactlyElementsOf(INFINITE_LEDGER);
        assertThat(outcome(List.of(failing)).ledger()).contains("s0 status=ACTIVE reported=0");
        assertThat(phase()).isEqualTo("PLACED");

        doAnswer(inv -> executions(inv.getArgument(0), inv.getArgument(2), inv.getArgument(3))).when(broker).getExecutions(any(), any(), any(), any());
        assertThat(tradingService.reportClose(contexts(ids), today, false, true)).isEmpty();
        assertThat(outcome(List.of(ok)).ledger()).containsExactlyElementsOf(INFINITE_LEDGER); // 두 번 반영되지 않는다
        assertThat(outcome(List.of(failing)).ledger()).containsExactlyElementsOf(INFINITE_LEDGER);
        assertThat(phase()).isEqualTo("DONE");
    }

    // (g) 지난 거래일 미리포트 — 그날 CLOSE가 DONE이거나 행이 없어도 다시 리포트하고, 그 전까지 계획·투자금 변경이 막혔다가 끝나면 풀린다
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void g_지난_거래일_재리포트(boolean pastDone) throws Exception {
        LocalDate nextDay = today; // 막히고 풀리는 것을 볼 실제 오늘
        today = today.minusDays(1);
        UUID id = infiniteWithOpenSell(false, "8000", "100", "19.50");
        UUID markerOnly = UUID.randomUUID(); // 미리포트 판정 하한(첫 마커 날짜)
        batchRunStore.markReported(today, markerOnly);
        try {
            tradingService.placeClose(contexts(List.of(id)), today);
            if (pastDone) batchRunStore.recordPhase(TradingBatchJob.CLOSE, today, TradingBatchPhase.DONE);
            else jdbc.update("DELETE FROM trading.trading_batch_run WHERE trade_date = ?", today);

            tradingService.placeClose(contexts(List.of(id)), nextDay);
            assertThat(orderCount(id, nextDay)).isZero();
            WithdrawCapitalCommand withdrawal = new WithdrawCapitalCommand(new BigDecimal("100"), null);
            assertThatThrownBy(() -> capitalAdjustment.withdraw(id, userId, withdrawal)).isInstanceOf(IllegalStateException.class);

            for (int i = 0; i < 2; i++) { // 여러 번 돌려도 체결은 한 번만 반영된다
                assertThat(tradingService.reportClose(contexts(List.of(id)), today, false, true)).isEmpty();
                assertThat(outcome(List.of(id)).ledger()).containsExactlyElementsOf(INFINITE_LEDGER);
                assertThat(outcome(List.of(id)).orders()).containsExactlyInAnyOrderElementsOf(INFINITE_ORDERS);
            }
            assertThat(phase()).isEqualTo("DONE");
            verify((BrokerOrderCorrectionPort) broker, never()).cancel(any(), any());

            capitalAdjustment.withdraw(id, userId, withdrawal);
            tradingService.placeClose(contexts(List.of(id)), nextDay);
            assertThat(orderCount(id, nextDay)).isPositive();
        } finally {
            jdbc.update("DELETE FROM trading.trading_batch_report WHERE strategy_id = ?", markerOnly);
        }
    }

    // (h) 배치 계획 저장과 투자금 인출은 계좌 락 → 사이클 행 순서로만 잠근다 — 사이클 행을 쥐거나 기다리는 쪽이 동시에 둘이면 순서가 엇갈려 교착할 수 있다
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void h_배치와_인출의_락_순서(boolean batchFirst) throws Exception {
        Seeded s = seedInfinite(StrategyTicker.SOXL, "ACTIVE", TradingFixtures.REINVEST_NONE, "10000", "8000", "100", "19.50", false);
        List<BatchContext> contexts = contexts(List.of(s.strategyId()));
        Runnable batch = () -> {
            try {
                tradingService.placeClose(contexts, today);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
        };
        Runnable withdraw = () -> capitalAdjustment.withdraw(s.strategyId(), userId, new WithdrawCapitalCommand(new BigDecimal("100"), null));
        List<Future<?>> running = new ArrayList<>();
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            transactionTemplate.executeWithoutResult(_ -> {
                strategyCycleStore.lockForUpdate(s.cycleId()); // 다른 원장 변경이 사이클 행을 쥔 상황
                running.add(executor.submit(batchFirst ? batch : withdraw));
                assertThat(maxRowWaiters(executor, Duration.ofSeconds(10), 1)).isEqualTo(1); // 앞선 쪽은 계좌 락을 쥐고 행을 기다린다
                running.add(executor.submit(batchFirst ? withdraw : batch));
                assertThat(maxRowWaiters(executor, Duration.ofSeconds(2), 2)).isEqualTo(1);  // 뒤쪽은 행이 아니라 계좌 락에서 기다린다
            });
            for (Future<?> f : running) f.get(20, TimeUnit.SECONDS);
        }
        assertThat(orderCount(s.strategyId(), today)).isPositive();
        assertThat(jdbc.queryForObject("SELECT deposit FROM trading.cycle_position WHERE id = ?", BigDecimal.class, s.positionId())).isEqualByComparingTo("7900");
    }

    // timeout 동안 이 DB에서 행 잠금을 기다린 세션 수의 최댓값 — target에 닿으면 바로 돌려준다. pg_stat_activity는 트랜잭션 안에서 고정되므로 다른 스레드에서 읽는다
    private int maxRowWaiters(ExecutorService executor, Duration timeout, int target) {
        int max = 0;
        Instant deadline = Instant.now().plus(timeout);
        try {
            while (max < target && Instant.now().isBefore(deadline)) {
                max = Math.max(max, executor.submit(() -> jdbc.queryForObject(
                        "SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() AND wait_event_type = 'Lock'", Integer.class)).get());
                Thread.sleep(50);
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return max;
    }

    private long orderCount(UUID strategyId, LocalDate date) {
        return jdbc.queryForObject("SELECT count(*) FROM trading.orders o JOIN trading.strategy_cycle c ON c.id = o.strategy_cycle_id "
                + "WHERE c.strategy_id = ? AND o.trade_date = ?", Long.class, strategyId, date);
    }

    // (d) 접수 단계 예외 전략(AT_OPEN 지정가 매도 25주 선접수 보유).
    // 옛 정상 경로는 이 전략을 리포트하지 않아 선접수 체결이 원장에서 빠졌다(06 T2에서 재조립 경로로 통일하며 해소) — 이제 당일 접수분(reportableOrders)으로 리포트해 체결을 반영한다
    @Test
    void d_접수_예외_전략() throws Exception {
        Outcome r = run(() -> {
            UUID id = infiniteWithOpenSell(false, "8000", "100", "19.50");
            failingPlacement.add(id);
            return id;
        });

        List<String> plannedOnly = INFINITE_ORDERS.subList(0, 6).stream()
                .map(o -> o.replaceAll(" (FILLED|PARTIALLY_FILLED) filled=\\S+ submitted=true", " PLANNED filled=null@null submitted=false")).toList();
        List<String> placementErrors = List.of(
                "AppErrorRaisedEvent AppErrorRaisedEvent[errorType=RuntimeException, message=주입된 접수 실패",
                "AdminNotificationRequestedEvent AdminNotificationRequestedEvent[type=ERROR, error=true, message=주입된 접수 실패]",
                "TradingErrorEvent 주입된 접수 실패",
                "TradingProblemEvent 매매 오류 발생 [동등성IT SOXL 무한매수법] 증권사 접수 단계에서 오류가 발생했습니다. 관리자가 확인 중입니다.",
                "UserNotificationRequestedEvent UserNotificationRequestedEvent[userId=<id>, type=PROBLEM_ALERT, title=매매 오류 발생");
        assertOutcome(r, "DONE",
                List.of(
                        "s0 status=ACTIVE reported=1",
                        "s0 c0 cycle start=10000 open=10000 end=null startDay=-30 endDay=null",
                        "s0 c0 pos deposit=8000 holdings=100 avg=19.5 close=20 reverse=false",
                        "s0 c0 pos deposit=8276 holdings=88 avg=19.5 close=20.2 reverse=false"),
                with(plannedOnly, "s0 c0 AT_OPEN SELL LIMIT INFINITE_LIMIT_SELL price=23 qty=25 PARTIALLY_FILLED filled=12@23 submitted=true"),
                with(MARKET_CLOSE, with(placementErrors, "TradingReportReadyEvent bought=0 sold=276.00 legs=1", REPORT_PUSH).toArray(String[]::new)));
    }

    // 분할 전 원장을 분할일로 표시한다 — 어제 미국 세션(오늘 거래일)이 분할일인 1:2
    private StockSplit pendingSplit(StrategyTicker ticker) {
        StockSplit split = splitStore.save(new StockSplit(null, ticker, today.minusDays(1), new SplitRatio(BigDecimal.ONE, BigDecimal.TWO),
                StockSplitSource.ADMIN, null, StockSplitStatus.DETECTED));
        assertThat(splitStore.ensurePending(split, now)).isPositive();
        return split;
    }

    // (i) 개장 매도를 낸 뒤 마감 때 현재가 급락으로 막힌 INFINITE — 분할이 아니라고 해제하면 재시도 리포트가 개장 매도 체결을 원장에 넣는다
    @Test
    void i_현재가_이상으로_막혔다가_해제하면_개장_매도_체결을_리포트한다() throws Exception {
        UUID id = infiniteWithOpenSell(false, "8000", "100", "19.50");
        doAnswer(inv -> priceMap(inv.getArgument(1), new BigDecimal("10.00"))).when((BrokerPricePort) broker).currentPrices(any(), anyCollection());
        List<String> seeded = List.of("s0 status=ACTIVE reported=0",
                "s0 c0 cycle start=10000 open=10000 end=null startDay=-30 endDay=null",
                "s0 c0 pos deposit=8000 holdings=100 avg=19.5 close=20 reverse=false");

        tradingService.placeClose(contexts(List.of(id)), today);
        assertThat(orderCount(id, today)).isEqualTo(1); // 개장 매도뿐 — 마감 주문은 만들지 않았다
        assertThat(tradingService.reportClose(contexts(List.of(id)), today, true, false)).containsExactly(StrategyTicker.SOXL);
        assertThat(outcome(List.of(id)).ledger()).containsExactlyElementsOf(seeded);
        assertThat(phase()).isEqualTo("PLACED");

        StockSplit detected = splitStore.findByTickersSince(List.of(StrategyTicker.SOXL), today.minusDays(1)).getFirst();
        assertThat(detected.source()).isEqualTo(StockSplitSource.BROKER_PRICE);
        splitStore.save(new StockSplit(detected.id(), detected.ticker(), detected.exDate(), null, detected.source(), null, StockSplitStatus.DISMISSED));

        assertThat(tradingService.reportClose(contexts(List.of(id)), today, false, true)).isEmpty();
        assertThat(outcome(List.of(id)).ledger()).containsExactly("s0 status=ACTIVE reported=1", seeded.get(1), seeded.get(2),
                "s0 c0 pos deposit=8276 holdings=88 avg=19.5 close=20.2 reverse=false");
        assertThat(phase()).isEqualTo("DONE");
    }

    // (j) 주문 없는 분할 대기 VR — 그날은 행도 마커도 없이 완료되고, 환산하면 다음 배치부터 바로 주문하며 밀린 롤오버도 따라잡는다
    @Test
    void j_분할_대기로_건너뛴_VR은_환산하면_다음_배치부터_이어진다() throws Exception {
        LocalDate nextDay = today.plusDays(1);
        Seeded s = seedVr("6000", "5000", "250", "20.00"); // 오늘이 롤오버 도래일
        UUID id = s.strategyId();
        StockSplit split = pendingSplit(StrategyTicker.TQQQ);
        UUID markerOnly = UUID.randomUUID(); // 미리포트 판정 하한(첫 마커 날짜)
        batchRunStore.markReported(today, markerOnly);
        try {
            tradingService.placeClose(contexts(List.of(id)), today);
            assertThat(tradingService.reportClose(contexts(List.of(id)), today, true, false)).isEmpty();
            assertThat(phase()).isEqualTo("DONE");
            assertThat(outcome(List.of(id)).ledger()).filteredOn(line -> line.contains(" pos ")).hasSize(1);
            assertThat(batchRunStore.isReported(today, id)).isFalse();
            assertThat(batchRunStore.hasUnreportedBefore(nextDay, id)).isFalse();
            tradingService.placeOpen(contexts(List.of(id)), nextDay);
            assertThat(orderCount(id, nextDay)).isZero(); // 환산 전에는 다음 날도 막힌다

            // 환산 — 500주·평단 10·종가 10
            UUID conversion = UUID.randomUUID();
            jdbc.update("INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, closing_price, avg_price, holdings, created_at) VALUES (?, ?, 5000, 10, 10, 500, now())",
                    conversion, s.cycleId());
            SplitApplication pending = splitStore.findApplication(split.id(), id).orElseThrow();
            assertThat(splitStore.markApplied(new SplitApplication(pending.id(), id, split.id(), s.cycleId(), conversion, null, SplitApplicationStatus.APPLIED,
                    new SplitValues(new BigDecimal("250"), new BigDecimal("20.00"), PREV_CLOSE),
                    new SplitValues(new BigDecimal("500"), new BigDecimal("10.00"), new BigDecimal("10.00")), null, now))).isTrue();

            // 시세도 분할 뒤 기준 — 분할 전날 원주가 20은 조정 종가 10이다
            BigDecimal splitClose = new BigDecimal("10.10");
            SplitProbe adjusted = new SplitProbe(new TreeMap<>(Map.of(today.minusDays(2), PREV_CLOSE, today.minusDays(1), splitClose)),
                    new TreeMap<>(Map.of(today.minusDays(2), new BigDecimal("10.00"), today.minusDays(1), splitClose)));
            doReturn(Map.of(StrategyTicker.TQQQ, adjusted)).when(marketData).probeSplits(anyCollection(), any());
            when(marketData.closesBefore(anyCollection(), any())).thenReturn(Map.of(StrategyTicker.TQQQ, splitClose));
            when(marketData.closesOn(anyCollection(), any())).thenReturn(Map.of(StrategyTicker.TQQQ, splitClose));
            doAnswer(inv -> priceMap(inv.getArgument(1), splitClose)).when((BrokerPricePort) broker).currentPrices(any(), anyCollection());

            tradingService.placeOpen(contexts(List.of(id)), nextDay);
            assertThat(orderCount(id, nextDay)).isPositive();

            fillRule = _ -> 0; // 롤오버 평가만 본다
            when(marketData.requireConfirmedClose(StrategyTicker.TQQQ, today.minusDays(1))).thenReturn(splitClose); // 분할일 세션이라 원주가가 이미 분할 뒤 값이다
            assertThat(tradingService.reportClose(contexts(List.of(id)), nextDay, false, true)).isEmpty();
            // 종료 금액 = 예수금 5,000 + 500주 × 분할일 종가 10.10
            assertThat(outcome(List.of(id)).ledger()).contains("s0 c0 cycle start=10000 open=10000 end=10050 startDay=-14 endDay=0");
        } finally {
            jdbc.update("DELETE FROM trading.trading_batch_report WHERE strategy_id = ?", markerOnly);
        }
    }

    // (k) 공급자가 분할을 조정한 뒤에 분할 전날 리포트를 재시도 — 그 날짜로 시세를 판정하면 등록된 분할이 안 보여 가짜 분할을 만들고 종목을 막는다
    @Test
    void k_분할_조정_뒤의_분할_전날_리포트는_새_분할을_만들지_않고_진행한다() throws Exception {
        LocalDate session = today.minusDays(1); // 이번 세션 = 분할일
        today = today.minusDays(1);             // 리포트할 거래일은 그 전날
        UUID id = infiniteWithOpenSell(false, "8000", "100", "19.50");
        StockSplit registered = splitStore.save(new StockSplit(null, StrategyTicker.SOXL, session, new SplitRatio(BigDecimal.ONE, BigDecimal.TWO),
                StockSplitSource.ADMIN, null, StockSplitStatus.DETECTED));
        // 분할일 전 종가는 조정이 끝나 원주가의 절반이다
        doAnswer(inv -> {
            LocalDate last = inv.<LocalDate>getArgument(1).minusDays(1);
            return Map.of(StrategyTicker.SOXL, new SplitProbe(new TreeMap<>(Map.of(last.minusDays(1), PREV_CLOSE, last, PREV_CLOSE)),
                    new TreeMap<>(Map.of(last.minusDays(1), new BigDecimal("10.00"), last, new BigDecimal("10.00")))));
        }).when(marketData).probeSplits(anyCollection(), any());

        assertThat(tradingService.reportClose(contexts(List.of(id)), today, false, true)).isEmpty();

        assertThat(splitStore.findByTickersSince(List.of(StrategyTicker.SOXL), today.minusDays(5))).containsExactly(registered);
        assertThat(splitStore.findPendingStrategyIds(List.of(id))).isEmpty();
        assertThat(batchRunStore.isReported(today, id)).isTrue();
        verify(marketData, never()).overrideUnadjusted(any(), notNull(), any());
    }

    // (l) 마감 직후 환산하고 나서 도는 분할 전날 리포트 — 분할 전 체결을 환산된 원장에 더하지 않는다
    @Test
    void l_환산된_원장에는_분할_전날_리포트를_쌓지_않는다() throws Exception {
        UUID id = infiniteWithOpenSell(false, "8000", "100", "19.50");
        StockSplit split = splitStore.save(new StockSplit(null, StrategyTicker.SOXL, today, new SplitRatio(BigDecimal.ONE, BigDecimal.TWO),
                StockSplitSource.ADMIN, null, StockSplitStatus.DETECTED)); // 다음 거래일의 미국 세션이 분할일
        splitStore.ensurePending(split, now);
        SplitApplication pending = splitStore.findApplication(split.id(), id).orElseThrow();
        UUID conversion = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, closing_price, avg_price, holdings, created_at) VALUES (?, ?, 8000, 10, 9.75, 200, now())",
                conversion, pending.strategyCycleId());
        assertThat(splitStore.markApplied(new SplitApplication(pending.id(), id, split.id(), pending.strategyCycleId(), conversion, null, SplitApplicationStatus.APPLIED,
                new SplitValues(new BigDecimal("100"), new BigDecimal("19.50"), PREV_CLOSE),
                new SplitValues(new BigDecimal("200"), new BigDecimal("9.75"), new BigDecimal("10.00")), null, now))).isTrue();
        List<String> converted = outcome(List.of(id)).ledger();

        assertThat(tradingService.reportClose(contexts(List.of(id)), today, false, true)).containsExactly(StrategyTicker.SOXL);

        assertThat(outcome(List.of(id)).ledger()).containsExactlyElementsOf(converted);
        assertThat(batchRunStore.isReported(today, id)).isFalse();
        assertThat(phase()).isNotEqualTo("DONE");
    }

    private UUID infiniteWithOpenSell(boolean reverse, String deposit, String holdings, String avg) {
        Seeded s = seedInfinite(StrategyTicker.SOXL, "ACTIVE", TradingFixtures.REINVEST_NONE, "10000", deposit, holdings, avg, reverse);
        preplaced(s, "AT_OPEN", "SELL", "LIMIT", "INFINITE_LIMIT_SELL", "23.00", 25);
        return s.strategyId();
    }

    // 시드 1벌 → 예약 실행과 같은 순서: placeClose(CLOSE_PLACE) 후 reportClose(CLOSE_REPORT 첫 실행)
    private Outcome run(Supplier<UUID> seed) throws InterruptedException {
        List<UUID> ids = List.of(seed.get());
        collector.events.clear();
        tradingService.placeClose(contexts(ids), today);
        tradingService.reportClose(contexts(ids), today, true, false); // 스케줄러처럼 컨텍스트 재조회
        return outcome(ids);
    }

    private static void assertOutcome(Outcome outcome, String phase, List<String> ledger, List<String> orders, List<String> events) {
        assertThat(outcome.phase()).isEqualTo(phase);
        assertThat(outcome.ledger()).containsExactlyElementsOf(ledger);
        assertThat(outcome.orders()).containsExactlyElementsOf(orders);
        assertThat(outcome.events()).containsExactlyInAnyOrderElementsOf(events);
    }

    private static List<String> with(List<String> base, String... extra) {
        List<String> all = new ArrayList<>(base);
        all.addAll(List.of(extra));
        return List.copyOf(all);
    }

    // ── 실행 ──────────────────────────────────────────────────────────────────

    private List<BatchContext> contexts(List<UUID> strategyIds) {
        Map<UUID, StrategyCycle> cycles = strategyCycleStore.findLatestByStrategyIds(strategyIds);
        TradingUserProfile profile = profile();
        return strategyIds.stream().map(id -> {
            Strategy strategy = strategyStore.findById(id).orElseThrow();
            TradingAccount account = TradingAccount.from(accountPort.findById(strategy.accountId()).orElseThrow());
            return new BatchContext(strategy, cycles.get(id), account, profile);
        }).toList();
    }

    private TradingUserProfile profile() {
        return new TradingUserProfile(userId, Map.of());
    }

    // ── 결과 수집 ─────────────────────────────────────────────────────────────

    private Outcome outcome(List<UUID> strategyIds) {
        List<String> ledger = new ArrayList<>();
        List<String> orders = new ArrayList<>();
        for (int i = 0; i < strategyIds.size(); i++) {
            UUID id = strategyIds.get(i);
            String p = "s" + i + " ";
            ledger.add(p + "status=" + jdbc.queryForObject("SELECT status FROM trading.strategy WHERE id = ?", String.class, id)
                    + " reported=" + jdbc.queryForObject("SELECT count(*) FROM trading.trading_batch_report WHERE strategy_id = ? AND trade_date = ?", Long.class, id, today));
            List<UUID> cycleIds = jdbc.queryForList("SELECT id FROM trading.strategy_cycle WHERE strategy_id = ? ORDER BY start_date, created_at", UUID.class, id);
            for (int c = 0; c < cycleIds.size(); c++) {
                UUID cycleId = cycleIds.get(c);
                String cp = p + "c" + c + " ";
                jdbc.query("SELECT start_amount, open_amount, end_amount, start_date, end_date FROM trading.strategy_cycle WHERE id = ?", rs -> {
                    ledger.add(cp + "cycle start=" + fmt(rs.getBigDecimal(1)) + " open=" + fmt(rs.getBigDecimal(2)) + " end=" + fmt(rs.getBigDecimal(3))
                            + " startDay=" + day(rs.getObject(4, LocalDate.class)) + " endDay=" + day(rs.getObject(5, LocalDate.class)));
                }, cycleId);
                jdbc.query("SELECT vr_value, vr_gradient, vr_pool_limit_rate FROM trading.strategy_cycle WHERE id = ? AND vr_value IS NOT NULL", rs -> {
                    ledger.add(cp + "vr value=" + fmt(rs.getBigDecimal(1)) + " gradient=" + rs.getInt(2) + " pool=" + fmt(rs.getBigDecimal(3)));
                }, cycleId);
                jdbc.query("SELECT cp.deposit, cp.holdings, cp.avg_price, cp.closing_price, cp.reverse_mode FROM trading.cycle_position cp "
                        + "WHERE cp.strategy_cycle_id = ? ORDER BY cp.created_at, cp.id", rs -> {
                    ledger.add(cp + "pos deposit=" + fmt(rs.getBigDecimal(1)) + " holdings=" + fmt(rs.getBigDecimal(2)) + " avg=" + fmt(rs.getBigDecimal(3))
                            + " close=" + fmt(rs.getBigDecimal(4)) + " reverse=" + rs.getObject(5));
                }, cycleId);
                jdbc.query("SELECT timing, direction, order_type, order_leg, price, quantity, status, filled_quantity, filled_price, external_order_id IS NOT NULL "
                        + "FROM trading.orders WHERE strategy_cycle_id = ? ORDER BY timing, direction, order_leg, price, quantity", rs -> {
                    orders.add(cp + rs.getString(1) + " " + rs.getString(2) + " " + rs.getString(3) + " " + rs.getString(4)
                            + " price=" + fmt(rs.getBigDecimal(5)) + " qty=" + fmt(rs.getBigDecimal(6)) + " " + rs.getString(7)
                            + " filled=" + fmt(rs.getBigDecimal(8)) + "@" + fmt(rs.getBigDecimal(9)) + " submitted=" + rs.getBoolean(10));
                }, cycleId);
            }
        }
        List<String> events = collector.events.stream().map(this::normalize).sorted().toList();
        return new Outcome(ledger, orders, events, phase());
    }

    // 이벤트 비교 문자열 — 사본마다 다른 UUID·오늘 날짜를 지우고 리포트 이벤트는 금액·체결 건수로 줄인다
    private String normalize(Object event) {
        String body = switch (event) {
            case TradingReportReadyEvent e -> "bought=" + e.report().totalBoughtUsd() + " sold=" + e.report().totalSoldUsd()
                    + " legs=" + e.executions().size();
            case TradingErrorEvent e -> e.message();
            case TradingProblemEvent e -> e.title() + " " + e.message();
            default -> event.toString();
        };
        body = body.replaceAll("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", "<id>").replace(today.toString(), "<today>");
        // 알림 본문은 리포트 이벤트와, 앱 오류 스택은 TradingErrorEvent 문구와 중복 — 앞부분만 남긴다
        for (String tail : List.of(", html=", ", stackTrace=")) {
            int cut = body.indexOf(tail);
            if (cut >= 0) body = body.substring(0, cut);
        }
        return event.getClass().getSimpleName() + " " + body;
    }

    private String phase() {
        List<String> phases = jdbc.queryForList("SELECT phase FROM trading.trading_batch_run WHERE trade_date = ? AND upper(job_name) LIKE '%CLOSE%'", String.class, today);
        return phases.isEmpty() ? null : phases.getFirst();
    }

    private String day(LocalDate date) {
        return date == null ? "null" : String.valueOf(ChronoUnit.DAYS.between(today, date));
    }

    private static String fmt(BigDecimal value) {
        return value == null ? "null" : value.stripTrailingZeros().toPlainString();
    }

    private static Map<StrategyTicker, BigDecimal> priceMap(Collection<StrategyTicker> tickers, BigDecimal price) {
        Map<StrategyTicker, BigDecimal> map = new LinkedHashMap<>();
        tickers.forEach(t -> map.put(t, price));
        return map;
    }

    // 체결 내역 — 그 계좌·종목의 당일 접수 주문에 체결 규칙 적용(MOC·0원 주문은 확정 종가 체결)
    private List<Execution> executions(LocalDate date, StrategyTicker ticker, BrokerAccountRef ref) {
        List<FillTarget> targets = jdbc.query("SELECT external_order_id, direction, order_type, price, quantity FROM trading.orders "
                        + "WHERE account_id = ? AND ticker = ? AND trade_date = ? AND external_order_id IS NOT NULL ORDER BY external_order_id",
                (rs, i) -> new FillTarget(rs.getString(1), OrderDirection.valueOf(rs.getString(2)), OrderType.valueOf(rs.getString(3)),
                        rs.getBigDecimal(4), rs.getBigDecimal(5).intValueExact()),
                ref.id(), ticker.name(), date);
        return targets.stream().map(t -> {
            int quantity = fillRule.apply(t);
            if (quantity <= 0) return null;
            BigDecimal price = t.orderType() == OrderType.MOC || t.price().signum() == 0 ? CLOSE : t.price();
            return new Execution(date, ticker, t.direction(), quantity, price,
                    price.multiply(BigDecimal.valueOf(quantity)).setScale(2, RoundingMode.HALF_UP), t.externalOrderId());
        }).filter(Objects::nonNull).toList();
    }

    // ── 시드 ──────────────────────────────────────────────────────────────────

    record Seeded(UUID accountId, UUID strategyId, UUID versionId, UUID cycleId, UUID positionId) {}

    // 계좌(암호화 컬럼) → 전략 → 버전 → 사이클(startDaysAgo 전 시작) → 최신 포지션(1시간 전)
    private Seeded seedBase(String type, StrategyTicker ticker, String status, CycleRestartPolicy cycleRestart, String startAmount, int startDaysAgo,
                            String deposit, String holdings, String avgPrice) {
        UUID accountId = UUID.randomUUID();
        UUID strategyId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        UUID positionId = UUID.randomUUID();
        accountIds.add(accountId);
        Timestamp cycleCreated = Timestamp.from(now.minus(Duration.ofDays(startDaysAgo)));
        jdbc.update("INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key) "
                        + "VALUES (?, ?, '동등성IT', 'TOSS', ?, '01', ?, ?)",
                accountId, userId, crypto.encrypt("74420614-01"), crypto.encrypt("key"), crypto.encrypt("secret"));
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_auto_start, cycle_reinvest_percent, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                strategyId, accountId, type, ticker.name(), status, cycleRestart.autoStart(), cycleRestart.reinvestPercent(), cycleCreated);
        jdbc.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, 1, ?)", versionId, strategyId, cycleCreated);
        jdbc.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                cycleId, strategyId, versionId, new BigDecimal(startAmount), new BigDecimal(startAmount), today.minusDays(startDaysAgo), cycleCreated);
        jdbc.update("INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, closing_price, avg_price, holdings, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
                positionId, cycleId, new BigDecimal(deposit), PREV_CLOSE, avgPrice == null ? null : new BigDecimal(avgPrice), new BigDecimal(holdings),
                Timestamp.from(now.minus(Duration.ofHours(1))));
        return new Seeded(accountId, strategyId, versionId, cycleId, positionId);
    }

    private Seeded seedInfinite(StrategyTicker ticker, String status, CycleRestartPolicy cycleRestart, String startAmount, String deposit, String holdings,
                                String avgPrice, boolean reverse) {
        Seeded s = seedBase("INFINITE", ticker, status, cycleRestart, startAmount, 30, deposit, holdings, avgPrice);
        jdbc.update("UPDATE trading.strategy_version SET division_count = 20 WHERE id = ?", s.versionId());
        jdbc.update("UPDATE trading.cycle_position SET reverse_mode = ? WHERE id = ?", reverse, s.positionId());
        return s;
    }

    // VR TQQQ — 14일 전 시작·2주 간격(오늘 롤오버 도래), 적립 0, G=10, pool 0.50
    private Seeded seedVr(String value, String deposit, String holdings, String avgPrice) {
        Seeded s = seedBase("VR", StrategyTicker.TQQQ, "ACTIVE", CycleRestartPolicy.STOP, "10000", 14, deposit, holdings, avgPrice);
        jdbc.update("UPDATE trading.strategy_version SET interval_weeks = 2, band_width = 15.00, recurring_amount = 0, initial_gradient = 10, g_grace_weeks = 0, "
                + "g_step_weeks = 0, g_max = 10, initial_pool_limit_rate = 0.50, p_grace_weeks = 0, p_step_weeks = 0, pool_limit_floor = 0.10 WHERE id = ?", s.versionId());
        jdbc.update("UPDATE trading.strategy_cycle SET vr_value = ?, vr_gradient = 10, vr_pool_limit_rate = 0.50 WHERE id = ?", new BigDecimal(value), s.cycleId());
        return s;
    }

    // 주식 DCA UPRO — 매일 MOC 500달러 매수, 부족 시 가용만큼
    private Seeded seedDca() {
        Seeded s = seedBase("DCA", StrategyTicker.UPRO, "ACTIVE", CycleRestartPolicy.STOP, "5000", 30, "3000", "10", "20.00");
        jdbc.update("INSERT INTO trading.strategy_dca_rule (id, strategy_version_id, rule_key, sort_order, direction, frequency, order_type, sizing_type, amount, shortfall_policy) "
                + "VALUES (?, ?, ?, 0, 'BUY', 'DAILY', 'MOC', 'AMOUNT', 500.00, 'PARTIAL')", UUID.randomUUID(), s.versionId(), DCA_RULE_KEY);
        return s;
    }

    // PRIVACY 기준표 — withSell=false면 보유 중 SELL 없음(MISSING_SELL)으로 장전 가드에 걸린다
    private PrivacyTradeBase privacyBase(boolean withSell, String cycleStart) {
        List<PrivacyTradeBase.PrivacyTrade> trades = new ArrayList<>();
        trades.add(new PrivacyTradeBase.PrivacyTrade(today, StrategyTicker.SOXL, OrderType.LOC, OrderDirection.BUY, 10, new BigDecimal("19.80")));
        if (withSell) trades.add(new PrivacyTradeBase.PrivacyTrade(today, StrategyTicker.SOXL, OrderType.LOC, OrderDirection.SELL, null, new BigDecimal("21.50")));
        return new PrivacyTradeBase(UUID.randomUUID(), new BigDecimal("19.50"), 100, BigDecimal.ZERO, new BigDecimal(cycleStart), trades);
    }

    // 당일 선접수(PLACED·외부번호 보유) 주문
    private void preplaced(Seeded s, String timing, String direction, String orderType, String leg, String price, int quantity) {
        jdbc.update("INSERT INTO trading.orders (account_id, strategy_cycle_id, trade_date, ticker, order_type, timing, direction, order_leg, price, quantity, status, external_order_id) "
                        + "SELECT ?, ?, ?, s.ticker, ?, ?, ?, ?, ?, ?, 'PLACED', ? FROM trading.strategy s WHERE s.id = ?",
                s.accountId(), s.cycleId(), today, orderType, timing, direction, leg, new BigDecimal(price), quantity, "PRE-" + UUID.randomUUID(), s.strategyId());
    }
}
