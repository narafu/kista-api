package com.kista.tradingcore.stats.application.service;

import com.kista.tradingcore.broker.domain.model.BrokerCallFailedException;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.trading.domain.model.Order;
import java.time.LocalDate;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.application.port.output.PortfolioPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static com.kista.tradingcore.support.TradingFixtures.anAccount;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;

@ExtendWith(MockitoExtension.class)
class AccountStatisticsServiceTest {

    @Mock AccountPort accountPort;
    @Mock CyclePositionPort cyclePositionPort;
    @Mock OrderPort orderPort;
    @Mock MarketDataClient marketData;
    @Mock PortfolioPort portfolioPort;

    private AccountStatisticsService service;
    private final UUID accountId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = new AccountStatisticsService(
                accountPort, cyclePositionPort, orderPort, portfolioPort, marketData, FixedClockTestConfig.FIXED);
        // 실제 Account record — account.toBrokerRef()가 인스턴스 메서드
        Account account = anAccount().id(accountId).userId(userId).accountNo("74420614-01").build();
        lenient().when(accountPort.requireOwnedAccount(accountId, userId)).thenReturn(account);
    }

    @Test
    void getPrices_returns_prev_close_not_current() {
        // 전략 생성 화면 티커 목록 가격도 basePrice와 동일 소스(전일종가)를 써야 함 (현재가 API 미사용)
        when(marketData.latestCloses(List.of(StrategyTicker.SOXL)))
                .thenReturn(Map.of(StrategyTicker.SOXL, new BigDecimal("89.20")));

        var result = service.getPrices(accountId, userId, List.of(StrategyTicker.SOXL));

        assertThat(result.get(StrategyTicker.SOXL)).isEqualByComparingTo("89.20");
        verify(marketData, never()).latestPrices(any());
    }

    @Test
    void getPresentBalance_brokerFailure_wrappedAsBrokerCallFailed() {
        // BrokerCallGuard로 감싸져야 함 — 증권사 타입 외 예상 밖 예외는 502 BrokerCallFailedException으로 래핑
        when(portfolioPort.getPresentBalance(any())).thenThrow(new RuntimeException("Toss 매수가능금액 응답 없음"));

        assertThatThrownBy(() -> service.getPresentBalance(accountId, userId))
                .isExactlyInstanceOf(BrokerCallFailedException.class)
                .hasMessageContaining("증권사 API 조회에 실패했습니다");
    }

    @Test
    void 주식_체결은_USD로_표기한다() {
        when(accountPort.findByUserId(userId)).thenReturn(List.of(account(accountId, Broker.TOSS)));
        when(orderPort.findFilledByUser(eq(userId), any(), any())).thenReturn(List.of(
                filled(accountId, StrategyTicker.SOXL, "10", "20.5")));

        var item = service.getDailyTransactionsForUser(userId, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31))
                .items().getFirst();

        assertThat(item.tradeAmount()).isEqualByComparingTo("205.00");
        assertThat(item.currency()).isEqualTo(Currency.USD);
    }

    @Test
    void 일별_거래내역_기간은_양끝_포함_92일까지만_허용한다() {
        when(accountPort.findByUserId(userId)).thenReturn(List.of());
        when(orderPort.findFilledByUser(eq(userId), any(), any())).thenReturn(List.of());

        // 2026-01-01 ~ 2026-04-02 = 92일(포함) 통과, 하루 더하면 93일 거절
        assertThat(service.getDailyTransactionsForUser(userId, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 4, 2)).items()).isEmpty();
        assertThatThrownBy(() -> service.getDailyTransactionsForUser(userId, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 4, 3)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("조회 기간은 최대 92일입니다.");
    }

    @Test
    void 일별_거래내역은_시작일이_종료일보다_늦으면_거절한다() {
        assertThatThrownBy(() -> service.getDailyTransactionsForUser(userId, LocalDate.of(2026, 2, 1), LocalDate.of(2026, 1, 31)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("시작일은 종료일보다 늦을 수 없습니다.");
    }

    @Test
    void 계좌_맵에_없는_주문은_IllegalStateException() {
        when(accountPort.findByUserId(userId)).thenReturn(List.of());
        when(orderPort.findFilledByUser(eq(userId), any(), any())).thenReturn(List.of(
                filled(UUID.randomUUID(), StrategyTicker.SOXL, "1", "1")));

        assertThatThrownBy(() -> service.getDailyTransactionsForUser(userId, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31)))
                .isInstanceOf(IllegalStateException.class).hasMessage("주문 계좌를 찾을 수 없습니다.");
    }

    private Account account(UUID id, Broker broker) {
        return anAccount().id(id).userId(userId).nickname("계좌").accountNo("1").broker(broker).build();
    }

    private Order filled(UUID account, StrategyTicker ticker, String qty, String price) {
        return anOrder()
                .accountId(account)
                .tradeDate(LocalDate.of(2026, 1, 5))
                .ticker(ticker)
                .timing(null)
                .quantity(new BigDecimal(qty))
                .price(new BigDecimal(price))
                .status(null)
                .filledQuantity(new BigDecimal(qty))
                .filledPrice(new BigDecimal(price))
                .build();
    }

}
