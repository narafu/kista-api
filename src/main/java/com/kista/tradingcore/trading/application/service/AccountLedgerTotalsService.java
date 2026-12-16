package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.application.service.BrokerCallGuard;
import com.kista.tradingcore.trading.application.service.support.UnassignedCashCalculator;
import com.kista.tradingcore.trading.application.service.support.UnassignedCashCalculator.SeedHolder;
import com.kista.tradingcore.trading.domain.model.AccountLedger;
import com.kista.tradingcore.trading.domain.model.AccountLedger.StrategyLedger;
import com.kista.tradingcore.trading.domain.model.AccountLedgerTotals;
import com.kista.tradingcore.trading.domain.model.Strategy;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Collection;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

// 계좌 원장 합산 조회 — 외부 호출(시세·잔고)이 있어 @Transactional을 붙이지 않는다(읽기 포트가 각자 트랜잭션)
// 시세·잔고 실패는 fail-open: 해당 필드만 null (부분합은 내보내지 않는다)
@Service
@NamedInterface("api") // ops 관리자 계좌 목록이 여러 계좌 원장을 한 번에 읽으려고 직접 주입한다
@RequiredArgsConstructor
public class AccountLedgerTotalsService {

    private final AccountPort accountPort;               // 소유권 검증
    private final UnassignedCashCalculator calculator;   // 시드 점유 전략·원장 목록, 미배정 현금
    private final MarketDataClient marketData;           // 화면용 현재가(공용 시세)

    // 계좌 원장 합산 조회 — 소유권 검증 포함
    public AccountLedgerTotals get(UUID accountId, UUID requesterId) {
        Account account = accountPort.requireOwnedAccount(accountId, requesterId);
        Currency currency = account.broker().getCurrency(); // 계좌 통화 — 반올림 scale 기준
        List<SeedHolder> holders = calculator.seedHolders(accountId); // ARCHIVED 제외 — ledger()의 합계 기준과 같다
        Map<StrategyTicker, BigDecimal> prices = heldPrices(holders, "원장 평가금 시세 조회: accountId=" + account.id());
        AccountLedger ledger = ledger(holders, prices, currency); // 예수금·평가금 합산·반올림은 관리자 계좌 목록과 한 곳에서
        BigDecimal reserved = UnassignedCashCalculator.reserved(holders); // 미배정 현금은 반올림 전 값으로 뺀다
        return new AccountLedgerTotals(currency, ledger.deposit(), ledger.evaluation(),
                unassignedCash(account, reserved, currency));
    }

    // 여러 계좌의 원장 — 관리자 계좌 목록용, 소유권 검증 없음(호출부가 관리자 권한을 확인한다)
    // 계좌 수와 무관하게 최신 사이클·최신 원장 쿼리 2번과 시세 호출 1번(보유가 하나도 없으면 0번)
    // currencyByAccountId의 계좌마다 결과를 하나씩 만든다 — 전략이 없는 계좌는 합계 0·전략 없음
    public Map<UUID, AccountLedger> ledgersOf(Map<UUID, List<Strategy>> strategiesByAccountId,
                                              Map<UUID, Currency> currencyByAccountId) {
        List<Strategy> strategies = currencyByAccountId.keySet().stream()
                .flatMap(id -> strategiesByAccountId.getOrDefault(id, List.of()).stream())
                .toList();
        Map<UUID, SeedHolder> holderByStrategyId = calculator.withLatest(strategies).stream()
                .collect(Collectors.toMap(h -> h.strategy().id(), Function.identity()));
        Map<StrategyTicker, BigDecimal> prices = heldPrices(holderByStrategyId.values(),
                "관리자 계좌 원장 평가금 시세 조회: accounts=" + currencyByAccountId.size());

        Map<UUID, AccountLedger> ledgers = new LinkedHashMap<>();
        currencyByAccountId.forEach((accountId, currency) -> {
            List<SeedHolder> holders = strategiesByAccountId.getOrDefault(accountId, List.of()).stream()
                    .map(s -> holderByStrategyId.get(s.id()))
                    .toList();
            ledgers.put(accountId, ledger(holders, prices, currency));
        });
        return ledgers;
    }

    // 합계는 시드 점유 전략(ARCHIVED 제외)만, 전략별 원장은 전부
    private static AccountLedger ledger(List<SeedHolder> holders, Map<StrategyTicker, BigDecimal> prices, Currency currency) {
        List<SeedHolder> occupying = holders.stream().filter(h -> !h.strategy().isArchived()).toList();
        Map<UUID, StrategyLedger> byStrategy = new LinkedHashMap<>();
        for (SeedHolder h : holders) {
            byStrategy.put(h.strategy().id(), new StrategyLedger(
                    h.holdings(),
                    h.latest() == null ? null : h.latest().avgPrice(),
                    currency.round(h.deposit()),
                    roundOrNull(evaluation(h, prices), currency)));
        }
        return new AccountLedger(currency, currency.round(UnassignedCashCalculator.reserved(occupying)),
                roundOrNull(totalEvaluation(occupying, prices), currency), byStrategy);
    }

    // 보유가 있는 종목만 중복 없이(enum 순서) 한 번에 조회 — 보유가 없으면 호출하지 않는다, 실패는 빈 맵(평가금 null)
    private Map<StrategyTicker, BigDecimal> heldPrices(Collection<SeedHolder> holders, String label) {
        Set<StrategyTicker> held = EnumSet.noneOf(StrategyTicker.class);
        for (SeedHolder h : holders) {
            if (h.holdings().signum() > 0) held.add(h.strategy().ticker());
        }
        if (held.isEmpty()) return Map.of();
        List<StrategyTicker> tickers = List.copyOf(held);
        return BrokerCallGuard.tryGet(label, () -> marketData.latestPrices(tickers)).orElse(Map.of());
    }

    // 보유 × 현재가 — 보유가 없으면 0, 가격이 없으면 null
    private static @Nullable BigDecimal evaluation(SeedHolder h, Map<StrategyTicker, BigDecimal> prices) {
        if (h.holdings().signum() <= 0) return BigDecimal.ZERO;
        BigDecimal price = prices.get(h.strategy().ticker());
        return price == null ? null : h.holdings().multiply(price);
    }

    // 전략별 평가금 합 — 하나라도 null이면 null (부분합 금지)
    private static @Nullable BigDecimal totalEvaluation(List<SeedHolder> holders, Map<StrategyTicker, BigDecimal> prices) {
        BigDecimal sum = BigDecimal.ZERO;
        for (SeedHolder h : holders) {
            BigDecimal value = evaluation(h, prices);
            if (value == null) return null;
            sum = sum.add(value);
        }
        return sum;
    }

    private static @Nullable BigDecimal roundOrNull(@Nullable BigDecimal amount, Currency currency) {
        return amount == null ? null : currency.round(amount);
    }

    // MOCK 계좌·조회 실패·증권사가 금액을 주지 않으면 null
    private @Nullable BigDecimal unassignedCash(Account account, BigDecimal reserved, Currency currency) {
        if (!UnassignedCashCalculator.applies(account.broker())) return null;
        return BrokerCallGuard.tryGet("원장 미배정 현금 조회: accountId=" + account.id(),
                        () -> calculator.available(account.toBrokerRef(), reserved))
                .map(currency::round).orElse(null);
    }
}
