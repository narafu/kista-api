package com.kista.tradingcore.broker.adapter.out.toss;

import com.kista.tradingcore.broker.application.port.output.MarginPort;
import com.kista.tradingcore.broker.application.port.output.PortfolioPort;
import com.kista.tradingcore.broker.application.port.output.SellableQuantityPort;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.broker.domain.model.SellableQuantity;
import com.kista.tradingcore.broker.domain.model.PresentBalanceResult;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.broker.domain.model.toss.TossApiException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;

@Slf4j
@Component
class TossHoldingsApi implements PortfolioPort, MarginPort, SellableQuantityPort {

    // Toss 보유주식 API 경로
    private static final String HOLDINGS_PATH = "/api/v1/holdings";
    // Toss 매수 가능 금액 API 경로 (GET /api/v1/buying-power?currency=USD|KRW)
    private static final String BUYING_POWER_PATH = "/api/v1/buying-power";

    private final TossHttpClient tossHttpClient;

    TossHoldingsApi(TossHttpClient tossHttpClient) {
        this.tossHttpClient = tossHttpClient;
    }

    // ── TossMarginPort ─────────────────────────────────────────────────────────

    @Override
    public BigDecimal getUsdBuyableAmount(BrokerAccountRef account) {
        return fetchBuyingPower(account, "USD");
    }

    @Override
    public PresentBalanceResult getPresentBalance(BrokerAccountRef account) {
        // 1~3. 보유 종목·USD·KRW 예수금 3개 독립 HTTP 호출을 virtual thread로 병렬 실행
        HoldingsResponse holdingsResponse;
        BigDecimal deposit;
        BigDecimal krwDeposit;
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<TossResult<HoldingsResponse>> holdingsFuture = executor.submit(() -> tossHttpClient.get(
                    HOLDINGS_PATH, account, new LinkedMultiValueMap<>(),
                    new ParameterizedTypeReference<TossResult<HoldingsResponse>>() {}));
            Future<BigDecimal> usdFuture = executor.submit(() -> fetchBuyingPower(account, "USD"));
            Future<BigDecimal> krwFuture = executor.submit(() -> fetchBuyingPower(account, "KRW"));

            TossResult<HoldingsResponse> holdingsWrapper = await(holdingsFuture);
            holdingsResponse = holdingsWrapper != null ? holdingsWrapper.result() : null;
            deposit = await(usdFuture);
            krwDeposit = await(krwFuture);
        }

        // 4. StrategyTicker 파싱 성공·수량 > 0 항목만 보유로 남긴다 — 현재가가 비어도 빼지 않는다(평가금 계산은 도메인 위임)
        List<PresentBalanceResult.Item> items = List.of();
        if (holdingsResponse != null && holdingsResponse.items() != null) {
            items = holdingsResponse.items().stream()
                    .flatMap(h -> {
                        Optional<StrategyTicker> tickerOpt = StrategyTicker.tryParse(h.symbol());
                        if (tickerOpt.isEmpty()) return Stream.empty();
                        int quantity = TossResponseParser.parseIntOrZero(h.quantity());
                        if (quantity <= 0) return Stream.empty();
                        BigDecimal price = h.lastPrice() == null || h.lastPrice().isBlank() ? null : new BigDecimal(h.lastPrice().trim());
                        if (price == null) log.warn("[accountId={}] {} 보유 현황 현재가 없음 — 평가금을 비웁니다", account.id(), tickerOpt.get());
                        return Stream.of(new PresentBalanceResult.Item(tickerOpt.get(), quantity, price));
                    })
                    .toList();
        }
        return new PresentBalanceResult(items, deposit, krwDeposit);
    }

    // currency 파라미터로 매수가능금액 단건 조회
    private BigDecimal fetchBuyingPower(BrokerAccountRef account, String currencyCode) {
        var params = new LinkedMultiValueMap<String, String>();
        params.add("currency", currencyCode);
        TossResult<BuyableAmountResponse> wrapper = tossHttpClient.get(
                BUYING_POWER_PATH, account, params,
                new ParameterizedTypeReference<TossResult<BuyableAmountResponse>>() {});
        if (wrapper == null || wrapper.result() == null || wrapper.result().cashBuyingPower() == null) {
            // 조용한 0 반환은 잔고 부족으로 오판정될 수 있어 예외로 전파
            throw new TossApiException("Toss 매수가능금액 응답 없음: currency=" + currencyCode, null);
        }
        return new BigDecimal(wrapper.result().cashBuyingPower());
    }

    // ── TossSellableQuantityPort ───────────────────────────────────────────────

    // 미체결 매도를 빼지 않은 보유 수량(포트 계약 — Mock과 동일). /sellable-quantity는 미체결 매도를 이미 뺀
    // 순수량이라(2026-10-17 실측: 보유 30·미체결 매도 1 → 29) 배정이 DB PLACED SELL 예약을 한 번 더 빼는 이중 차감이 된다
    @Override
    public SellableQuantity getSellableQuantity(StrategyTicker ticker, BrokerAccountRef account) {
        TossResult<HoldingsResponse> wrapper = tossHttpClient.get(
                HOLDINGS_PATH, account, new LinkedMultiValueMap<>(),
                new ParameterizedTypeReference<TossResult<HoldingsResponse>>() {});
        HoldingsResponse holdings = wrapper != null ? wrapper.result() : null;
        int quantity = holdings == null || holdings.items() == null ? 0 : holdings.items().stream()
                .filter(i -> ticker.name().equals(i.symbol()))
                .findFirst()
                .map(i -> TossResponseParser.parseIntOrZero(i.quantity()))
                .orElse(0);
        log.info("Toss 판매 가능 수량(보유 기준): ticker={}, quantity={}", ticker, quantity);
        return new SellableQuantity(ticker.name(), quantity);
    }

    // Future 결과 대기 — ExecutionException을 언래핑해 TossApiException 등 원본 예외를 호출자에 그대로 전파
    private static <T> T await(Future<T> future) {
        try {
            return future.get();
        } catch (ExecutionException e) {
            if (e.getCause() instanceof RuntimeException re) throw re;
            if (e.getCause() instanceof Error err) throw err;
            throw new TossApiException("Toss 병렬 조회 실패: " + e.getCause(), e.getCause());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TossApiException("Toss 병렬 조회 인터럽트", e);
        }
    }

    // package-private — TossHoldingsApiTest에서 직접 생성하여 stub에 사용
    record HoldingsResponse(@JsonProperty("items") List<HoldingItem> items) {}

    record HoldingItem(
        @JsonProperty("symbol") String symbol,                              // 종목 코드 (예: SOXL)
        @JsonProperty("quantity") String quantity,                          // 보유 수량 (문자열)
        @JsonProperty("lastPrice") String lastPrice                         // 현재가 (문자열, 정보성)
    ) {}

    record BuyableAmountResponse(
        @JsonProperty("cashBuyingPower") String cashBuyingPower  // 현금 기반 매수 가능 금액 (미수 미발생 기준)
    ) {}

}
