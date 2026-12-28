package com.kista.tradingcore.broker.adapter.out.meritz;

import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.broker.adapter.out.internal.CallIntervalGate;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.broker.domain.model.Execution;
import com.kista.tradingcore.broker.domain.model.PresentBalanceResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

@ExtendWith(MockitoExtension.class)
class MeritzTradingApiTest {

    private static final String BASE = "https://meritz.test";
    private static final BrokerAccountRef ACCOUNT =
            new BrokerAccountRef(UUID.randomUUID(), "app-key", "secret", null, null, Broker.MERITZ);
    private static final String HOLDINGS = "{\"rsp_cd\":\"5766\",\"data\":[{\"ovrs_stck_symb_iscd\":\"SOXL\",\"rmnd_dqty\":\"417.0000000000\","
            + "\"seln_able_dqty\":\"400.0000000000\",\"avrg_unpr\":\"124.812200\",\"psnt_prc\":\"81.700000\"},"
            + "{\"ovrs_stck_symb_iscd\":\"ZZZZ\",\"rmnd_dqty\":\"3.0000000000\",\"seln_able_dqty\":\"3\",\"avrg_unpr\":\"1\",\"psnt_prc\":\"1\"}]}";
    private static final String ESTIMATE = "{\"rsp_cd\":\"5766\",\"data\":["
            + "{\"crcd\":\"USD\",\"exrt\":\"1325.5000\",\"stnd_deps_camt\":\"6813.2200\",\"oder_crnc_oder_able_camt\":\"3445.0100\"},"
            + "{\"crcd\":\"KRW\",\"exrt\":\"1.0000\",\"stnd_deps_camt\":\"19609.0000\",\"oder_crnc_oder_able_camt\":\"14.0500\"}]}";
    // 결제 전 매수 813.22 — 외화예수금 6813.22, 추정예수금 6000 (임의 값)
    private static final String CURRENCIES = "{\"rsp_cd\":\"5766\",\"data\":[{\"crcd\":\"USD\",\"frcr_amt\":\"6813.220\",\"estm_frcr_amt\":\"6000.000\",\"vltn_exrt\":\"1325.5000\"}]}";
    private static final String CURRENCIES_WITHOUT_ESTIMATE = "{\"rsp_cd\":\"5766\",\"data\":[{\"crcd\":\"USD\",\"frcr_amt\":\"6813.220\",\"vltn_exrt\":\"1325.5000\"}]}";

    @Mock MeritzAuthApi authApi;

