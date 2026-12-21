package com.kista.tradingcore.broker.adapter.out.meritz;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.broker.application.port.output.BrokerPricePort;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.broker.domain.model.meritz.MeritzApiException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

// 메리츠 해외주식 현재가 — prices API
@Slf4j
@Component
@RequiredArgsConstructor
class MeritzPriceApi implements BrokerPricePort {

    private static final String PRICE_PATH = "/market/v1/overseas/prices";

    private final MeritzHttpClient http;
    private final MeritzExchangeRegistry exchangeRegistry;

    @JsonIgnoreProperties(ignoreUnknown = true)
    record PriceRow(@JsonProperty("prpr") String prpr) {}

    BigDecimal getPrice(StrategyTicker ticker, BrokerAccountRef account) {
        MultiValueMap<String, String> p = new LinkedMultiValueMap<>();
        p.add("mrkt_div_code", "OV");
        p.add("mrkt_cls_code", exchangeRegistry.marketCode(ticker));
        p.add("iscd", ticker.name());
        p.add("dely_rltm_cls_code", "0"); // 실시간
        PriceRow row = http.rows(http.get(PRICE_PATH, account, p), PriceRow.class);
        BigDecimal current = row == null ? null : MeritzResponse.decimal(row.prpr());
        // 0/없음은 호출부가 0원 매매를 하지 않도록 예외 — null 반환 금지
        if (current == null || current.signum() <= 0) {
            throw MeritzApiException.rejected(null, "메리츠 현재가 없음/0: ticker=" + ticker);
        }
        return current;
    }

    // 메리츠는 다건 시세 API가 없어 종목마다 getPrice를 부른다 — 한 종목 실패는 그 종목 키만 빠지고(토스와 같은 계약),
    // 모든 종목이 실패하면 첫 예외를 그대로 던진다(자격증명·한도 등 타입 예외를 단건 호출부가 그대로 받게)
    @Override
    public Map<StrategyTicker, BigDecimal> currentPrices(BrokerAccountRef account, Collection<StrategyTicker> tickers) {
        Map<StrategyTicker, BigDecimal> result = new LinkedHashMap<>();
        RuntimeException firstFailure = null;
        for (StrategyTicker ticker : tickers) {
            try {
                result.put(ticker, getPrice(ticker, account));
            } catch (RuntimeException e) {
                log.warn("[accountId={}] 메리츠 현재가 조회 실패 — 종목 건너뜀: ticker={}, {}", account.id(), ticker, e.getMessage());
                if (firstFailure == null) firstFailure = e;
            }
        }
        if (result.isEmpty() && firstFailure != null) throw firstFailure;
        return result;
    }
}
