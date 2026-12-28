package com.kista.tradingcore.broker.application.service;

import com.kista.tradingcore.broker.application.port.output.*;
import com.kista.tradingcore.broker.domain.model.*;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyTicker;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

// 공통 6개 Port 라우터 — account.broker()로 증권사별 BrokerCapabilities 묶음을 골라 위임
// @Primary라 소비처는 Port 인터페이스만 주입한다 (벤더 API도 같은 Port를 구현하지만 라우터가 우선)
// 묶음은 각 벤더 Config의 @Bean BrokerCapabilities — 증권사 추가 = API 클래스 + 묶음 빈 하나
@Slf4j
@Primary
@Component
class BrokerRouter implements PortfolioPort, MarginPort, SellableQuantityPort,
        BrokerOrderCorrectionPort, ExecutionPort, BrokerPricePort {

    private final Map<Broker, BrokerCapabilities> brokers;

    // 같은 증권사 묶음이 둘이면 toMap이 IllegalStateException — 기동 시 바로 드러난다
    BrokerRouter(List<BrokerCapabilities> brokers) {
        this.brokers = brokers.stream().collect(Collectors.toMap(BrokerCapabilities::broker, Function.identity()));
    }

    // 지원하지 않으면 IllegalArgumentException — ProblemDetailExceptionHandler → 400
    private BrokerCapabilities of(BrokerAccountRef account) {
        BrokerCapabilities capabilities = brokers.get(account.broker());
        if (capabilities == null) {
            throw new IllegalArgumentException("지원하지 않는 증권사입니다.");
        }
        return capabilities;
    }

    @Override
    public PresentBalanceResult getPresentBalance(BrokerAccountRef account) {
        PresentBalanceResult balance = of(account).portfolio().getPresentBalance(account);
        // 현재가 누락은 증권사와 무관하게 여기서 한 번만 남긴다
        if (!balance.tickersWithoutPrice().isEmpty()) {
            log.warn("[accountId={}] {} {} 보유 현황 현재가 없음 — 평가금을 비웁니다", account.id(), account.broker(), balance.tickersWithoutPrice());
        }
        return balance;
    }

    @Override
    public BigDecimal getUsdBuyableAmount(BrokerAccountRef account) {
        return of(account).margin().getUsdBuyableAmount(account);
    }

    @Override
    public SellableQuantity getSellableQuantity(StrategyTicker ticker, BrokerAccountRef account) {
        return of(account).sellable().getSellableQuantity(ticker, account);
    }

    @Override
    public CancelOutcome cancel(CancelInstruction instruction, BrokerAccountRef account) {
        return of(account).correction().cancel(instruction, account);
    }

    @Override
    public OrderResult place(OrderInstruction instruction, BrokerAccountRef account) {
        return of(account).correction().place(instruction, account);
    }

    @Override
    public List<Execution> getExecutions(LocalDate from, LocalDate to, StrategyTicker ticker, BrokerAccountRef account) {
        return of(account).execution().getExecutions(from, to, ticker, account);
    }

    @Override
    public Map<StrategyTicker, BigDecimal> currentPrices(BrokerAccountRef account, Collection<StrategyTicker> tickers) {
        return of(account).price().currentPrices(account, tickers);
    }
}
