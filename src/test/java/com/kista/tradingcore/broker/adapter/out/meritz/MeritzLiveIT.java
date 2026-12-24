package com.kista.tradingcore.broker.adapter.out.meritz;

import com.kista.tradingcore.broker.domain.model.BrokerApiException;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.broker.adapter.out.internal.DbTokenCoordinator;
import com.kista.tradingcore.broker.adapter.out.persistence.BrokerTokenStore;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.broker.domain.model.CancelInstruction;
import com.kista.tradingcore.broker.domain.model.OrderInstruction;
import com.kista.tradingcore.broker.domain.model.OrderResult;
import com.kista.tradingcore.broker.domain.model.meritz.MeritzApiException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

// 메리츠 실 API 검증 — 메리츠는 모의 서버가 없어 운영 API를 실계좌로 호출한다. 환경변수 없으면 건너뜀(비밀값은 출력 금지)
// 조회: MERITZ_APP_KEY·MERITZ_APP_SECRET / 주문: 추가로 MERITZ_LIVE_ORDER=1 (LOC 취소 불가 구간인 마감 10분 전 이후 실행 금지)
// 거절 코드 실측: MERITZ_LIVE_REJECT=1(미보유 매도)·MERITZ_LIVE_REJECT_BUY=1(주문가능 금액 초과 매수) — 정규장에 실행
@Tag("integration")
@EnabledIfEnvironmentVariable(named = "MERITZ_APP_KEY", matches = ".+")
class MeritzLiveIT {

    private static final StrategyTicker TICKER = StrategyTicker.SOXL;
    private static final long POLL_TIMEOUT_MILLIS = 10_000;

    private BrokerAccountRef account;
    private MeritzAuthApi authApi;
    private static final java.time.Clock CLOCK = java.time.Clock.system(com.kista.shared.platform.time.TimeZones.KST); // 실계좌 라이브 — 시스템 시계
    private MeritzHttpClient http;
    private MeritzTradingApi trading;
    private MeritzOrderApi orders;
    private MeritzPriceApi prices;

    @BeforeEach
    void setUp() {
        String appKey = System.getenv("MERITZ_APP_KEY");
        String secret = System.getenv("MERITZ_APP_SECRET");
        // 메모리 토큰 캐시 — DB 없이 DbTokenCoordinator 재사용
        BrokerTokenStore cache = new InMemoryTokenCache();
        RestClient rest = new MeritzConfig().meritzRestClient("https://openapi.imeritz.com:9443");
        JsonMapper mapper = JsonMapper.builder().build();
        authApi = new MeritzAuthApi(rest, mapper, new DbTokenCoordinator(cache, CLOCK), CLOCK);
        http = new MeritzHttpClient(rest, authApi, mapper, new SimpleMeterRegistry());
        MeritzExchangeRegistry registry = new MeritzExchangeRegistry();
        trading = new MeritzTradingApi(http);
        orders = new MeritzOrderApi(http, registry, CLOCK);
        prices = new MeritzPriceApi(http, registry);
        account = new BrokerAccountRef(UUID.randomUUID(), appKey, secret, null, null, Broker.MERITZ);
    }

    @Test
    void read_capabilities_work() {
        String appKey = account.appKey();
        String secret = account.secretKey();
        authApi.verifyCredentials(appKey, secret);
        authApi.verifyAccount(appKey, secret, null);

        BigDecimal price = price(TICKER);
        assertThat(price).isPositive();

        var sellable = trading.getSellableQuantity(TICKER, account);
        var buyable = trading.getUsdBuyableAmount(account);
        var present = trading.getPresentBalance(account);
        LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
        var executions = trading.getExecutions(today.minusDays(30), today, TICKER, account);
        assertThat(sellable).isNotNull();
        assertThat(buyable).isNotNull();
        assertThat(present).isNotNull();
        assertThat(executions).isNotEmpty(); // 실계좌에 체결 이력이 있다 — 비면 조회 결함

        System.out.printf("[MeritzLive] price=%s sellable=%d buyable=%s executions30d=%d%n",
                price, sellable.quantity(), buyable, executions.size());
    }

