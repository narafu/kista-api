package com.kista.tradingcore.broker.adapter.out.toss;

import com.kista.tradingcore.broker.domain.model.BrokerApiException;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.broker.domain.model.CancelInstruction;
import com.kista.tradingcore.broker.domain.model.CancelOutcome;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.broker.domain.model.Execution;
import com.kista.tradingcore.broker.domain.model.OrderInstruction;
import com.kista.tradingcore.broker.domain.model.OrderResult;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.broker.domain.model.toss.TossApiException;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.util.MultiValueMap;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.tuple;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("TossOrderApi 단위 테스트")
class TossOrderApiTest {

    @Mock TossHttpClient tossHttpClient;
    TossOrderApi tossOrderApi;

    static final BrokerAccountRef ACCOUNT = new BrokerAccountRef(
        UUID.randomUUID(), "cid", "csecret",
        "12345678901", "1", Broker.TOSS
    );

    @BeforeEach
    void setUp() {
        tossOrderApi = new TossOrderApi(tossHttpClient);
    }

    // Toss API 응답 TossResult<OrderResponse> 래퍼 헬퍼
    private static TossResult<TossOrderApi.OrderResponse> wrap(String orderId) {
        return new TossResult<>(new TossOrderApi.OrderResponse(orderId));
    }

    // GET /api/v1/orders 응답 TossResult<OrdersResponse> 래퍼 헬퍼
    private static TossResult<TossOrderApi.OrdersResponse> wrapOrders(TossOrderApi.OrdersResponse response) {
        return new TossResult<>(response);
    }

    @Test
    @DisplayName("LOC 주문 → orderType=LIMIT, timeInForce=CLS, externalOrderId 반환")
    void place_loc_mapsToLimitCls() {
        OrderInstruction instruction = locBuyInstruction();
        when(tossHttpClient.post(anyString(), any(), any(), any(ParameterizedTypeReference.class)))
            .thenReturn(wrap("toss-order-id"));

        OrderResult result = tossOrderApi.place(instruction, ACCOUNT);

        // externalOrderId 설정 확인
        assertThat(result.externalOrderId()).isEqualTo("toss-order-id");

        // 요청 body 검증
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(tossHttpClient).post(anyString(), any(), captor.capture(), any(ParameterizedTypeReference.class));
        Map<String, Object> body = captor.getValue();
        assertThat(body.get("orderType")).isEqualTo("LIMIT");
        assertThat(body.get("timeInForce")).isEqualTo("CLS");
    }

    @ParameterizedTest
    @CsvSource({
            "MOC,BUY,CLS,105",
            "MOC,SELL,CLS,0.01",
            "MOO,BUY,DAY,105",
            "MOO,SELL,DAY,0.01",
            "LOC,BUY,CLS,105",
            "LIMIT,SELL,DAY,105"
    })
    void place_uses_cap_price_for_buys_and_floor_price_only_for_market_sells(
            OrderType type, OrderDirection direction, String timeInForce, String price) {
        OrderInstruction instruction = new OrderInstruction(StrategyTicker.SOXL, direction, type, 3, new BigDecimal("105"));
        when(tossHttpClient.post(anyString(), any(), any(), any(ParameterizedTypeReference.class)))
            .thenReturn(wrap("toss-order-id-2"));

        tossOrderApi.place(instruction, ACCOUNT);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(tossHttpClient).post(anyString(), any(), captor.capture(), any(ParameterizedTypeReference.class));
        Map<String, Object> body = captor.getValue();
        assertThat(body.get("timeInForce")).isEqualTo(timeInForce);
        assertThat(new BigDecimal(body.get("price").toString())).isEqualByComparingTo(price);
    }

    @Test
    @DisplayName("LIMIT 주문 → timeInForce=DAY")
    void place_limit_mapsToLimitDay() {
        OrderInstruction instruction = limitBuyInstruction();
        when(tossHttpClient.post(anyString(), any(), any(), any(ParameterizedTypeReference.class)))
            .thenReturn(wrap("toss-order-id-3"));

        tossOrderApi.place(instruction, ACCOUNT);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(tossHttpClient).post(anyString(), any(), captor.capture(), any(ParameterizedTypeReference.class));
        assertThat(captor.getValue().get("timeInForce")).isEqualTo("DAY");
    }

