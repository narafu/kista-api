package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.DcaExecutionStore;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyDefaults;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.application.port.output.MarginPort;
import com.kista.tradingcore.broker.domain.model.BrokerCallFailedException;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.matching.domain.model.DcaStrategyConfig;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.InfiniteCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.PrivacyCycleOrderStrategy;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.support.StrategyCommands;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.application.port.output.*;
import com.kista.tradingcore.trading.application.service.kind.StrategyKinds;
import com.kista.tradingcore.trading.application.service.kind.dca.DcaKind;
import com.kista.tradingcore.trading.application.service.kind.infinite.InfiniteKind;
import com.kista.tradingcore.trading.application.service.kind.privacy.PrivacyKind;
import com.kista.tradingcore.trading.application.service.kind.vr.VrKind;
import com.kista.tradingcore.trading.application.service.support.StrategyHistoryQueryService;
import com.kista.tradingcore.trading.application.service.support.UnassignedCashCalculator;
import com.kista.tradingcore.trading.domain.creation.VrRampInput;
import com.kista.tradingcore.trading.domain.model.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import java.util.List;
import java.util.Map;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.domain.model.KindDetail;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static com.kista.shared.support.FixedClockTestConfig.FIXED;
import static com.kista.tradingcore.support.StrategyCommands.*;
import static com.kista.tradingcore.support.TradingFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

// 등록 흐름 — 무엇을 저장·조회하고 언제 저장하지 않는가. 필드 규칙의 경우의 수는 아래 순수 테스트가 맡는다:
// StrategyKindResolveCreationTest(정책 해석), VrRampValidatorTest·VrRegistrationTest(VR), BootstrapPositionTest·DepositAmountsTest(보유·예수금), InfiniteMinSeedGuardTest(최소 시드)
@ExtendWith(MockitoExtension.class)
@DisplayName("StrategyCreationService 단위 테스트")
class StrategyCreationServiceTest {

    @Mock StrategyStore strategyStore;
    @Mock StrategyCycleStore strategyCycleStore;
    @Mock CyclePositionStore cyclePositionStore;
    @Mock VrStrategyDetailService vrStrategyDetailService; // VR 상세 저장 — 값 계산은 VrStrategyDetailServiceTest, 버전→사이클 상세 전달은 StrategyCreationPersisterDbTest
    @Mock DcaExecutionStore dcaExecutionStore;
    @Mock OrderStore orderStore;
    @Mock AccountPort accountPort;
    @Mock TradingUserProfilePort tradingUserProfilePort;
    @Mock StrategyCreationPolicyPort strategyCreationPolicyPort;
    @Mock MarketDataClient marketData;
    @Mock MarginPort marginPort;
    @Mock PrivacyTradePort privacyTradePort;
    @Mock MarketCalendarPort marketCalendarPort;

    // 종류 핸들러는 진짜를 쓴다 — 생성자 인자는 위 mock에서 타입으로 채워지고
    @InjectMocks InfiniteKind infiniteKind;
    @InjectMocks PrivacyKind privacyKind;
    @InjectMocks VrKind vrKind;

    private static final UUID ACCOUNT_ID = UUID.randomUUID();
    @Mock SplitGuard splitGuard; // 주식분할 전후 보유 입력 등록 차단

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID STRATEGY_ID = UUID.randomUUID();
    private static final UUID VERSION_ID = UUID.randomUUID();
    private static final UUID CYCLE_ID = UUID.randomUUID();
    private static final LocalDate TODAY = LocalDate.now(FIXED);

    private StrategyCreationService service;