    // 계좌 증권사 현재가 단건 조회
    private BigDecimal price(StrategyTicker ticker) {
        return prices.currentPrices(account, List.of(ticker)).get(ticker);
    }

    @Test
    void place_and_cancel_one_share_far_loc() throws InterruptedException {
        placeAndCancel(OrderType.LOC);
    }

    @Test
    void place_and_cancel_one_share_far_limit() throws InterruptedException {
        placeAndCancel(OrderType.LIMIT);
    }

    // 미보유 QLD 1주 매도(현재가 2배 지정가 — 접수돼도 체결 불가) → 거절 rsp_cd 실측. 접수되면 즉시 취소 후 실패 (MERITZ_LIVE_REJECT=1)
    @Test
    void sell_unheld_ticker_reports_rejection_code() {
        assumeTrue("1".equals(System.getenv("MERITZ_LIVE_REJECT")));
        StrategyTicker unheld = StrategyTicker.QLD;
        BigDecimal farPrice = price(unheld).multiply(new BigDecimal("2")).setScale(2, RoundingMode.HALF_UP);
        expectRejection(new OrderInstruction(unheld, OrderDirection.SELL, OrderType.LIMIT, 1, farPrice), "미보유 매도");
    }

    // 주문가능 USD의 2배 금액 매수(현재가 절반 지정가 — 접수돼도 체결 불가) → 예수금 부족 거절 rsp_cd 실측. 접수되면 즉시 취소 후 실패 (MERITZ_LIVE_REJECT_BUY=1)
    @Test
    void buy_over_buyable_amount_reports_rejection_code() {
        assumeTrue("1".equals(System.getenv("MERITZ_LIVE_REJECT_BUY")));
        BigDecimal buyable = trading.getUsdBuyableAmount(account);
        BigDecimal farPrice = price(TICKER).multiply(new BigDecimal("0.5")).setScale(2, RoundingMode.HALF_UP);
        // 주문 금액 = 주문가능 금액 × 2 이상, 최소 1주
        int quantity = Math.max(1, buyable.multiply(new BigDecimal("2")).divide(farPrice, 0, RoundingMode.CEILING).intValueExact());
        System.out.printf("[MeritzLive] 초과 매수 시도 buyable=%s price=%s quantity=%d%n", buyable, farPrice, quantity);
        expectRejection(new OrderInstruction(TICKER, OrderDirection.BUY, OrderType.LIMIT, quantity, farPrice), "초과 매수");
    }

    // 접수 거절 실측 — 확정 거절만 정상 종료. 접수되면 취소(취소 실패는 삼키지 않고 전파) 후 실패
    private void expectRejection(OrderInstruction instruction, String label) {
        OrderResult placed;
        try {
            placed = orders.place(instruction, account);
        } catch (MeritzApiException e) {
            // 결과 불명(rejected=false)은 접수됐을 수 있어 실측값으로 보지 않는다 — 증권사 앱에서 수동 확인
            assertThat(BrokerApiException.isRejection(e)).as(label + " 확정 거절 아님(접수 여부 수동 확인): " + e.getMessage()).isTrue();
            System.out.printf("[MeritzLive] %s 거절 insufficientFunds=%s msg=%s%n", label, e.isInsufficientFunds(), e.getMessage());
            return;
        }
        orders.cancel(new CancelInstruction(instruction.ticker(), placed.externalOrderId()), account);
        throw new AssertionError(label + " 주문이 접수됨 — 취소함: " + placed.externalOrderId());
    }

