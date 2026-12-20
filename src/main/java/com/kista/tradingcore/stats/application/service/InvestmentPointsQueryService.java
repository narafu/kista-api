package com.kista.tradingcore.stats.application.service;

import com.kista.tradingcore.stats.domain.model.InvestmentPointsScope;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.shared.platform.time.KstDays;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.stats.domain.model.InvestmentIndexCalculator;
import com.kista.tradingcore.stats.domain.model.InvestmentPoint;
import com.kista.tradingcore.stats.domain.model.InvestmentPointsResult;
import lombok.RequiredArgsConstructor;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Collectors;
import java.util.Set;
import java.util.UUID;

// api의 벤치마크 비교(BenchmarkService)가 직접 호출하는 투자 성과 조회
@Service
@NamedInterface("api")
@RequiredArgsConstructor
public class InvestmentPointsQueryService {

    private final AccountPort accountPort;
    private final StrategyPort strategyPort;
    private final CycleLedgerLoader ledgerLoader; // 사이클·투자금 이력 — 외부 흐름 분리·행 복원
    private final CyclePositionPort cyclePositionPort;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입
    private final InvestmentIndexCalculator investmentIndexCalculator = new InvestmentIndexCalculator();

    // benchmark가 쓰는 투자 성과 시리즈 조회 — 소유권 검증까지
    // 이 메서드가 담당하므로(authorizeIfStrategyScope 대체) benchmark 쪽은 사전검증을 하지 않는다.
    public InvestmentPointsResult fetch(UUID userId, InvestmentPointsScope scope, UUID strategyId, Currency currency,
                                        LocalDate from, LocalDate to) {
        LocalDate effectiveTo = to != null ? to : LocalDate.now(clock);
        Strategy selectedStrategy = null;
        Currency resultCurrency = currency;
        List<CycleView> views;
        if (scope == InvestmentPointsScope.STRATEGY) {
            selectedStrategy = strategyPort.findByIdOrThrow(strategyId);
            // 소유 검증으로 읽은 계좌의 통화 — 벤치마크가 투자 통화 표기에 쓴다
            resultCurrency = accountPort.requireOwnedAccount(selectedStrategy.accountId(), userId).broker().getCurrency();
            views = ledgerLoader.loadStrategy(selectedStrategy, resultCurrency);
        } else {
            // 포트폴리오 합산은 통화별로 분리한다 — 요청 통화 계좌만(MOCK 제외)
            views = ledgerLoader.loadExcludingMock(userId, currency);
        }

        List<StrategyCycle> cycles = views.stream().map(CycleView::cycle).toList();
        LocalDate effectiveFrom = from != null
                ? from
                : cycles.stream().map(StrategyCycle::startDate).min(LocalDate::compareTo).orElse(effectiveTo);
        Instant toInstant = KstDays.endExclusive(effectiveTo);
        // 포트폴리오는 누적 자산 곡선처럼 합산 대상 사이클의 행만 읽는다(MOCK·다른 통화 계좌 행 제외)
        Set<UUID> cycleIds = cycles.stream().map(StrategyCycle::id).collect(Collectors.toSet());
        List<CyclePosition> rawPositions = scope == InvestmentPointsScope.STRATEGY
                ? cyclePositionPort.findByStrategyAndRange(strategyId, Instant.EPOCH, toInstant)
                : cycleIds.isEmpty() ? List.of() : cyclePositionPort.findByCycleIdsAndRange(cycleIds, Instant.EPOCH, toInstant);

        List<CycleCapitalEvent> events = views.stream().flatMap(v -> v.events().stream()).toList();
        // in-place로 바뀐 행을 이력으로 원본 복원해 추가·인출이 당일 수익률로 새지 않게 한다
        List<CyclePosition> positions = CapitalLedgerTimeline.restore(rawPositions, events);

        List<InvestmentPoint> investmentPoints = investmentIndexCalculator.calculate(
                cycles, positions, events, effectiveFrom, effectiveTo);

        return new InvestmentPointsResult(investmentPoints, effectiveFrom, effectiveTo, selectedStrategy, resultCurrency);
    }
}