    @Test
    @DisplayName("LIMIT_VWAP 주문 → 전송 없이 확정 거절")
    void place_limitVwap_rejectedWithoutSending() {
        OrderInstruction instruction = new OrderInstruction(StrategyTicker.SOXL, OrderDirection.BUY, OrderType.LIMIT_VWAP, 1, new BigDecimal("25.00"));

        assertThatThrownBy(() -> tossOrderApi.place(instruction, ACCOUNT))
                .isInstanceOfSatisfying(TossApiException.class, e -> assertThat(BrokerApiException.isRejection(e)).isTrue())
                .hasMessageEndingWith("니다.");
        verifyNoInteractions(tossHttpClient);
    }

    // 2xx 응답이라 증권사가 접수했을 수 있다 — 거절로 기록하면 재실행이 같은 주문을 또 낸다
    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "  "})
    @DisplayName("응답 orderId 없음·공백 → 확정 거절이 아닌 결과 불명")
    void place_missingOrderId_isUnknownNotRejected(String orderId) {
        OrderInstruction instruction = locBuyInstruction();
        when(tossHttpClient.post(anyString(), any(), any(), any(ParameterizedTypeReference.class)))
            .thenReturn(new TossResult<>(new TossOrderApi.OrderResponse(orderId)));

        assertThatThrownBy(() -> tossOrderApi.place(instruction, ACCOUNT))
            .isInstanceOfSatisfying(TossApiException.class, e -> assertThat(BrokerApiException.isRejection(e)).isFalse());
    }

    @Test
    @DisplayName("취소: POST /api/v1/orders/{externalOrderId}/cancel")
    void cancel_callsPostCancelWithOrderId() {
        CancelInstruction instruction = new CancelInstruction(StrategyTicker.SOXL, "toss-oid-123");

        CancelOutcome outcome = tossOrderApi.cancel(instruction, ACCOUNT);

        assertThat(outcome).isEqualTo(CancelOutcome.CANCELLED);
        verify(tossHttpClient).post(eq("/api/v1/orders/toss-oid-123/cancel"), any(), any(), eq(Void.class));
    }

    private static TossApiException conflict(String errorCode, int status) {
        HttpClientErrorException cause = HttpClientErrorException.create(
                HttpStatus.valueOf(status), "err", HttpHeaders.EMPTY, new byte[0], null);
        return TossApiException.clientError(status, errorCode, "Toss API 오류: " + status, cause);
    }

    @Test
    @DisplayName("취소: 409 already-filled → ALREADY_FILLED 반환")
    void cancel_409AlreadyFilled_returnsAlreadyFilled() {
        doThrow(conflict("already-filled", 409)).when(tossHttpClient).post(anyString(), any(), any(), eq(Void.class));

        assertThat(tossOrderApi.cancel(new CancelInstruction(StrategyTicker.SOXL, "o1"), ACCOUNT))
            .isEqualTo(CancelOutcome.ALREADY_FILLED);
    }

    @Test
    @DisplayName("취소: 409 already-canceled → ALREADY_CANCELED 반환")
    void cancel_409AlreadyCanceled_returnsAlreadyCanceled() {
        doThrow(conflict("already-canceled", 409)).when(tossHttpClient).post(anyString(), any(), any(), eq(Void.class));

        assertThat(tossOrderApi.cancel(new CancelInstruction(StrategyTicker.SOXL, "o1"), ACCOUNT))
            .isEqualTo(CancelOutcome.ALREADY_CANCELED);
    }

    @Test
    @DisplayName("취소: 409지만 다른 error.code(request-in-progress)는 예외로 전파")
    void cancel_409OtherCode_rethrows() {
        doThrow(conflict("request-in-progress", 409)).when(tossHttpClient).post(anyString(), any(), any(), eq(Void.class));

        assertThatThrownBy(() -> tossOrderApi.cancel(new CancelInstruction(StrategyTicker.SOXL, "o1"), ACCOUNT))
            .isInstanceOf(TossApiException.class);
    }

    @Test
    @DisplayName("취소: 409가 아닌 응답의 already-filled 코드는 종결로 취급하지 않고 전파")
    void cancel_non409WithClosedCode_rethrows() {
        doThrow(conflict("already-filled", 400)).when(tossHttpClient).post(anyString(), any(), any(), eq(Void.class));

        assertThatThrownBy(() -> tossOrderApi.cancel(new CancelInstruction(StrategyTicker.SOXL, "o1"), ACCOUNT))
            .isInstanceOf(TossApiException.class);
    }

    @Test
    @DisplayName("취소 실패(500)는 그대로 전파된다")
    void cancel_serverError_rethrows() {
        CancelInstruction instruction = new CancelInstruction(StrategyTicker.SOXL, "toss-oid-500");
        doThrow(new TossApiException("Toss API 요청 실패: 500", new RuntimeException("boom")))
            .when(tossHttpClient).post(anyString(), any(), any(), eq(Void.class));

        assertThatThrownBy(() -> tossOrderApi.cancel(instruction, ACCOUNT))
            .isInstanceOf(TossApiException.class);
    }

    @Test
    @DisplayName("취소 실패(404)도 이미 체결/만료로 추정하지 않고 그대로 전파된다")
    void cancel_notFound_rethrows() {
        CancelInstruction instruction = new CancelInstruction(StrategyTicker.SOXL, "toss-oid-404");
        doThrow(new TossApiException("Toss API 오류: 404 NOT_FOUND", new RuntimeException("not found")))
            .when(tossHttpClient).post(anyString(), any(), any(), eq(Void.class));

        assertThatThrownBy(() -> tossOrderApi.cancel(instruction, ACCOUNT))
            .isInstanceOf(TossApiException.class);
    }

    @Test
    @DisplayName("CLOSED 체결 → Execution 변환 (filledQuantity>0인 주문만)")
    void getExecutions_closed_convertsFilledOrders() {
        TossOrderApi.OrderExecutionItem exec = new TossOrderApi.OrderExecutionItem("3", "25.50", "76.50", null);
        TossOrderApi.OrderItem item = new TossOrderApi.OrderItem("oid-1", "BUY", exec);
        TossOrderApi.OrdersResponse closedResp = new TossOrderApi.OrdersResponse(List.of(item), null, false);
        TossOrderApi.OrdersResponse openResp   = new TossOrderApi.OrdersResponse(List.of(), null, false);

        // CLOSED 먼저, OPEN 두 번째로 반환
        when(tossHttpClient.get(anyString(), any(), any(), any(ParameterizedTypeReference.class)))
            .thenReturn(wrapOrders(closedResp))
            .thenReturn(wrapOrders(openResp));

        List<Execution> executions = tossOrderApi.getExecutions(
            LocalDate.of(2026, 6, 17), LocalDate.of(2026, 6, 17), StrategyTicker.SOXL, ACCOUNT);

        assertThat(executions).hasSize(1);
        Execution e = executions.getFirst();
        assertThat(e.quantity()).isEqualTo(3);
        assertThat(e.price()).isEqualByComparingTo("25.50");
        assertThat(e.amount()).isEqualByComparingTo("76.50");
        assertThat(e.direction()).isEqualTo(OrderDirection.BUY);
        assertThat(e.externalOrderId()).isEqualTo("oid-1");
        assertThat(e.ticker()).isEqualTo(StrategyTicker.SOXL);
    }

    @Test
    @DisplayName("filledQuantity=0 또는 null인 주문은 Execution에서 제외")
    void getExecutions_skipsUnfilledOrders() {
        TossOrderApi.OrderExecutionItem noFill   = new TossOrderApi.OrderExecutionItem("0",  null, null, null);
        TossOrderApi.OrderExecutionItem nullFill = new TossOrderApi.OrderExecutionItem(null, null, null, null);
        TossOrderApi.OrderItem unfilledItem  = new TossOrderApi.OrderItem("oid-2", "BUY", noFill);
        TossOrderApi.OrderItem nullFillItem  = new TossOrderApi.OrderItem("oid-3", "BUY", nullFill);
        TossOrderApi.OrdersResponse closedResp = new TossOrderApi.OrdersResponse(List.of(unfilledItem, nullFillItem), null, false);
        TossOrderApi.OrdersResponse openResp   = new TossOrderApi.OrdersResponse(List.of(), null, false);

        when(tossHttpClient.get(anyString(), any(), any(), any(ParameterizedTypeReference.class)))
            .thenReturn(wrapOrders(closedResp))
            .thenReturn(wrapOrders(openResp));

        List<Execution> result = tossOrderApi.getExecutions(
            LocalDate.of(2026, 6, 17), LocalDate.of(2026, 6, 17), StrategyTicker.SOXL, ACCOUNT);

        assertThat(result).isEmpty();
    }

    @Test
    @DisplayName("orders 없음·빈 응답은 체결 0건으로 넘기지 않고 실패한다")
    void getExecutions_malformedResponse_throws() {
        when(tossHttpClient.get(anyString(), any(), any(), any(ParameterizedTypeReference.class)))
            .thenReturn(wrapOrders(new TossOrderApi.OrdersResponse(null, null, false)))
            .thenReturn(null);
        LocalDate date = LocalDate.of(2026, 6, 17);

        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> tossOrderApi.getExecutions(date, date, StrategyTicker.SOXL, ACCOUNT))
                .isInstanceOf(TossApiException.class);
        }
    }

    @Test
    @DisplayName("체결이 여러 페이지면 nextCursor로 끝까지 조회해 합친다")
    void getExecutions_closed_followsCursorAcrossPages() {
        TossOrderApi.OrderItem first = new TossOrderApi.OrderItem("oid-p1", "BUY",
                new TossOrderApi.OrderExecutionItem("1", "25.00", "25.00", null));
        TossOrderApi.OrderItem second = new TossOrderApi.OrderItem("oid-p2", "SELL",
                new TossOrderApi.OrderExecutionItem("2", "26.00", "52.00", null));
        when(tossHttpClient.get(anyString(), any(), any(), any(ParameterizedTypeReference.class)))
            .thenReturn(wrapOrders(new TossOrderApi.OrdersResponse(List.of(first), "cursor-2", true)))
            .thenReturn(wrapOrders(new TossOrderApi.OrdersResponse(List.of(second), null, false)))
            .thenReturn(wrapOrders(new TossOrderApi.OrdersResponse(List.of(), null, false)));
        LocalDate date = LocalDate.of(2026, 6, 17);

        List<Execution> result = tossOrderApi.getExecutions(date, date, StrategyTicker.SOXL, ACCOUNT);

        assertThat(result).extracting(Execution::externalOrderId).containsExactly("oid-p1", "oid-p2");
        // 요청 3번: CLOSED 첫 페이지(커서 없음) → CLOSED 둘째 페이지(받은 커서) → OPEN(커서 없음)
        @SuppressWarnings("unchecked")
        ArgumentCaptor<MultiValueMap<String, String>> params = ArgumentCaptor.forClass(MultiValueMap.class);
        verify(tossHttpClient, times(3)).get(anyString(), any(), params.capture(), any(ParameterizedTypeReference.class));
        assertThat(params.getAllValues()).extracting(p -> p.getFirst("status"), p -> p.getFirst("cursor"))
                .containsExactly(tuple("CLOSED", null), tuple("CLOSED", "cursor-2"), tuple("OPEN", null));
    }

    @Test
    @DisplayName("OPEN 상태 부분 체결 → Execution 포함")
    void getExecutions_open_partialFilled_included() {
        TossOrderApi.OrderExecutionItem exec = new TossOrderApi.OrderExecutionItem("2", "30.00", "60.00", null);
        TossOrderApi.OrderItem partial = new TossOrderApi.OrderItem("oid-4", "SELL", exec);
        TossOrderApi.OrdersResponse closedResp = new TossOrderApi.OrdersResponse(List.of(), null, false);
        TossOrderApi.OrdersResponse openResp   = new TossOrderApi.OrdersResponse(List.of(partial), null, false);

        when(tossHttpClient.get(anyString(), any(), any(), any(ParameterizedTypeReference.class)))
            .thenReturn(wrapOrders(closedResp))
            .thenReturn(wrapOrders(openResp));

        List<Execution> result = tossOrderApi.getExecutions(
            LocalDate.of(2026, 6, 17), LocalDate.of(2026, 6, 17), StrategyTicker.SOXL, ACCOUNT);

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().direction()).isEqualTo(OrderDirection.SELL);
        assertThat(result.getFirst().quantity()).isEqualTo(2);
    }

    @Test
    @DisplayName("PARTIAL_FILLED는 OPEN·CLOSED 양쪽 그룹에 속한다(스펙) — 같은 orderId는 한 번만, 체결 수량이 큰 쪽")
    void getExecutions_sameOrderInBothGroups_countedOnce() {
        TossOrderApi.OrderItem closedView = new TossOrderApi.OrderItem("oid-5", "BUY",
                new TossOrderApi.OrderExecutionItem("2", "30.00", "60.00", null));
        TossOrderApi.OrderItem openView = new TossOrderApi.OrderItem("oid-5", "BUY",
                new TossOrderApi.OrderExecutionItem("3", "30.00", "90.00", null));

        when(tossHttpClient.get(anyString(), any(), any(), any(ParameterizedTypeReference.class)))
            .thenReturn(wrapOrders(new TossOrderApi.OrdersResponse(List.of(closedView), null, false)))
            .thenReturn(wrapOrders(new TossOrderApi.OrdersResponse(List.of(openView), null, false)));

        List<Execution> result = tossOrderApi.getExecutions(
            LocalDate.of(2026, 6, 17), LocalDate.of(2026, 6, 17), StrategyTicker.SOXL, ACCOUNT);

        assertThat(result).singleElement().satisfies(e -> {
            assertThat(e.externalOrderId()).isEqualTo("oid-5");
            assertThat(e.quantity()).isEqualTo(3);
        });
    }

    @ParameterizedTest(name = "{0} 체결 → 거래일 {1} 조회 포함={2}")
    @DisplayName("filledAt은 뉴욕 일자+1 KST 거래일로 판정 — 전날 저녁 장중·자정 이후·애프터마켓 체결이 거래일 D에 포함")
    @CsvSource({
            // 서머타임(EDT, 뉴욕 자정 = KST 13:00) — 거래일 D=2026-06-17
            "2026-06-16T12:59:59+09:00, 2026-06-17, false", // 뉴욕 6/15 23:59 → 거래일 6/16
            "2026-06-16T13:00:00+09:00, 2026-06-17, true",  // 뉴욕 6/16 00:00 → 거래일 6/17
            "2026-06-16T21:59:00+09:00, 2026-06-17, true",  // 프리마켓
            "2026-06-16T22:00:00+09:00, 2026-06-17, true",  // 정규장 장중 (CQ-26 회귀)
            "2026-06-17T04:29:00+09:00, 2026-06-17, true",
            "2026-06-17T04:30:00+09:00, 2026-06-17, true",  // 애프터마켓
            "2026-06-17T13:00:00+09:00, 2026-06-17, false", // 뉴욕 6/17 00:00 → 거래일 6/18
            // 표준시(EST, 뉴욕 자정 = KST 14:00) — 거래일 D=2026-01-15
            "2026-01-14T13:59:59+09:00, 2026-01-15, false",
            "2026-01-14T14:00:00+09:00, 2026-01-15, true",
            "2026-01-14T23:30:00+09:00, 2026-01-15, true",  // 정규장 개장
            "2026-01-15T06:00:00+09:00, 2026-01-15, true",  // 정규장 마감
            "2026-01-15T14:00:00+09:00, 2026-01-15, false"
    })
    void getExecutions_tradeDateFromFilledAtNewYorkDate(String filledAt, LocalDate tradeDate, boolean included) {
        TossOrderApi.OrderExecutionItem exec = new TossOrderApi.OrderExecutionItem("1", "25.00", "25.00", filledAt);
        TossOrderApi.OrderItem item = new TossOrderApi.OrderItem("oid-6", "BUY", exec);
        TossOrderApi.OrdersResponse closedResp = new TossOrderApi.OrdersResponse(List.of(item), null, false);
        TossOrderApi.OrdersResponse openResp   = new TossOrderApi.OrdersResponse(List.of(), null, false);

        when(tossHttpClient.get(anyString(), any(), any(), any(ParameterizedTypeReference.class)))
            .thenReturn(wrapOrders(closedResp))
            .thenReturn(wrapOrders(openResp));

        List<Execution> result = tossOrderApi.getExecutions(tradeDate, tradeDate, StrategyTicker.SOXL, ACCOUNT);

        assertThat(result).hasSize(included ? 1 : 0);
        if (included) assertThat(result.getFirst().tradeDate()).isEqualTo(tradeDate);
    }

    @Test
    @DisplayName("averageFilledPrice=null → price=ZERO, amount는 명시값 우선")
    void getExecutions_nullPrice_fallbackAmount() {
        // filledAmount="50.00", price=null → price=BigDecimal.ZERO, amount="50.00"(명시값 우선)
        TossOrderApi.OrderExecutionItem exec = new TossOrderApi.OrderExecutionItem("2", null, "50.00", null);
        TossOrderApi.OrderItem item = new TossOrderApi.OrderItem("oid-5", "BUY", exec);
        TossOrderApi.OrdersResponse closedResp = new TossOrderApi.OrdersResponse(List.of(item), null, false);
        TossOrderApi.OrdersResponse openResp   = new TossOrderApi.OrdersResponse(List.of(), null, false);

        when(tossHttpClient.get(anyString(), any(), any(), any(ParameterizedTypeReference.class)))
            .thenReturn(wrapOrders(closedResp))
            .thenReturn(wrapOrders(openResp));

        List<Execution> result = tossOrderApi.getExecutions(
            LocalDate.of(2026, 6, 17), LocalDate.of(2026, 6, 17), StrategyTicker.SOXL, ACCOUNT);

        assertThat(result).hasSize(1);
        assertThat(result.getFirst().amount()).isEqualByComparingTo("50.00");
    }

    // --- helpers ---

    private OrderInstruction locBuyInstruction() {
        return new OrderInstruction(StrategyTicker.SOXL, OrderDirection.BUY, OrderType.LOC, 2, new BigDecimal("25.50"));
    }

    private OrderInstruction mocSellInstruction() {
        return new OrderInstruction(StrategyTicker.SOXL, OrderDirection.SELL, OrderType.MOC, 1, BigDecimal.ZERO);
    }

    private OrderInstruction limitBuyInstruction() {
        return new OrderInstruction(StrategyTicker.SOXL, OrderDirection.BUY, OrderType.LIMIT, 1, new BigDecimal("25.00"));
    }

    @Test
    @DisplayName("clientOrderId가 있으면 요청 body에 싣는다(Toss 멱등키)")
    void place_sendsClientOrderId() {
        String key = "0199e8a2-1111-7222-8333-444455556666";
        OrderInstruction instruction = new OrderInstruction(StrategyTicker.SOXL, OrderDirection.BUY, OrderType.LOC,
                3, new BigDecimal("20.00"), key);
        when(tossHttpClient.post(anyString(), any(), any(), any(ParameterizedTypeReference.class)))
            .thenReturn(wrap("toss-order-id"));

        tossOrderApi.place(instruction, ACCOUNT);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(tossHttpClient).post(anyString(), any(), captor.capture(), any(ParameterizedTypeReference.class));
        assertThat(captor.getValue()).containsEntry("clientOrderId", key);
    }

    @Test
    @DisplayName("clientOrderId가 없으면 body에 키를 넣지 않는다")
    void place_nullClientOrderId_omitsField() {
        when(tossHttpClient.post(anyString(), any(), any(), any(ParameterizedTypeReference.class)))
            .thenReturn(wrap("toss-order-id"));

        tossOrderApi.place(locBuyInstruction(), ACCOUNT);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> captor = ArgumentCaptor.forClass(Map.class);
        verify(tossHttpClient).post(anyString(), any(), captor.capture(), any(ParameterizedTypeReference.class));
        assertThat(captor.getValue()).doesNotContainKey("clientOrderId");
    }

}
