package com.kista.tradingcore.broker.adapter.out.toss;

import com.kista.tradingcore.broker.application.port.output.BrokerOrderCorrectionPort;
import com.kista.tradingcore.broker.application.port.output.ExecutionPort;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.broker.domain.model.CancelInstruction;
import com.kista.tradingcore.broker.domain.model.CancelOutcome;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.broker.domain.model.Execution;
import com.kista.tradingcore.broker.domain.model.OrderInstruction;
import com.kista.tradingcore.broker.domain.model.OrderResult;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.domain.model.UsTradeDates;
import com.kista.tradingcore.broker.domain.model.toss.TossApiException;
import lombok.RequiredArgsConstructor;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;

@Component
@RequiredArgsConstructor
class TossOrderApi implements BrokerOrderCorrectionPort, ExecutionPort {

    // Toss 주문 API 경로
    private static final String ORDER_PATH = "/api/v1/orders";

    private final TossHttpClient tossHttpClient;

    @Override
    public OrderResult place(OrderInstruction instruction, BrokerAccountRef account) {
        // Toss는 MOC·MOO 미지원 — MOC는 LIMIT+CLS, MOO는 LIMIT+DAY로 대체(주식 orderType은 LIMIT만)
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("symbol", instruction.ticker().name());              // 종목 코드 (예: SOXL)
        body.put("side", instruction.direction().name());             // BUY / SELL
        body.put("orderType", "LIMIT");                                // Toss 지원 타입: LIMIT만
        body.put("timeInForce", resolveTimeInForce(instruction.orderType())); // CLS(장마감) or DAY(정규장)
        body.put("quantity", instruction.quantity());
        body.put("price", resolvePrice(instruction.orderType(), instruction.direction(), instruction.price()));
        if (instruction.clientOrderId() != null) {
            body.put("clientOrderId", instruction.clientOrderId()); // 멱등키 — 10분 내 같은 키 재요청은 원 주문 결과 재반환
        }

        // Toss API 응답: {"result": {"orderId": "...", "clientOrderId": "..."}} — TossResult 언랩
        OrderResponse resp = TossResponseParser.unwrap(
                tossHttpClient.post(ORDER_PATH, account, body,
                        new ParameterizedTypeReference<TossResult<OrderResponse>>() {}));

        // 2xx인데 orderId가 없으면 접수됐을 수 있다 — 거절이 아니라 결과 불명으로 올려 재접수를 막는다
        if (resp.orderId() == null || resp.orderId().isBlank()) {
            throw new TossApiException("Toss 주문 결과 불명: 응답에 orderId 없음", null);
        }

        // broker는 결과만 반환 — id=null, DB PLACED 기록은 trading 호출부(order.withPlaced())가 담당
        return new OrderResult(resp.orderId());
    }

    @Override
    public CancelOutcome cancel(CancelInstruction instruction, BrokerAccountRef account) {
        try {
            // POST /api/v1/orders/{externalOrderId}/cancel — DELETE 아님 (Toss 공식 스펙, cancelOrder)
            tossHttpClient.post(ORDER_PATH + "/" + instruction.externalOrderId() + "/cancel", account, Map.of(), Void.class);
            return CancelOutcome.CANCELLED;
        } catch (TossApiException e) {
            // 409 + error.code 값으로 정확히 매칭 — 무관한 오류 메시지에 문자열이 우연히 섞여
            // 실제 취소되지 않은 주문이 DB에 CANCELLED로 오기록되는 것을 방지
            boolean conflict = e.getCause() instanceof HttpClientErrorException h && h.getStatusCode().value() == 409;
            if (conflict && "already-filled".equals(e.errorCode())) return CancelOutcome.ALREADY_FILLED;
            if (conflict && "already-canceled".equals(e.errorCode())) return CancelOutcome.ALREADY_CANCELED;
            throw e;
        }
    }