    // 현재가 절반 1주 매수 → 당일 목록 반영 대기 → 취소 → 취소 가능 수량 0 확인 (체결 불가 가격)
    private void placeAndCancel(OrderType type) throws InterruptedException {
        assumeTrue("1".equals(System.getenv("MERITZ_LIVE_ORDER")));
        BigDecimal farPrice = price(TICKER).multiply(new BigDecimal("0.5")).setScale(2, RoundingMode.HALF_UP);
        long start = System.currentTimeMillis();
        OrderResult placed = orders.place(new OrderInstruction(TICKER, OrderDirection.BUY, type, 1, farPrice), account);
        String orderNo = placed.externalOrderId();
        long placedMs = System.currentTimeMillis() - start;
        try {
            MeritzOrderApi.OrderRow row = pollRow(orderNo, false);
            assertThat(row).as("당일 목록 반영").isNotNull();
            long listedMs = System.currentTimeMillis() - start;
            System.out.printf("[MeritzLive] %s place=%dms listed=%dms ordered=%s cancelable=%s aspr=%s%n",
                    type, placedMs, listedMs, row.todayOrdered(), row.todayCancelable(), row.asprType());
        } finally {
            // 접수 성공 후엔 어떤 경우에도 취소 시도
            orders.cancel(new CancelInstruction(TICKER, orderNo), account);
        }
        long cancelStart = System.currentTimeMillis();
        MeritzOrderApi.OrderRow after = pollRow(orderNo, true);
        assertThat(after).as("취소 후 당일 목록").isNotNull();
        // 필드 누락을 0으로 취급하지 않는다 — 값이 있어야 하고 그 값이 0이어야 한다
        assertThat(after.todayCancelable()).as("취소 가능 수량 필드").isNotBlank();
        assertThat(MeritzResponse.wholeQuantity(after.todayCancelable())).isZero();
        System.out.printf("[MeritzLive] %s cancelReflected=%dms%n", type, System.currentTimeMillis() - cancelStart);
    }

    // 당일 목록에서 주문번호 행을 찾는다 — cancelledOnly면 취소 가능 수량 필드가 존재하고 0이 될 때까지 대기(누락은 미반영으로 계속 대기). 없으면 마지막 관측 행(또는 null)
    private MeritzOrderApi.OrderRow pollRow(String orderNo, boolean cancelledOnly) throws InterruptedException {
        MultiValueMap<String, String> params = new LinkedMultiValueMap<>();
        params.add("cntg_cls_code", "0");
        params.add("seln_byov_clcd", "0");
        long deadline = System.currentTimeMillis() + POLL_TIMEOUT_MILLIS;
        MeritzOrderApi.OrderRow last = null;
        do {
            for (MeritzOrderApi.OrderRow r : http.getAllPages("/trading/v1/overseas/orders/today", account, params, MeritzOrderApi.OrderRow.class)) {
                if (r.orderNo() != null && new BigDecimal(r.orderNo().trim()).compareTo(new BigDecimal(orderNo)) == 0) last = r;
            }
            if (last != null && (!cancelledOnly || cancelReflected(last))) return last;
            Thread.sleep(500);
        } while (System.currentTimeMillis() < deadline);
        return last;
    }

    // 취소 반영 — 취소 가능 수량 필드가 있고 값이 0 (누락은 반영 아님)
    private static boolean cancelReflected(MeritzOrderApi.OrderRow r) {
        String q = r.todayCancelable();
        return q != null && !q.isBlank() && MeritzResponse.wholeQuantity(q) == 0;
    }

    // DB를 쓰지 않는 메모리 토큰 저장소 — repository가 null이라 DbTokenCoordinator가 부르는 메서드는 모두 override한다
    private static final class InMemoryTokenCache extends BrokerTokenStore {
        private record Entry(String token, OffsetDateTime expiresAt) {}
        private final ConcurrentMap<UUID, Entry> store = new ConcurrentHashMap<>();

        InMemoryTokenCache() {
            super(null);
        }

        @Override
        public Optional<String> findValidToken(UUID accountId, OffsetDateTime threshold) {
            return Optional.ofNullable(store.get(accountId)).filter(e -> e.expiresAt().isAfter(threshold)).map(Entry::token);
        }

        @Override
        public void saveToken(UUID accountId, String accessToken, OffsetDateTime expiresAt) {
            store.put(accountId, new Entry(accessToken, expiresAt));
        }

        @Override
        public void invalidateToken(UUID accountId, String rejectedAccessToken, OffsetDateTime invalidatedAt) {
            store.computeIfPresent(accountId, (k, e) -> e.token().equals(rejectedAccessToken) ? null : e);
        }
    }
}