    private MockRestServiceServer server;
    private MeritzTradingApi api;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
        server = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
        when(authApi.getToken(ACCOUNT)).thenReturn("tok");
        api = new MeritzTradingApi(new MeritzHttpClient(builder.build(), authApi, JsonMapper.builder().build(),
                new CallIntervalGate(0, 20_000), 1));
    }

    private void expect(String path, String body) {
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(BASE + path)))
                .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body(body));
    }

    @Test
    void sellable_quantity_reads_holdings_not_net_sellable_and_zero_when_unheld() {
        expect("/accounts/v1/me/overseas/holdings", HOLDINGS);
        expect("/accounts/v1/me/overseas/holdings", HOLDINGS);

        assertThat(api.getSellableQuantity(StrategyTicker.SOXL, ACCOUNT).quantity()).isEqualTo(417); // seln_able_dqty(400) 아님
        assertThat(api.getSellableQuantity(StrategyTicker.TQQQ, ACCOUNT).quantity()).isZero();
    }

    @Test
    void buyable_amount_sums_usd_and_krw_rows() {
        expect("/trading/v1/overseas/orders/estimate", ESTIMATE);

        // KRW 행의 USD 환산 주문가능금액도 자동 환전으로 매수에 쓰인다
        assertThat(api.getUsdBuyableAmount(ACCOUNT)).isEqualByComparingTo("3459.0600");
    }

    @Test
    void buyable_amount_uses_krw_row_without_usd_row() {
        expect("/trading/v1/overseas/orders/estimate", "{\"rsp_cd\":\"5766\",\"data\":[{\"crcd\":\"KRW\",\"oder_crnc_oder_able_camt\":\"1\"}]}");

        assertThat(api.getUsdBuyableAmount(ACCOUNT)).isEqualByComparingTo("1");
    }

    @Test
    void executions_convert_us_dates_and_filter_filled() {
        String row = "{\"oder_date\":\"20260901\",\"oder_no\":1295619,\"seln_byov_clcd\":\"2\",\"iscd\":\"SOXL.AX\","
                + "\"oder_rctf_cncl_cls_code\":\"0\",\"cntg_dqty\":\"36.0000000000\",\"cntg_crnc_prc\":\"106.04440000\",\"cntg_camt\":\"3817.6000\"}";
        String unfilled = row.replace("36.0000000000", "0").replace("1295619", "1");
        String other = row.replace("\"SOXL.AX\"", "\"TQQQ.OQ\"").replace("1295619", "2");
        String cancel = row.replace("\"oder_rctf_cncl_cls_code\":\"0\"", "\"oder_rctf_cncl_cls_code\":\"2\"").replace("1295619", "3");
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(BASE + "/trading/v1/overseas/orders/history")))
                .andExpect(queryParam("oder_sta_date", "20260901"))
                .andExpect(queryParam("oder_fin_date", "20260901"))
                .andExpect(queryParam("cntg_cls_code", "0"))
                .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"rsp_cd\":\"5766\",\"data\":[" + String.join(",", row, unfilled, other, cancel) + "]}"));

        List<Execution> result = api.getExecutions(LocalDate.of(2026, 9, 2), LocalDate.of(2026, 9, 2), StrategyTicker.SOXL, ACCOUNT);

        assertThat(result).singleElement().satisfies(e -> {
            assertThat(e.tradeDate()).isEqualTo(LocalDate.of(2026, 9, 2));
            assertThat(e.ticker()).isEqualTo(StrategyTicker.SOXL);
            assertThat(e.direction()).isEqualTo(OrderDirection.BUY);
            assertThat(e.quantity()).isEqualTo(36);
            assertThat(e.price()).isEqualByComparingTo("106.04440000");
            assertThat(e.amount()).isEqualByComparingTo("3817.6000");
            assertThat(e.externalOrderId()).isEqualTo("1295619");
        });
    }

    // 스펙: 잔고는 rmnd_clcd(1 일반 / 2 소수 / 3 대출)별 행으로 온다 — 같은 종목이 여러 행일 수 있다
    private static final String SPLIT_HOLDINGS = "{\"rsp_cd\":\"5766\",\"data\":["
            + "{\"rmnd_clcd\":\"2\",\"ovrs_stck_symb_iscd\":\"SOXL\",\"rmnd_dqty\":\"1.5000000000\",\"avrg_unpr\":\"90.000000\",\"psnt_prc\":\"100.000000\"},"
            + "{\"rmnd_clcd\":\"1\",\"ovrs_stck_symb_iscd\":\"SOXL\",\"rmnd_dqty\":\"10.0000000000\",\"avrg_unpr\":\"100.000000\",\"psnt_prc\":\"100.000000\"}]}";

    @Test
    void sellable_quantity_counts_general_rows_only_when_split_by_balance_class() {
        expect("/accounts/v1/me/overseas/holdings", SPLIT_HOLDINGS);

        // 소수 행이 먼저 와도 일반 잔고 10주 — 정수 주문으로 팔 수 있는 수량
        assertThat(api.getSellableQuantity(StrategyTicker.SOXL, ACCOUNT).quantity()).isEqualTo(10);
    }

    @Test
    void present_balance_merges_rows_of_same_symbol() {
        expect("/accounts/v1/me/overseas/holdings", SPLIT_HOLDINGS);
        expect("/accounts/v1/me/overseas/currencies", CURRENCIES);
        expect("/trading/v1/overseas/orders/estimate", ESTIMATE);

        PresentBalanceResult r = api.getPresentBalance(ACCOUNT);

        // 10 + 1.5 = 11.5주 → 정수 11주, 현재가는 값이 있는 첫 행
        assertThat(r.items()).singleElement().satisfies(i -> {
            assertThat(i.holdings()).isEqualTo(11);
            assertThat(i.currentPrice()).isEqualByComparingTo("100");
        });
    }

    @Test
    void present_balance_aggregates_holdings_with_usd_and_krw_deposit() {
        expect("/accounts/v1/me/overseas/holdings", HOLDINGS);
        expect("/accounts/v1/me/overseas/currencies", CURRENCIES);
        expect("/trading/v1/overseas/orders/estimate", ESTIMATE);

        PresentBalanceResult r = api.getPresentBalance(ACCOUNT);

        assertThat(r.items()).singleElement().satisfies(i -> {
            assertThat(i.ticker()).isEqualTo(StrategyTicker.SOXL);
            assertThat(i.holdings()).isEqualTo(417);
        });
        // 평가금 = 417주 × 81.70
        assertThat(r.evaluationUsd()).isEqualByComparingTo("34068.90");
        // USD는 추정예수금(결제 전 매수 대금을 뺀 금액)만, KRW 예수금은 환산하지 않고 원화 그대로
        assertThat(r.depositUsd()).isEqualByComparingTo("6000.00");
        assertThat(r.depositKrw()).isEqualByComparingTo("19609");
    }

    @Test
    void present_balance_keeps_holding_without_current_price() {
        expect("/accounts/v1/me/overseas/holdings", HOLDINGS.replace("81.700000", " "));
        expect("/accounts/v1/me/overseas/currencies", CURRENCIES);
        expect("/trading/v1/overseas/orders/estimate", ESTIMATE);

        PresentBalanceResult r = api.getPresentBalance(ACCOUNT);

        // 현재가가 비어도 조회는 실패하지 않는다 — 보유 수량은 남고 평가금만 비운다
        assertThat(r.items()).singleElement().satisfies(i -> {
            assertThat(i.ticker()).isEqualTo(StrategyTicker.SOXL);
            assertThat(i.holdings()).isEqualTo(417);
            assertThat(i.currentPrice()).isNull();
        });
        assertThat(r.evaluationUsd()).isNull();
        assertThat(r.depositUsd()).isEqualByComparingTo("6000.00");
        assertThat(r.depositKrw()).isEqualByComparingTo("19609");
    }

    @Test
    void present_balance_falls_back_to_settled_deposit_when_estimate_missing() {
        expect("/accounts/v1/me/overseas/holdings", HOLDINGS);
        expect("/accounts/v1/me/overseas/currencies", CURRENCIES_WITHOUT_ESTIMATE);
        expect("/trading/v1/overseas/orders/estimate", ESTIMATE);

        PresentBalanceResult r = api.getPresentBalance(ACCOUNT);

        // 추정예수금이 없으면 외화예수금 — KRW는 섞지 않는다
        assertThat(r.depositUsd()).isEqualByComparingTo("6813.22");
        assertThat(r.depositKrw()).isEqualByComparingTo("19609");
    }

    @Test
    void present_balance_falls_back_to_settled_deposit_when_estimate_blank() {
        expect("/accounts/v1/me/overseas/holdings", HOLDINGS);
        expect("/accounts/v1/me/overseas/currencies", CURRENCIES.replace("6000.000", " "));
        expect("/trading/v1/overseas/orders/estimate", ESTIMATE);

        assertThat(api.getPresentBalance(ACCOUNT).depositUsd()).isEqualByComparingTo("6813.22");
    }

    @Test
    void present_balance_keeps_zero_estimate() {
        expect("/accounts/v1/me/overseas/holdings", HOLDINGS);
        expect("/accounts/v1/me/overseas/currencies", CURRENCIES.replace("6000.000", "0"));
        expect("/trading/v1/overseas/orders/estimate", ESTIMATE);

        // 예수금을 모두 매수에 쓴 경우 — 외화예수금으로 되돌리지 않고 0을 그대로 둔다
        assertThat(api.getPresentBalance(ACCOUNT).depositUsd()).isEqualByComparingTo("0");
    }
}
