package com.kista.tradingcore.support;

import com.kista.shared.kernel.StrategyDefaults;
import com.kista.tradingcore.trading.domain.model.RecurringMode;
import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import com.kista.tradingcore.trading.domain.model.StrategyFieldSettings;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.DcaFrequency;
import com.kista.shared.kernel.DcaShortfallPolicy;
import com.kista.shared.kernel.DcaSizingType;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.matching.domain.model.DcaCondition;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.DcaSizing;
import com.kista.tradingcore.matching.domain.model.DcaStrategyConfig;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// 테스트 공용 도메인 fixture — Strategy·StrategyCycle·CyclePosition·Order·Account·TradingUserProfile record 필드 변경 시 이 파일만 수정
// 생성자 직접 호출은 TestFixtureConstructorTest가 막는다. 빌더 기본값: id류는 매번 새 UUID, 나머지는 각 빌더 필드 주석
public final class TradingFixtures {

    private TradingFixtures() {}

    // 자동 시작 + 재투자 0%(시작 금액 유지, 수익은 미배정 현금) — 프로덕션 상수가 없는 테스트 전용 정책
    public static final CycleRestartPolicy REINVEST_NONE = new CycleRestartPolicy(true, 0);

    // 계좌당 활성 종목 유니크 인덱스 때문에 전략마다 다른 종목이 필요한 영속 테스트용 — 테스트 인스턴스마다 new로 0부터, 이미 쓴 종목은 제외
    public static final class TickerSequence {
        private final List<StrategyTicker> candidates;
        private int seq;

        public TickerSequence(StrategyTicker... excluded) {
            candidates = Arrays.stream(StrategyTicker.values()).filter(t -> !List.of(excluded).contains(t)).toList();
        }

        public StrategyTicker next() {
            return candidates.get(seq++ % candidates.size());
        }
    }

    // trading 테스트용 TradingUserProfile — 잔고검증 ON, 알림 전부 기본값(미설정=활성)
    public static TradingUserProfile tradingUserProfile(UUID userId) {
        return new TradingUserProfile(userId, Map.of(), null, null);
    }

    // 기본 주식 계좌(TOSS, brokerAccountCode 없음 — accountNo/appKey/secretKey 기본값 고정)
    public static Account stockAccount(UUID id, UUID userId) {
        return anAccount().id(id).userId(userId).build();
    }

    // 기본 Toss 계좌 (accountNo/appKey/secretKey/brokerAccountCode 기본값 고정)
    public static Account tossAccount(UUID id, UUID userId) {
        return anAccount().id(id).userId(userId).accountNo("123-45-678901").brokerAccountCode("1").build();
    }

    public static AccountBuilder anAccount() {
        return new AccountBuilder();
    }

    public static StrategyBuilder aStrategy() {
        return new StrategyBuilder();
    }

    public static StrategyCycleBuilder aStrategyCycle() {
        return new StrategyCycleBuilder();
    }

    public static CyclePositionBuilder aCyclePosition() {
        return new CyclePositionBuilder();
    }

    public static OrderBuilder anOrder() {
        return new OrderBuilder();
    }

    // 배치 경로용 주식 계좌 투영 — stockAccount와 동일 값
    public static TradingAccount tradingAccount(UUID id, UUID userId) {
        return TradingAccount.from(stockAccount(id, userId));
    }

    // 배치 경로용 Toss 계좌 투영 — tossAccount와 동일 값
    public static TradingAccount tossTradingAccount(UUID id, UUID userId) {
        return TradingAccount.from(tossAccount(id, userId));
    }

