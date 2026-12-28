package com.kista.tradingcore.stats.application.service;

import com.kista.tradingcore.broker.application.service.BrokerCallGuard;
import com.kista.shared.kernel.Currency;
import com.kista.shared.platform.time.KstDays;
import com.kista.shared.kernel.Quantities;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.broker.domain.model.DailyTransaction;
import com.kista.tradingcore.broker.domain.model.DailyTransactionResult;
import com.kista.tradingcore.broker.domain.model.PresentBalanceResult;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import com.kista.tradingcore.trading.domain.model.CycleHistoryQuery;
import com.kista.tradingcore.trading.domain.model.CyclePositionHistoryEntry;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.application.port.output.PortfolioPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

// 증권사 공통 통계 + 계좌 스코프 사이클 이력 조회
// (전략 스코프 이력·주문·시드 미리보기는 trading StrategyService 소유)
@Service
@RequiredArgsConstructor
public class AccountStatisticsService {

    private static final int DAILY_TRADES_MAX_DAYS = 92; // 일별 거래내역 조회 기간 상한(양끝 포함)

    private final AccountPort accountPort;
    private final CyclePositionPort cyclePositionPort;
    private final OrderPort orderPort;
    private final PortfolioPort portfolioPort;
    private final MarketDataClient marketData;   // 공용 시세 — 전일 종가
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // 증권사 기준 잔고 — 종목별 보유와 통화별 예수금(계좌 증권사 어댑터 경유)
    public PresentBalanceResult getPresentBalance(UUID accountId, UUID requesterId) {
        Account account = accountPort.requireOwnedAccount(accountId, requesterId);
        return BrokerCallGuard.wrap("잔고 조회", () ->
                portfolioPort.getPresentBalance(account.toBrokerRef()));
    }

    // 유저 스코프 일별 거래내역 조회 (대시보드 위젯용 — 보유 계좌 전체 합산, 1회 조회)
    public DailyTransactionResult getDailyTransactionsForUser(UUID requesterId, LocalDate from, LocalDate to) {
        // 기간 검증 — 시작일 ≤ 종료일, 양끝 포함 최대 92일
        if (from.isAfter(to)) throw new IllegalArgumentException("시작일은 종료일보다 늦을 수 없습니다.");
        if (ChronoUnit.DAYS.between(from, to) + 1 > DAILY_TRADES_MAX_DAYS) {
            throw new IllegalArgumentException("조회 기간은 최대 " + DAILY_TRADES_MAX_DAYS + "일입니다.");
        }
        // accountId → 계좌 통화 (Broker 견적 통화)
        Map<UUID, Currency> currencies = accountPort.findByUserId(requesterId).stream()
                .collect(Collectors.toMap(Account::id, a -> a.broker().getCurrency()));
        return toDailyTransactionResult(orderPort.findFilledByUser(requesterId, from, to), currencies);
    }

    private DailyTransactionResult toDailyTransactionResult(List<Order> filled, Map<UUID, Currency> currencies) {
        List<DailyTransaction> items = filled.stream()
                .filter(o -> o.filledQuantity() != null && o.filledQuantity().signum() > 0)
                .map(o -> {
                    Currency currency = o.accountId() == null ? null : currencies.get(o.accountId());
                    if (currency == null) throw new IllegalStateException("주문 계좌를 찾을 수 없습니다.");
                    BigDecimal price = o.filledPrice() != null ? o.filledPrice() : o.price();
                    BigDecimal qty = Quantities.normalize(o.filledQuantity());
                    return new DailyTransaction(
                            o.tradeDate().toString(),
                            o.direction(),
                            o.ticker(),
                            o.ticker().name(),
                            qty,
                            price,
                            currency.round(price.multiply(qty)), // 통화별 자릿수 반올림
                            currency
                    );
                })
                .toList();
        return new DailyTransactionResult(items);
    }

    // 전략 생성 화면 티커 목록 가격 — 최소 시드 산정 기준(전일종가)과 동일 소스로 통일
    // (currentPrice로 보여주면 등록 시점마다 미묘하게 다른 값이 최소 시드 기준으로 오인될 수 있음)
    public Map<StrategyTicker, BigDecimal> getPrices(UUID accountId, UUID requesterId, List<StrategyTicker> tickers) {
        accountPort.requireOwnedAccount(accountId, requesterId); // 소유권 검증만 — 시세는 계좌와 무관
        return BrokerCallGuard.wrap("전일종가 조회", () -> marketData.latestCloses(tickers));
    }

    public CursorPage<CyclePositionHistoryEntry> getByAccount(UUID accountId, UUID requesterId,
                                          LocalDate from, LocalDate to, PageQuery page) {
        Currency currency = accountPort.requireOwnedAccount(accountId, requesterId).broker().getCurrency();
        CycleHistoryQuery query = CycleHistoryQuery.of(resolveFrom(from), resolveTo(to), page.cursor(), page.fetchSize());
        return CursorPage.of(cyclePositionPort.findByAccountIdWithCursor(accountId, query), page.size(),
                CycleHistoryQuery::cursorOf).map(e -> e.roundedTo(currency)); // 예수금은 계좌 통화 자릿수로 반올림
    }

    // ── private 헬퍼 ─────────────────────────────────────────────────────────

    private Instant resolveFrom(LocalDate from) {
        return from != null ? from.atStartOfDay(TimeZones.KST).toInstant() : Instant.EPOCH; // KST 자정 경계
    }

    private Instant resolveTo(LocalDate to) {
        var resolved = to != null ? to : LocalDate.now(clock);
        return KstDays.endExclusive(resolved); // KST 자정 경계 (to 당일 포함)
    }
}