    @Override
    public List<Execution> getExecutions(LocalDate from, LocalDate to, StrategyTicker ticker, BrokerAccountRef account) {
        // CLOSED + OPEN 두 상태 모두 조회 — PARTIAL_FILLED는 스펙상 두 그룹 모두에 속해 같은 주문이 양쪽에 올 수 있다.
        // 주문당 누적 체결이므로 orderId별 1건, 두 조회 사이 체결이 진행됐으면 수량이 큰 쪽을 남긴다
        Map<String, Execution> byOrderId = new LinkedHashMap<>();
        Stream.concat(fetchExecutions("CLOSED", from, to, ticker, account).stream(),
                        fetchExecutions("OPEN", from, to, ticker, account).stream())
                .forEach(e -> byOrderId.merge(e.externalOrderId(), e, (a, b) -> b.quantity() > a.quantity() ? b : a));
        return new ArrayList<>(byOrderId.values());
    }

    // status별 GET /api/v1/orders — 페이지네이션 루프 처리 (CLOSED), OPEN은 단일 응답
    private List<Execution> fetchExecutions(String status, LocalDate from, LocalDate to,
                                             StrategyTicker ticker, BrokerAccountRef account) {
        List<Execution> result = new ArrayList<>();
        String cursor = null;
        boolean hasNext = true;

        // Toss API는 주문 접수일(KST) 기준으로 from/to 필터링 — 거래일 D 주문은 D-1 저녁에 접수되므로
        // 1일 앞당겨 조회 후 filledAt에서 산출한 KST 거래일 기준으로 요청 날짜 범위 재필터링
        LocalDate queryFrom = from.minusDays(1);

        while (hasNext) {
            // Toss 응답은 {"result": {...}} TossResult 제네릭 래퍼 구조
            MultiValueMap<String, String> params = buildOrderParams(status, queryFrom, to, ticker, cursor);
            TossResult<OrdersResponse> wrapper = tossHttpClient.get(ORDER_PATH, account, params,
                    new ParameterizedTypeReference<TossResult<OrdersResponse>>() {});
            // 빈 응답을 체결 0건으로 보면 체결된 주문이 취소로 기록된다 — 규약 위반이면 실패시킨다
            OrdersResponse response = TossResponseParser.unwrap(wrapper);
            if (response.orders() == null) throw new TossApiException("Toss 주문 목록 응답에 orders가 없습니다", null);

            // 체결된 주문만 Execution으로 변환 후 날짜 범위 필터링
            for (OrderItem order : response.orders()) {
                toExecution(order, from, to, ticker).ifPresent(result::add);
            }

            // cursor 없이 hasNext=true면 다음 페이지 조회 불가 — 무한루프 방지
            hasNext = Boolean.TRUE.equals(response.hasNext())
                    && "CLOSED".equals(status)
                    && response.nextCursor() != null;
            cursor  = response.nextCursor();
        }
        return result;
    }

    // API 요청 파라미터 빌드 — KST 날짜 그대로 전달
    private MultiValueMap<String, String> buildOrderParams(String status, LocalDate queryFrom, LocalDate to,
                                                            StrategyTicker ticker, String cursor) {
        MultiValueMap<String, String> params = new LinkedMultiValueMap<>();
        params.add("status", status);
        params.add("symbol", ticker.name());
        params.add("from",   queryFrom.toString()); // 1일 앞당겨 조회
        params.add("to",     to.toString());
        params.add("limit",  "100");
        if (cursor != null) params.add("cursor", cursor);
        return params;
    }

