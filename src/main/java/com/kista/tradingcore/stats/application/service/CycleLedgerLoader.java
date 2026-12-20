package com.kista.tradingcore.stats.application.service;

import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.trading.application.port.output.CycleCapitalEventPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCyclePort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.stream.Collectors;

// 통계 계산의 입력 장부 — 계좌·전략·사이클·투자금 이력을 일괄 조회해 CycleView로 묶는다(N+1 방지).
// 요약·곡선·사이클 성과·투자 지수가 같은 조회 규칙을 쓰도록 한곳에 둔다
@Component
class CycleLedgerLoader {

    private final AccountPort accountPort;
    private final StrategyPort strategyPort;
    private final StrategyCyclePort strategyCyclePort;
    private final CycleCapitalEventPort cycleCapitalEventPort; // 투자금 추가·인출 이력 — 과거 원금·자산·장부가 실현손익 복원용

    CycleLedgerLoader(AccountPort accountPort, StrategyPort strategyPort, StrategyCyclePort strategyCyclePort,
                      CycleCapitalEventPort cycleCapitalEventPort) {
        this.accountPort = accountPort;
        this.strategyPort = strategyPort;
        this.strategyCyclePort = strategyCyclePort;
        this.cycleCapitalEventPort = cycleCapitalEventPort;
    }

    // 합산 조회(요약·누적자산추이·포트폴리오 지수)의 입력 — 모의계좌(MOCK)를 뺀 사용자 계좌의 전체 사이클(포트 조회 순서 = 생성순).
    // 통화(broker.getCurrency())는 사이클마다 달고 간다(통화 간 환산 없음)
    List<CycleView> loadExcludingMock(UUID userId) {
        return load(userId, CycleLedgerLoader::isRealAccount);
    }

    // 위와 같고 계좌 통화가 currency인 계좌만
    List<CycleView> loadExcludingMock(UUID userId, Currency currency) {
        return load(userId, account -> isRealAccount(account) && account.broker().getCurrency() == currency);
    }

    private static boolean isRealAccount(Account account) {
        return account.broker() != Broker.MOCK;
    }

    private List<CycleView> load(UUID userId, Predicate<Account> accountFilter) {
        List<Account> accounts = accountPort.findByUserId(userId).stream().filter(accountFilter).toList();
        Map<UUID, Currency> currencyByAccount = accounts.stream()
                .collect(Collectors.toMap(Account::id, a -> a.broker().getCurrency()));
        List<UUID> accountIds = accounts.stream().map(Account::id).toList();
        if (accountIds.isEmpty()) return List.of();
        Map<UUID, Strategy> strategies = strategyPort.findByAccountIds(accountIds).values().stream()
                .flatMap(List::stream)
                .collect(Collectors.toMap(Strategy::id, Function.identity()));
        if (strategies.isEmpty()) return List.of();
        return toViews(strategyCyclePort.findByStrategyIds(strategies.keySet()), strategies,
                strategy -> currencyByAccount.get(strategy.accountId()));
    }

    // 한 전략의 전체 사이클 — 소유 검증은 호출 측이 끝낸 뒤 부른다
    List<CycleView> loadStrategy(Strategy strategy, Currency currency) {
        return toViews(strategyCyclePort.findByStrategyIds(Set.of(strategy.id())),
                Map.of(strategy.id(), strategy), _ -> currency);
    }

    // 이미 읽은 사이클(성과 목록 한 페이지)에 전략·계좌 통화·투자금 이력을 붙인다.
    // 페이지 조회와 이 조회 사이에 전략·계좌가 삭제되면 그 사이클은 뺀다(삭제 표시가 있으면 조회에서 숨는다) — 목록이 NPE로 500이 되지 않게
    List<CycleView> viewsOf(UUID userId, List<StrategyCycle> cycles) {
        Map<UUID, Strategy> strategies = strategyPort.findAllByIds(
                cycles.stream().map(StrategyCycle::strategyId).collect(Collectors.toSet()));
        Map<UUID, Currency> currencyByAccount = accountPort.findByUserId(userId).stream()
                .collect(Collectors.toMap(Account::id, a -> a.broker().getCurrency()));
        List<StrategyCycle> visible = cycles.stream()
                .filter(c -> {
                    Strategy strategy = strategies.get(c.strategyId());
                    return strategy != null && currencyByAccount.containsKey(strategy.accountId());
                })
                .toList();
        return toViews(visible, strategies, strategy -> currencyByAccount.get(strategy.accountId()));
    }

    // 사이클이 없으면 투자금 이력 조회를 건너뛴다
    private List<CycleView> toViews(List<StrategyCycle> cycles, Map<UUID, Strategy> strategies,
                                    Function<Strategy, Currency> currencyOf) {
        if (cycles.isEmpty()) return List.of();
        Map<UUID, List<CycleCapitalEvent>> eventsByCycle = eventsByCycle(cycles.stream().map(StrategyCycle::id).toList());
        return cycles.stream()
                .map(c -> {
                    Strategy strategy = strategies.get(c.strategyId());
                    return new CycleView(c, strategy, eventsByCycle.getOrDefault(c.id(), List.of()),
                            currencyOf.apply(strategy));
                })
                .toList();
    }

    private Map<UUID, List<CycleCapitalEvent>> eventsByCycle(List<UUID> cycleIds) {
        return cycleCapitalEventPort.findByCycleIds(cycleIds).stream()
                .collect(Collectors.groupingBy(CycleCapitalEvent::strategyCycleId));
    }
}