    @BeforeEach
    void setUp() {
        InfiniteCycleOrderStrategy infiniteOrders = new InfiniteCycleOrderStrategy(null, null);
        StrategyKinds kinds = new StrategyKinds(List.of(infiniteKind, privacyKind, vrKind,
                new DcaKind(strategyStore, dcaExecutionStore, new DcaSummaryAssembler(marketCalendarPort), FIXED)));
        service = new StrategyCreationService(
                strategyStore, accountPort, tradingUserProfilePort, marketData, strategyCreationPolicyPort, kinds,
                new StrategyCreationPersister(strategyStore, strategyCycleStore, cyclePositionStore, kinds),
                new InfiniteMinSeedGuard(marketData, new CycleOrderStrategies(List.of(infiniteOrders)), strategyStore),
                new StrategyDetailAssembler(strategyStore, strategyCycleStore, cyclePositionStore, kinds),
                new StrategyHistoryQueryService(accountPort, strategyStore, cyclePositionStore, orderStore,
                        new CycleOrderStrategies(List.of(infiniteOrders, new PrivacyCycleOrderStrategy(null))), privacyTradePort, marketData,
                        new UnassignedCashCalculator(strategyStore, strategyCycleStore, cyclePositionStore, marginPort), FIXED),
                marketCalendarPort, splitGuard, FIXED);

        // PRIVACY까지 전 유형을 등록할 수 있는 증권사 계좌
        lenient().when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID))
                .thenReturn(anAccount().id(ACCOUNT_ID).userId(USER_ID).broker(Broker.MERITZ).build());
        lenient().when(tradingUserProfilePort.findByUserId(USER_ID)).thenReturn(Optional.of(TradingFixtures.tradingUserProfile(USER_ID)));
        for (StrategyType type : StrategyType.values()) {
            lenient().when(strategyCreationPolicyPort.find(type)).thenReturn(Optional.of(creationSettings(type)));
        }
    }

    // 저장 성공 경로 — 저장 인자에 id만 붙여 돌려주고, 응답 조립용 조회는 방금 저장한 값을 돌려준다
    private void stubPersistence() {
        when(strategyStore.save(any())).thenAnswer(i -> {
            Strategy s = i.getArgument(0);
            return aStrategy().id(STRATEGY_ID).accountId(s.accountId()).type(s.type()).status(s.status())
                    .ticker(s.ticker()).cycleRestart(s.cycleRestart()).build();
        });
        StrategyVersion version = new StrategyVersion(VERSION_ID, STRATEGY_ID, 1, null);
        when(strategyStore.saveVersion(any())).thenReturn(version);
        when(strategyStore.findActiveVersions(List.of(STRATEGY_ID))).thenReturn(Map.of(STRATEGY_ID, version));
        when(strategyCycleStore.save(any())).thenAnswer(i -> withId(i.getArgument(0)));
        when(cyclePositionStore.save(any())).thenAnswer(i -> i.getArgument(0));
        when(strategyCycleStore.findLatestByStrategyIds(List.of(STRATEGY_ID))).thenAnswer(i -> Map.of(STRATEGY_ID, withId(savedCycle())));
        when(cyclePositionStore.findLatestByCycleIds(List.of(CYCLE_ID))).thenAnswer(i -> Map.of(CYCLE_ID, savedPosition()));
        lenient().when(cyclePositionStore.findFirstByCycleIds(any())).thenAnswer(i -> Map.of(CYCLE_ID, savedPosition()));
        lenient().when(strategyStore.findInfiniteDetails(any()))
                .thenAnswer(i -> Map.of(VERSION_ID, saved(strategyStore, StrategyInfiniteDetail.class)));
        lenient().when(strategyStore.findActiveDcaConfigs(any()))
                .thenAnswer(i -> Map.of(STRATEGY_ID, saved(strategyStore, DcaStrategyConfig.class)));
    }

    private static StrategyCycle withId(StrategyCycle c) {
        return aStrategyCycle().id(CYCLE_ID).strategyId(c.strategyId()).strategyVersionId(c.strategyVersionId())
                .startAmount(c.startAmount()).openAmount(c.openAmount()).startDate(c.startDate()).build();
    }

    // port의 save(...)가 정확히 한 번 불렸는지 확인하고 마지막 인자를 돌려준다
    private static <T> T saved(Object port, Class<T> type) {
        List<Object> args = mockingDetails(port).getInvocations().stream()
                .filter(i -> i.getMethod().getName().startsWith("save"))
                .map(i -> i.getArgument(i.getArguments().length - 1)).filter(type::isInstance).toList();
        assertThat(args).as("%s.save 호출", type.getSimpleName()).hasSize(1);
        return type.cast(args.getFirst());
    }

    private Strategy savedStrategy() {
        return saved(strategyStore, Strategy.class);
    }

    private StrategyCycle savedCycle() {
        return saved(strategyCycleStore, StrategyCycle.class);
    }

    private CyclePosition savedPosition() {
        return saved(cyclePositionStore, CyclePosition.class);
    }

    private void verifyNothingSaved() {
        verify(strategyStore, never()).save(any());
        verify(strategyStore, never()).saveVersion(any());
        verifyNoInteractions(strategyCycleStore, cyclePositionStore);
    }

    private StrategyDetail register(StrategyCommands.Register command) {
        return service.register(USER_ID, ACCOUNT_ID, command.build());
    }

    // 종류별로 등록이 성립하는 최소 입력
    private static StrategyCommands.Register validCommand(StrategyType type) {
        StrategyCommands.Register command = StrategyCommands.register(type).deposit("1000");
        return type == StrategyType.DCA ? command.dcaConfig(dcaRules(null)) : command;
    }

    private static DcaStrategyConfig dcaRules(String ruleKey) {
        return dcaConfig(stockDcaRule(ruleKey, OrderDirection.BUY, "300", OrderType.MOC));
    }

    // 주식 DCA 다음 실행일 계산용 캘린더
    private void stubUsCalendar() {
        when(marketCalendarPort.usSessionDateOf(any())).thenAnswer(i -> ((LocalDate) i.getArgument(0)).minusDays(1));
        when(marketCalendarPort.kstTradeDateOf(any())).thenAnswer(i -> ((LocalDate) i.getArgument(0)).plusDays(1));
        when(marketCalendarPort.isUsSessionOpen(any())).thenReturn(true);
    }

    // --- 등록 거부 ---

    @ParameterizedTest
    @EnumSource(StrategyType.class)
    @DisplayName("비활성화된 전략 유형은 새로 등록할 수 없다")
    void register_disabledType_rejected(StrategyType type) {
        StrategyCreationSettings s = creationSettings(type);
        when(strategyCreationPolicyPort.find(type)).thenReturn(Optional.of(new StrategyCreationSettings(
                false, s.ticker(), s.divisionCount(), s.recurringMode(), s.bandWidth(), s.intervalWeeks())));

        assertThatThrownBy(() -> register(validCommand(type)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("비활성화된 전략 유형은 새로 등록할 수 없습니다.");
        verifyNothingSaved();
    }

    @Test
    @DisplayName("PRIVACY는 Limit VWAP을 지원하지 않는 Toss 계좌면 거부하고 Mock 계좌는 허용한다")
    void register_privacy_brokerSupport() {
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(anAccount().id(ACCOUNT_ID).broker(Broker.TOSS).build());
        assertThatThrownBy(() -> register(validCommand(StrategyType.PRIVACY)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageEndingWith("전략은 이 증권사에서 등록할 수 없습니다.");
        verifyNothingSaved();

        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenReturn(anAccount().id(ACCOUNT_ID).broker(Broker.MOCK).build());
        stubPersistence();
        register(validCommand(StrategyType.PRIVACY));
        assertThat(savedStrategy().type()).isEqualTo(StrategyType.PRIVACY);
    }

    @ParameterizedTest(name = "{1} 전략이 있을 때 {0} 등록")
    @CsvSource({"INFINITE, SOXL, INFINITE", "INFINITE, SOXL, DCA", "DCA, UPRO, INFINITE", "DCA, UPRO, DCA"})
    @DisplayName("같은 계좌에 같은 종목 전략이 있으면 유형과 무관하게 거부한다")
    void register_duplicateTicker_rejected(StrategyType type, StrategyTicker ticker, StrategyType existing) {
        when(strategyStore.findByAccountIdAndTicker(ACCOUNT_ID, ticker))
                .thenReturn(List.of(aStrategy().accountId(ACCOUNT_ID).type(existing).ticker(ticker).build()));

        assertThatThrownBy(() -> register(validCommand(type).ticker(ticker)))
                .isInstanceOf(DuplicateStrategyTickerException.class).hasMessage("같은 계좌에 이미 해당 종목 전략이 있습니다.");
        verifyNothingSaved();
    }

    @Test
    @DisplayName("보관된 전략은 같은 종목의 새 등록을 막지 않는다")
    void register_ignoresArchivedSameTicker() {
        stubPersistence();
        when(strategyStore.findByAccountIdAndTicker(ACCOUNT_ID, StrategyTicker.SOXL))
                .thenReturn(List.of(aStrategy().accountId(ACCOUNT_ID).status(StrategyStatus.ARCHIVED).build()));

        register(infinite());

        assertThat(savedStrategy().ticker()).isEqualTo(StrategyTicker.SOXL);
    }

    @ParameterizedTest(name = "{0} → {1}")
    @CsvSource({
            "uq_strategy_account_ticker_active, com.kista.tradingcore.trading.domain.model.DuplicateStrategyTickerException",
            "other_key,                         org.springframework.dao.DataIntegrityViolationException"
    })
    @DisplayName("저장 중 활성 종목 유니크 인덱스 위반만 종목 중복으로 바꾸고 다른 제약 위반은 그대로 던진다")
    void register_constraintViolation(String constraint, Class<? extends Throwable> expected) {
        when(strategyStore.save(any())).thenThrow(new DataIntegrityViolationException("저장 실패",
                new RuntimeException("duplicate key value violates unique constraint \"" + constraint + "\"")));

        assertThatThrownBy(() -> register(infinite())).isExactlyInstanceOf(expected);
    }

    @Test
    @DisplayName("사용자가 없으면 거부한다")
    void register_missingUser_rejected() {
        when(tradingUserProfilePort.findByUserId(USER_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> register(validCommand(StrategyType.DCA))).isInstanceOf(NoSuchElementException.class);
        verifyNothingSaved();
    }

    @ParameterizedTest
    @EnumSource(StrategyType.class)
    @DisplayName("예수금 규칙 위반은 모든 유형에서 initialDeposit에 귀속해 거부한다")
    void register_invalidDeposit_rejected(StrategyType type) {
        assertThatThrownBy(() -> register(validCommand(type).deposit("-1")))
                .isInstanceOfSatisfying(FieldRejectedException.class, e -> assertThat(e.field()).isEqualTo("initialDeposit"))
                .hasMessage("예수금은 0 이상이어야 합니다.");
        assertThatThrownBy(() -> register(validCommand(type).deposit("100.123")))
                .isInstanceOfSatisfying(FieldRejectedException.class, e -> assertThat(e.field()).isEqualTo("initialDeposit"))
                .hasMessage("금액은 소수 2자리까지 입력할 수 있습니다.");
        verifyNothingSaved();
    }

    @Test
    @DisplayName("보유 입력 규칙 위반은 잔고·시세를 조회하기 전에 initialHoldings에 귀속해 거부한다")
    void register_invalidHoldings_rejectedBeforeMarketCall() {
        assertThatThrownBy(() -> register(infinite().holdings(BigDecimal.TEN)))
                .isInstanceOfSatisfying(FieldRejectedException.class, e -> assertThat(e.field()).isEqualTo("initialHoldings"))
                .hasMessage("보유 수량이 있으면 평단가는 0보다 커야 합니다.");
        verifyNothingSaved();
        verifyNoInteractions(marginPort, marketData);
    }

    @Test
    @DisplayName("DCA는 규칙 설정이 없거나 요청이 ruleKey를 보내면 거부한다")
    void register_dca_invalidConfig_rejected() {
        assertThatThrownBy(() -> register(dca())).isInstanceOf(IllegalArgumentException.class).hasMessage("DCA 설정은 필수입니다.");
        assertThatThrownBy(() -> register(dca().dcaConfig(dcaRules("11111111-1111-1111-1111-111111111111"))))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("존재하지 않는 규칙입니다.");
        verifyNothingSaved();
    }

    // --- 보유 0에서 시작 ---

    @Test
    @DisplayName("INFINITE는 정책이 해석한 종목·분할 수와 시세 없는 시작 포지션을 저장한다")
    void register_infinite_savesResolvedSettings() {
        when(strategyCreationPolicyPort.find(StrategyType.INFINITE)).thenReturn(Optional.of(new StrategyCreationSettings(true,
                new StrategyFieldSettings<>(true, List.of(StrategyTicker.SOXL, StrategyTicker.TQQQ), StrategyTicker.TQQQ),
                new StrategyFieldSettings<>(true, List.of(30, 40), 30), null, null, null)));
        when(marketData.requireLatestClose(StrategyTicker.TQQQ)).thenReturn(new BigDecimal("60"));
        stubPersistence();

        StrategyDetail result = register(infinite().deposit("3600")); // 최소 시드 60 × 30 × 2와 같은 금액

        assertThat(savedStrategy().ticker()).isEqualTo(StrategyTicker.TQQQ);
        assertThat(saved(strategyStore, StrategyInfiniteDetail.class)).isEqualTo(new StrategyInfiniteDetail(VERSION_ID, 30));
        assertThat(savedPosition().deposit()).isEqualByComparingTo("3600");
        assertThat(savedPosition().holdings()).isZero();
        assertThat(savedPosition().avgPrice()).isNull();
        assertThat(savedPosition().closingPrice()).isNull(); // 최소 시드용으로 조회한 종가는 포지션에 쓰지 않는다
        assertThat(result.strategy().ticker()).isEqualTo(StrategyTicker.TQQQ);
        assertThat(((KindDetail.Infinite) result.kind()).divisionCount()).isEqualTo(30);
        assertThat(result.currentHoldings()).isEqualTo(0);
    }

    @ParameterizedTest
    @EnumSource(value = StrategyType.class, names = {"INFINITE", "PRIVACY"})
    @DisplayName("예수금 생략은 0으로 저장한다")
    void register_omittedDeposit_savesZero(StrategyType type) {
        stubPersistence();

        register(StrategyCommands.register(type));

        assertThat(savedPosition().deposit()).isZero();
        assertThat(savedCycle().startAmount()).isZero();
    }

    @Test
    @DisplayName("시드가 가용 예수금을 넘어도 등록하고 증권사 잔고를 조회하지 않는다")
    void register_doesNotCheckBrokerCash() {
        stubPersistence();

        assertThat(register(infinite().deposit("600")).initialDeposit()).isEqualByComparingTo("600");

        verifyNoInteractions(marginPort);
    }

    @Test
    @DisplayName("VR은 정책 기본값·램프 기본값으로 상세를 저장하고 재시작 정책은 STOP으로 강제한다 — 보유 0이면 시세를 조회하지 않는다")
    void register_vr_savesDetailsWithDefaults() {
        stubPersistence();

        StrategyDetail result = register(vr().deposit("2000").cycleRestart(CycleRestartPolicy.REINVEST_ALL));

        assertThat(savedStrategy()).extracting(Strategy::type, Strategy::ticker, Strategy::cycleRestart)
                .containsExactly(StrategyType.VR, StrategyTicker.TQQQ, CycleRestartPolicy.STOP);
        verify(vrStrategyDetailService).saveVersionDetail(VERSION_ID, 2, BigDecimal.valueOf(15), 0, VrRampInput.NONE.withDefaults(0));
        verify(vrStrategyDetailService).saveInitialCycleDetail(eq(CYCLE_ID), eq(BigDecimal.ZERO), any());
        assertThat(savedPosition().strategyCycleId()).isEqualTo(CYCLE_ID);
        assertThat(savedPosition().avgPrice()).isNull();
        assertThat(savedPosition().closingPrice()).isNull();
        assertThat(result.kind()).isInstanceOf(KindDetail.Vr.class); // VR은 분할 수·회차가 없다
        verifyNoInteractions(marketData);
    }

    @Test
    @DisplayName("VR 명시 입력(주기·밴드·적립액·램프·초기 V)은 그대로 저장하고 초기 V는 시작 금액에 넣지 않는다")
    void register_vr_savesExplicitInput() {
        stubPersistence();
        VrRampInput ramp = new VrRampInput(12, 10, 5, 18, new BigDecimal("0.60"), 8, 4, new BigDecimal("0.30"));

        register(vr().deposit(BigDecimal.ZERO).intervalWeeks(4).bandWidth("20").recurringAmount(100).vrRamp(ramp).vrValue("5000"));

        verify(vrStrategyDetailService).saveVersionDetail(VERSION_ID, 4, new BigDecimal("20"), 100, ramp.withDefaults(100));
        verify(vrStrategyDetailService).saveInitialCycleDetail(eq(CYCLE_ID), eq(new BigDecimal("5000")), any());
        assertThat(savedCycle().startAmount()).isZero();
        verifyNoInteractions(marketData);
    }

    @Test
    @DisplayName("DCA는 규칙마다 ruleKey를 발급해 저장하고 응답 요약도 그 키를 싣는다 — 잔고·시세 조회 없음")
    void register_dca_assignsRuleKeys() {
        stubPersistence();
        stubUsCalendar();

        StrategyDetail result = register(dca().dcaConfig(dcaRules(null)));

        DcaStrategyConfig config = saved(strategyStore, DcaStrategyConfig.class);
        verify(strategyStore).saveDcaConfig(eq(VERSION_ID), any());
        assertThat(config.rules()).singleElement().satisfies(r -> {
            assertThat(r.ruleKey()).hasSize(36);
            assertThat(r.withRuleKey(null)).isEqualTo(dcaRules(null).rules().getFirst());
        });
        assertThat(result.strategy().type()).isEqualTo(StrategyType.DCA);
        assertThat(((KindDetail.Dca) result.kind()).summary().rules()).singleElement().satisfies(r -> {
            assertThat(r.rule().ruleKey()).isEqualTo(config.rules().getFirst().ruleKey());
            assertThat(r.nextKstTradeDate()).isNotNull();
        });
        assertThat(result.initialDeposit()).isEqualByComparingTo("0");
        verifyNoInteractions(marginPort, marketData);
    }

    // --- 중간부터 시작 (보유 > 0) ---

    @Test
    @DisplayName("INFINITE 중간 시작 — 시작 금액은 예수금 + 전일종가 × 보유, 포지션은 입력 평단과 전일종가로 저장한다")
    void register_infinite_bootstrap() {
        stubPersistence();
        when(marketData.requireLatestClose(StrategyTicker.SOXL)).thenReturn(new BigDecimal("50.00"));

        // 1500 + 50 × 10 = 2000 = 최소 시드(50 × 20 × 2) — 최소 시드는 예수금이 아니라 시작 금액으로 본다
        StrategyDetail result = register(infinite().deposit("1500").holdings(BigDecimal.TEN).avgPrice(new BigDecimal("45.50")));

        assertThat(savedCycle().startAmount()).isEqualByComparingTo("2000.00");
        assertThat(savedCycle().openAmount()).isEqualByComparingTo("2000.00");
        assertBootstrapPosition("1500", "10", "45.50", "50.00");
        assertThat(saved(cyclePositionStore, CyclePositionInfiniteDetail.class).isReverseMode()).isFalse();
        assertThat(result.currentHoldings()).isEqualTo(10);
        assertThat(((KindDetail.Infinite) result.kind()).currentRound()).isNotNull(); // 등록 응답도 조회 경로처럼 중간 시작 회차를 계산한다
    }

    @Test
    @DisplayName("PRIVACY 중간 시작 — 시장가 평가로 시작하고 INFINITE 상세는 저장하지 않는다")
    void register_privacy_bootstrap() {
        stubPersistence();
        when(marketData.requireLatestClose(StrategyTicker.SOXL)).thenReturn(new BigDecimal("100.00"));

        StrategyDetail result = register(StrategyCommands.register(StrategyType.PRIVACY).deposit("200")
                .holdings(BigDecimal.valueOf(20)).avgPrice(new BigDecimal("95.00")));

        assertThat(savedCycle().startAmount()).isEqualByComparingTo("2200.00");
        assertThat(savedCycle().openAmount()).isEqualByComparingTo("2200.00");
        assertBootstrapPosition("200", "20", "95.00", "100.00");
        verify(cyclePositionStore, never()).saveInfiniteDetail(any());
        assertThat(result.currentHoldings()).isEqualTo(20);
        assertThat(result.kind()).isInstanceOf(KindDetail.None.class); // 조회 경로와 같이 PRIVACY는 분할 수를 싣지 않는다
    }

    @ParameterizedTest(name = "초기 V 입력 {0} → V {1}")
    @CsvSource(nullValues = "-", value = {"-, 600.00", "99999, 99999"})
    @DisplayName("VR 중간 시작 — V는 입력값, 없으면 전일종가 × 보유이고 포지션·시작 금액은 V 입력과 무관하게 시장가 기준이다")
    void register_vr_bootstrap(BigDecimal vrValue, BigDecimal expectedValue) {
        stubPersistence();
        when(marketData.requireLatestClose(StrategyTicker.TQQQ)).thenReturn(new BigDecimal("120"));

        StrategyDetail result = register(vr().deposit("1000").holdings(BigDecimal.valueOf(5)).avgPrice(new BigDecimal("100")).vrValue(vrValue));

        verify(vrStrategyDetailService).saveInitialCycleDetail(eq(CYCLE_ID), eq(expectedValue), any());
        assertThat(savedCycle().startAmount()).isEqualByComparingTo("1600.00"); // 1000 + 120 × 5
        assertThat(savedCycle().openAmount()).isEqualByComparingTo("1600.00");
        assertBootstrapPosition("1000", "5", "100", "120");
        assertThat(result.initialDeposit()).isEqualByComparingTo("1000.00");
        verify(marketData, times(1)).requireLatestClose(any());
    }

    @Test
    @DisplayName("DCA 중간 시작 — 시세 없이 시작 금액을 예수금 + 투입 원가(평단 × 보유)로 둔다")
    void register_dca_bootstrap() {
        stubPersistence();
        stubUsCalendar();

        StrategyDetail result = register(dca().deposit("1000.50").holdings(BigDecimal.TEN).avgPrice(new BigDecimal("40")).dcaConfig(dcaRules(null)));

        assertThat(savedCycle().startAmount()).isEqualByComparingTo("1400.50");
        assertBootstrapPosition("1000.50", "10", "40", null);
        assertThat(result.currentHoldings()).isEqualTo(10);
        assertThat(result.initialDeposit()).isEqualByComparingTo("1400.50"); // DCA 응답은 사이클 시작 금액
        verifyNoInteractions(marginPort, marketData);
    }

    private void assertBootstrapPosition(String deposit, String holdings, String avgPrice, String closingPrice) {
        CyclePosition position = savedPosition();
        assertThat(position.deposit()).isEqualByComparingTo(deposit);
        assertThat(position.holdings()).isEqualByComparingTo(holdings);
        assertThat(position.avgPrice()).isEqualByComparingTo(avgPrice);
        if (closingPrice == null) assertThat(position.closingPrice()).isNull();
        else assertThat(position.closingPrice()).isEqualByComparingTo(closingPrice);
    }

    @ParameterizedTest
    @EnumSource(value = StrategyType.class, names = {"INFINITE", "PRIVACY", "VR"})
    @DisplayName("중간 시작의 전일종가 조회가 실패하면 저장하지 않고 502 예외로 감싸 던진다")
    void register_bootstrap_priceFailure_rejected(StrategyType type) {
        when(marketData.requireLatestClose(any())).thenThrow(new RuntimeException("증권사 API 조회 실패"));

        assertThatThrownBy(() -> register(validCommand(type).holdings(BigDecimal.TEN).avgPrice(new BigDecimal("45.50"))))
                .isExactlyInstanceOf(BrokerCallFailedException.class);
        verifyNothingSaved();
    }

    // --- 시작예정일 ---

    @Test
    @DisplayName("시작예정일은 사이클 시작일이 되고, 생략하면 오늘(KST)이다")
    void register_scheduledStartDate() {
        stubPersistence();
        StrategyDetail detail = register(infinite().scheduledStartDate(TODAY.plusDays(3)));
        assertThat(savedCycle().startDate()).isEqualTo(TODAY.plusDays(3));
        assertThat(detail.startDate()).isEqualTo(TODAY.plusDays(3));

        clearInvocations(strategyCycleStore, cyclePositionStore, strategyStore);
        register(StrategyCommands.register(StrategyType.PRIVACY));
        assertThat(savedCycle().startDate()).isEqualTo(TODAY);
    }

    // --- 그날 밤 개장 안내 ---

    // 시작일(1/6) 밤 세션 = KST 거래일 1/7. FIXED = 1/6 12:00 KST라 개장 시각을 그 앞뒤로 옮겨 경계를 본다
    @ParameterizedTest(name = "{0} 개장 {1}초 뒤 → {2}")
    @CsvSource({
            "INFINITE, 1,  false", // 개장 전 등록
            "INFINITE, 0,  true",  // 개장 시각 — 배치가 이미 대상을 확정했다
            "VR,       -1, true",
            "PRIVACY,  -1, false", // 장 시작 주문이 없다
    })
    void register_그날_밤_개장_뒤면_장_시작_주문을_놓쳤다고_답한다(StrategyType type, long openAfterSeconds, boolean missed) {
        stubPersistence();
        openSession(LocalDate.of(2026, 1, 7), openAfterSeconds);

        assertThat(register(openBatchCommand(type)).todayOpenBatchMissed()).isEqualTo(missed);
    }

    // 자정 뒤에 등록하면 진행 중인 세션은 시작일 전날 밤 것이다 — 시작일 밤 개장은 아직 오지 않았다
    @Test
    void register_진행_중인_전날_밤_세션은_놓친_것으로_보지_않는다() {
        stubPersistence();
        openSession(LocalDate.of(2026, 1, 6), -3_600);
        openSession(LocalDate.of(2026, 1, 7), 36_000);

        assertThat(register(openBatchCommand(StrategyType.INFINITE)).todayOpenBatchMissed()).isFalse();
    }

    // 예전에는 요일과 고정 시각표만 봐 평일 휴장일 저녁에도 놓쳤다고 답했다
    @Test
    void register_그날_밤이_휴장이거나_세션을_읽지_못하면_놓치지_않은_것으로_답한다() {
        stubPersistence();
        openSession(LocalDate.of(2026, 1, 8), 86_400); // 1/7은 세션 없음 — 다음 세션은 아직 전
        assertThat(register(openBatchCommand(StrategyType.INFINITE)).todayOpenBatchMissed()).isFalse();

        clearInvocations(strategyStore, strategyCycleStore, cyclePositionStore);
        when(marketCalendarPort.findSession(any())).thenThrow(new IllegalStateException("시장 세션 미적재"));
        assertThat(register(openBatchCommand(StrategyType.INFINITE)).todayOpenBatchMissed()).isFalse();
    }

    private void openSession(LocalDate tradeDate, long openAfterSeconds) {
        Instant openAt = FIXED.instant().plusSeconds(openAfterSeconds);
        lenient().when(marketCalendarPort.findSession(tradeDate)).thenReturn(Optional.of(new MarketSessionTimes(openAt, openAt.plusSeconds(23_400))));
    }

    private static StrategyCommands.Register openBatchCommand(StrategyType type) {
        return type == StrategyType.VR ? validCommand(type).recurringAmount(0).vrValue("3000") : validCommand(type);
    }

    // --- 검증 전용(validate) — 등록 경로와 대칭 ---

    // 등록이 던지는 거절 문장과 검증의 fieldError가 같고, 둘 다 저장하지 않는다
    private StrategyValidation assertSymmetric(StrategyCommands.Register command, String expectedField, String expectedDetail) {
        Throwable thrown = catchThrowable(() -> register(command));
        assertThat(thrown).isInstanceOfAny(IllegalArgumentException.class, IllegalStateException.class).hasMessage(expectedDetail);

        StrategyValidation validation = service.validate(USER_ID, ACCOUNT_ID, command.build());

        assertThat(validation.fieldErrors()).containsExactly(new StrategyValidation.FieldError(expectedField, expectedDetail));
        verifyNothingSaved();
        return validation;
    }

    @Test
    @DisplayName("검증: 비활성 유형은 type, 허용값 밖 종목·분할 수는 각 필드에 귀속한다")
    void validate_policyRejections() {
        assertSymmetric(infinite().divisionCount(25), "divisionCount", "허용되지 않는 값(25)입니다.");
        assertSymmetric(dca().ticker(StrategyTicker.SOXL), "ticker", "허용되지 않는 값(SOXL)입니다.");

        StrategyCreationSettings s = creationSettings(StrategyType.INFINITE);
        when(strategyCreationPolicyPort.find(StrategyType.INFINITE)).thenReturn(Optional.of(
                new StrategyCreationSettings(false, s.ticker(), s.divisionCount(), null, null, null)));
        assertSymmetric(infinite(), "type", "비활성화된 전략 유형은 새로 등록할 수 없습니다.");
    }

    @Test
    @DisplayName("검증: 과거 시작예정일은 scheduledStartDate에 귀속한다")
    void validate_pastScheduledStart() {
        assertSymmetric(vr().deposit("1000").scheduledStartDate(TODAY.minusDays(1)), "scheduledStartDate", "시작예정일은 오늘 이후여야 합니다.");
    }

    @Test
    @DisplayName("검증: 평단가만 있고 수량이 없거나 0이면 initialHoldings에 귀속한다")
    void validate_avgPriceWithoutHoldings() {
        String message = "평단가를 입력하면 수량은 0보다 커야 합니다.";
        assertSymmetric(infinite().avgPrice(new BigDecimal("45.50")), "initialHoldings", message);
        assertSymmetric(infinite().holdings(BigDecimal.ZERO).avgPrice(new BigDecimal("45.50")), "initialHoldings", message);
    }

    @Test
    @DisplayName("검증: 종목 중복(등록 409)은 ticker에 귀속한다")
    void validate_duplicateTicker() {
        when(strategyStore.findByAccountIdAndTicker(ACCOUNT_ID, StrategyTicker.SOXL)).thenReturn(List.of(aStrategy().accountId(ACCOUNT_ID).build()));

        assertSymmetric(infinite(), "ticker", "같은 계좌에 이미 해당 종목 전략이 있습니다.");
    }

    @Test
    @DisplayName("검증: VR 램프 위반은 어긴 필드에 귀속하고 램프 실효값을 파생값으로 준다")
    void validate_vrRamp() {
        VrRampInput ramp = new VrRampInput(15, null, null, 10, null, null, null, null);

        StrategyValidation.Derived derived = assertSymmetric(vr().deposit("1000").vrRamp(ramp), "gMax",
                "VR 전략의 gradient 상한은 초기 gradient 이상이어야 합니다.").derived();

        assertThat(derived.ramp()).isEqualTo(ramp.withDefaults(0));
        assertThat(derived.recurringMode()).isEqualTo(RecurringMode.HOLD);
        assertThat(derived.ticker()).isEqualTo(StrategyTicker.TQQQ);
    }

    @Test
    @DisplayName("검증: VR 인출식 최소 자산 미달은 필드 없이 거절하고 필요 자산을 파생값으로 준다")
    void validate_vrWithdrawalShortfall() {
        StrategyValidation validation = assertSymmetric(vr().deposit("1000").intervalWeeks(4).recurringAmount(-100), null,
                "인출식 VR 전략의 초기 자산은 10000.00 이상이어야 합니다.");

        assertThat(validation.derived().requiredWithdrawalAssets()).isEqualByComparingTo("10000.00");
    }

    @Test
    @DisplayName("검증: INFINITE 최소 시드 미만은 initialDeposit에 귀속한다")
    void validate_infiniteBelowMinSeed() {
        when(marketData.requireLatestClose(StrategyTicker.SOXL)).thenReturn(new BigDecimal("60"));

        assertSymmetric(infinite().deposit("2399.99"), "initialDeposit", "최소 투자금 $2,400.00 이상이 필요합니다.");
    }

    @Test
    @DisplayName("검증: 중간 시작의 전일종가 조회 실패(등록 502)는 같은 문장을 필드 없이 돌려준다")
    void validate_bootstrapPriceFailure() {
        when(marketData.requireLatestClose(StrategyTicker.SOXL)).thenThrow(new IllegalStateException("종가 없음"));

        assertSymmetric(infinite().holdings(BigDecimal.TEN).avgPrice(new BigDecimal("45.50")), null,
                "증권사 API 조회에 실패했습니다. 잠시 후 다시 시도할 수 있습니다.");
    }

    @Test
    @DisplayName("검증: 통과하면 해석된 기본값·시드 미리보기를 파생값으로 주고 저장하지 않는다")
    void validate_valid_returnsDerived() {
        when(marketData.requireLatestClose(StrategyTicker.SOXL)).thenReturn(new BigDecimal("60"));

        StrategyValidation validation = service.validate(USER_ID, ACCOUNT_ID, infinite().deposit("2400").build()); // 최소 시드와 같은 금액

        assertThat(validation.fieldErrors()).isEmpty();
        assertThat(validation.derived().ticker()).isEqualTo(StrategyTicker.SOXL);
        assertThat(validation.derived().divisionCount()).isEqualTo(StrategyDefaults.DEFAULT_DIVISION_COUNT);
        assertThat(validation.derived().basePrice()).isEqualByComparingTo("60");
        assertThat(validation.derived().minSeed()).isEqualByComparingTo("2400");
        verifyNothingSaved();
    }

    @Test
    @DisplayName("검증: 계좌 소유권 실패는 fieldError가 아니라 등록과 같은 예외로 전파한다")
    void validate_notOwner_propagates() {
        when(accountPort.requireOwnedAccount(ACCOUNT_ID, USER_ID)).thenThrow(new SecurityException("계좌에 대한 접근 권한이 없습니다."));

        assertThatThrownBy(() -> register(infinite())).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> service.validate(USER_ID, ACCOUNT_ID, infinite().build())).isInstanceOf(SecurityException.class);
    }

    // --- 주식분할 ---

    @Test
    @DisplayName("분할 전후에는 보유를 입력한 등록만 시세 조회 전에 거절하고, 보유 0 등록은 허용한다")
    void register_duringSplitWindow_rejectsOnlyWithHoldings() {
        org.mockito.Mockito.doThrow(new IllegalStateException("분할 거절")).when(splitGuard).requireRegistrable(StrategyTicker.SOXL);
        StrategyCommands.Register withHoldings = infinite().deposit("100000").holdings(BigDecimal.TEN).avgPrice(new BigDecimal("20.00"));

        assertThatThrownBy(() -> register(withHoldings)).isInstanceOf(IllegalStateException.class).hasMessage("분할 거절");
        verifyNothingSaved();
        verifyNoInteractions(marketData);
        assertThat(service.validate(USER_ID, ACCOUNT_ID, withHoldings.build()).fieldErrors())
                .extracting(StrategyValidation.FieldError::detail).containsExactly("분할 거절");

        stubPersistence();
        register(infinite().deposit("100000"));
        assertThat(savedPosition().holdings()).isZero();
    }
}