    // 주문 1건 → Execution 변환 — filledQuantity=0이거나 날짜 범위 밖이면 empty
    private Optional<Execution> toExecution(OrderItem order, LocalDate from, LocalDate to, StrategyTicker ticker) {
        if (order.execution() == null) return Optional.empty();

        // filledQuantity > 0인 주문만 처리
        int filledQuantity = TossResponseParser.parseIntOrZero(order.execution().filledQuantity());
        if (filledQuantity <= 0) return Optional.empty();

        BigDecimal price  = TossResponseParser.parseBdOrZero(order.execution().averageFilledPrice());
        BigDecimal amount = parseAmount(order.execution().filledAmount(), price, filledQuantity);

        // filledAt 기반 KST 거래일 — 없으면 요청 from 날짜 fallback
        LocalDate tradeDate = parseTradeDate(order.execution().filledAt(), from);

        // queryFrom~to로 넓게 조회했으므로 체결일이 요청 범위(from~to) 밖이면 제외
        if (tradeDate.isBefore(from) || tradeDate.isAfter(to)) return Optional.empty();

        OrderDirection direction = "BUY".equals(order.side()) ? OrderDirection.BUY : OrderDirection.SELL;

        return Optional.of(new Execution(tradeDate, ticker, direction, filledQuantity, price, amount, order.orderId()));
    }

    // filledAt → KST 거래일 — 체결 시각의 뉴욕 일자(US 세션일) + 1일 (메리츠와 같은 규칙, DST·프리/애프터마켓 포함)
    // KST 달력일을 그대로 쓰면 D-1 22:00 이후 장중 체결이 D-1로 잡혀 getExecutions(D, D)에서 빠진다
    // null·공백이면 요청 from 날짜 fallback (queryFrom 아님)
    private LocalDate parseTradeDate(String filledAtStr, LocalDate from) {
        if (filledAtStr == null || filledAtStr.isBlank()) return from;
        LocalDate usSessionDate = OffsetDateTime.parse(filledAtStr).atZoneSameInstant(TimeZones.NY).toLocalDate();
        return UsTradeDates.toKstTradeDate(usSessionDate);
    }

    // filledAmount 파싱 — 명시값 우선, null·공백이면 price × quantity로 산출 (nullable 가드)
    private BigDecimal parseAmount(String amtStr, BigDecimal price, int filledQuantity) {
        return (amtStr != null && !amtStr.isBlank())
                ? new BigDecimal(amtStr)
                : price.multiply(BigDecimal.valueOf(filledQuantity));
    }

    // LOC/MOC → 장마감 지정가(CLS), LIMIT/MOO → 정규장 지정가(DAY — MOO는 개장 후 접수로 근사)
    private String resolveTimeInForce(OrderType type) {
        return switch (type) {
            case LOC, MOC -> "CLS"; // MOC 미지원 → LIMIT+CLS로 장마감 경매 참여
            case LIMIT, MOO -> "DAY";
            case LIMIT_VWAP -> throw TossApiException.rejected("토스증권은 Limit VWAP 주문을 지원하지 않습니다.", null);
        };
    }

    // 시장가 근사: 매도 MOC/MOO만 최저가(0.01)로 즉시 체결 유도 — 매수에 0.01을 쓰면 체결되지 않으므로 캡 지정가 유지
    private BigDecimal resolvePrice(OrderType type, OrderDirection direction, BigDecimal price) {
        boolean marketSell = direction == OrderDirection.SELL && (type == OrderType.MOC || type == OrderType.MOO);
        return marketSell ? new BigDecimal("0.01") : price;
    }

    // package-private — TossOrderApiTest에서 직접 생성하여 stub에 사용
    record OrderResponse(
        @JsonProperty("orderId") String orderId
    ) {}

    // GET /api/v1/orders 응답 — package-private으로 테스트에서 직접 생성 가능
    record OrdersResponse(
        @JsonProperty("orders")    List<OrderItem> orders,
        @JsonProperty("nextCursor") String nextCursor,
        @JsonProperty("hasNext")    Boolean hasNext
    ) {}

    record OrderItem(
        @JsonProperty("orderId")   String orderId,
        @JsonProperty("side")      String side,       // BUY / SELL
        @JsonProperty("execution") OrderExecutionItem execution
    ) {}

    record OrderExecutionItem(
        @JsonProperty("filledQuantity")      String filledQuantity,      // nullable
        @JsonProperty("averageFilledPrice")  String averageFilledPrice,  // nullable
        @JsonProperty("filledAmount")        String filledAmount,         // nullable
        @JsonProperty("filledAt")            String filledAt              // nullable
    ) {}
}