    // 주식 DCA 규칙 — 매일·고정 금액·PARTIAL(기존 단일 규칙 동작과 같은 부족 처리)
    public static DcaRule stockDcaRule(String ruleKey, OrderDirection direction, String amount, OrderType orderType,
                                       DcaCondition... conditions) {
        return new DcaRule(ruleKey, direction, DcaFrequency.DAILY, null, null, orderType,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal(amount), null), DcaShortfallPolicy.PARTIAL, List.of(conditions));
    }

    public static DcaStrategyConfig dcaConfig(DcaRule... rules) {
        return new DcaStrategyConfig(List.of(rules));
    }

    // 신규 전략 생성 정책 — 런타임 기본값과 같은 필드 정책에 유형은 모두 활성(DCA의 운영 기본값은 비활성)
    public static StrategyCreationSettings creationSettings(StrategyType type) {
        return switch (type) {
            case INFINITE -> new StrategyCreationSettings(true,
                    new StrategyFieldSettings<>(true, List.of(StrategyTicker.values()), StrategyTicker.SOXL),
                    new StrategyFieldSettings<>(true, List.of(20, 30, 40), StrategyDefaults.DEFAULT_DIVISION_COUNT),
                    null, null, null);
            case PRIVACY -> new StrategyCreationSettings(true,
                    new StrategyFieldSettings<>(false, List.of(StrategyTicker.SOXL), StrategyTicker.SOXL),
                    null, null, null, null);
            case VR -> new StrategyCreationSettings(true,
                    new StrategyFieldSettings<>(false, List.of(StrategyTicker.TQQQ), StrategyTicker.TQQQ),
                    null,
                    new StrategyFieldSettings<>(true, List.of(RecurringMode.values()), RecurringMode.HOLD),
                    new StrategyFieldSettings<>(true,
                            List.of(BigDecimal.valueOf(10), BigDecimal.valueOf(15), BigDecimal.valueOf(20)), BigDecimal.valueOf(15)),
                    new StrategyFieldSettings<>(true, List.of(1, 2, 4), 2));
            case DCA -> new StrategyCreationSettings(true,
                    new StrategyFieldSettings<>(true, List.of(StrategyTicker.UPRO, StrategyTicker.QLD), StrategyTicker.UPRO),
                    null, null, null, null);
        };
    }

    // Account 빌더 — 기본값은 stockAccount와 같다
    public static final class AccountBuilder {
        private UUID id = UUID.randomUUID();
        private UUID userId = UUID.randomUUID();
        private String nickname = "테스트계좌";
        private String accountNo = "74420614";
        private String appKey = "key";
        private String secretKey = "secret";
        private String brokerAccountCode;   // 기본 null
        private Broker broker = Broker.TOSS;
        private Instant createdAt;          // 기본 null
        private Instant apiKeyExpiresAt;    // 기본 null

        private AccountBuilder() {}

        public AccountBuilder id(UUID v) { id = v; return this; }
        public AccountBuilder userId(UUID v) { userId = v; return this; }
        public AccountBuilder nickname(String v) { nickname = v; return this; }
        public AccountBuilder accountNo(String v) { accountNo = v; return this; }
        public AccountBuilder appKey(String v) { appKey = v; return this; }
        public AccountBuilder secretKey(String v) { secretKey = v; return this; }
        public AccountBuilder brokerAccountCode(String v) { brokerAccountCode = v; return this; }
        public AccountBuilder broker(Broker v) { broker = v; return this; }
        public AccountBuilder createdAt(Instant v) { createdAt = v; return this; }
        public AccountBuilder apiKeyExpiresAt(Instant v) { apiKeyExpiresAt = v; return this; }

        public Account build() {
            return new Account(id, userId, nickname, accountNo, appKey, secretKey, brokerAccountCode, broker, createdAt, apiKeyExpiresAt);
        }
    }

    // Strategy 빌더 — 기본 INFINITE·ACTIVE·SOXL·STOP(연속 안 함)
    public static final class StrategyBuilder {
        private UUID id = UUID.randomUUID();
        private UUID accountId = UUID.randomUUID();
        private StrategyType type = StrategyType.INFINITE;
        private StrategyStatus status = StrategyStatus.ACTIVE;
        private StrategyTicker ticker = StrategyTicker.SOXL;
        private CycleRestartPolicy cycleRestart = CycleRestartPolicy.STOP;

        private StrategyBuilder() {}

        public StrategyBuilder id(UUID v) { id = v; return this; }
        public StrategyBuilder accountId(UUID v) { accountId = v; return this; }
        public StrategyBuilder type(StrategyType v) { type = v; return this; }
        public StrategyBuilder status(StrategyStatus v) { status = v; return this; }
        public StrategyBuilder ticker(StrategyTicker v) { ticker = v; return this; }
        public StrategyBuilder cycleRestart(CycleRestartPolicy v) { cycleRestart = v; return this; }

        public Strategy build() {
            return new Strategy(id, accountId, type, status, ticker, cycleRestart);
        }
    }

    // StrategyCycle 빌더 — openAmount를 지정하지 않으면 편의 생성자처럼 startAmount를 따른다(명시 null은 null)
    public static final class StrategyCycleBuilder {
        private UUID id = UUID.randomUUID();
        private UUID strategyId = UUID.randomUUID();
        private UUID strategyVersionId;     // 기본 null
        private BigDecimal startAmount;     // 기본 null
        private BigDecimal openAmount;      // openAmountSet=false면 startAmount
        private boolean openAmountSet;      // openAmount를 명시했는지
        private BigDecimal endAmount;       // 기본 null
        private LocalDate startDate;        // 기본 null
        private LocalDate endDate;          // 기본 null
        private Instant createdAt;          // 기본 null

        private StrategyCycleBuilder() {}

        public StrategyCycleBuilder id(UUID v) { id = v; return this; }
        public StrategyCycleBuilder strategyId(UUID v) { strategyId = v; return this; }
        public StrategyCycleBuilder strategyVersionId(UUID v) { strategyVersionId = v; return this; }
        public StrategyCycleBuilder startAmount(BigDecimal v) { startAmount = v; return this; }
        public StrategyCycleBuilder openAmount(BigDecimal v) { openAmount = v; openAmountSet = true; return this; }
        public StrategyCycleBuilder endAmount(BigDecimal v) { endAmount = v; return this; }
        public StrategyCycleBuilder startDate(LocalDate v) { startDate = v; return this; }
        public StrategyCycleBuilder endDate(LocalDate v) { endDate = v; return this; }
        public StrategyCycleBuilder createdAt(Instant v) { createdAt = v; return this; }

        public StrategyCycle build() {
            return new StrategyCycle(id, strategyId, strategyVersionId, startAmount, openAmountSet ? openAmount : startAmount,
                    endAmount, startDate, endDate, createdAt);
        }
    }

    // CyclePosition 빌더 — id·strategyCycleId 외 기본 null
    public static final class CyclePositionBuilder {
        private UUID id = UUID.randomUUID();
        private UUID strategyCycleId = UUID.randomUUID();
        private BigDecimal deposit;         // 기본 null
        private BigDecimal closingPrice;    // 기본 null
        private BigDecimal avgPrice;        // 기본 null
        private BigDecimal holdings;        // 기본 null
        private Instant createdAt;          // 기본 null

        private CyclePositionBuilder() {}

        public CyclePositionBuilder id(UUID v) { id = v; return this; }
        public CyclePositionBuilder strategyCycleId(UUID v) { strategyCycleId = v; return this; }
        public CyclePositionBuilder deposit(BigDecimal v) { deposit = v; return this; }
        public CyclePositionBuilder closingPrice(BigDecimal v) { closingPrice = v; return this; }
        public CyclePositionBuilder avgPrice(BigDecimal v) { avgPrice = v; return this; }
        public CyclePositionBuilder holdings(BigDecimal v) { holdings = v; return this; }
        public CyclePositionBuilder createdAt(Instant v) { createdAt = v; return this; }

        public CyclePosition build() {
            return new CyclePosition(id, strategyCycleId, deposit, closingPrice, avgPrice, holdings, createdAt);
        }
    }

    // Order 빌더 — 기본 SOXL·LOC·AT_CLOSE·BUY·PLANNED, orderLeg null은 생성자가 UNKNOWN으로 바꾼다
    public static final class OrderBuilder {
        private UUID id = UUID.randomUUID();
        private UUID accountId = UUID.randomUUID();
        private UUID strategyCycleId = UUID.randomUUID();
        private LocalDate tradeDate;            // 기본 null
        private StrategyTicker ticker = StrategyTicker.SOXL;
        private OrderType orderType = OrderType.LOC;
        private OrderTiming timing = OrderTiming.AT_CLOSE;
        private OrderDirection direction = OrderDirection.BUY;
        private String orderLeg;                // 기본 null(UNKNOWN)
        private BigDecimal quantity;            // 기본 null
        private BigDecimal price;               // 기본 null
        private OrderStatus status = OrderStatus.PLANNED;
        private String externalOrderId;         // 기본 null
        private BigDecimal filledQuantity;      // 기본 null
        private BigDecimal filledPrice;         // 기본 null

        private OrderBuilder() {}

        public OrderBuilder id(UUID v) { id = v; return this; }
        public OrderBuilder accountId(UUID v) { accountId = v; return this; }
        public OrderBuilder strategyCycleId(UUID v) { strategyCycleId = v; return this; }
        public OrderBuilder tradeDate(LocalDate v) { tradeDate = v; return this; }
        public OrderBuilder ticker(StrategyTicker v) { ticker = v; return this; }
        public OrderBuilder orderType(OrderType v) { orderType = v; return this; }
        public OrderBuilder timing(OrderTiming v) { timing = v; return this; }
        public OrderBuilder direction(OrderDirection v) { direction = v; return this; }
        public OrderBuilder orderLeg(String v) { orderLeg = v; return this; }
        public OrderBuilder quantity(BigDecimal v) { quantity = v; return this; }
        public OrderBuilder price(BigDecimal v) { price = v; return this; }
        public OrderBuilder status(OrderStatus v) { status = v; return this; }
        public OrderBuilder externalOrderId(String v) { externalOrderId = v; return this; }
        public OrderBuilder filledQuantity(BigDecimal v) { filledQuantity = v; return this; }
        public OrderBuilder filledPrice(BigDecimal v) { filledPrice = v; return this; }

        public Order build() {
            return new Order(id, accountId, strategyCycleId, tradeDate, ticker, orderType, timing, direction,
                    orderLeg, quantity, price, status, externalOrderId, filledQuantity, filledPrice);
        }
    }
}
