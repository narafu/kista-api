package com.kista.tradingcore.trading.application.service.support;

import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.broker.application.port.output.MarginPort;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// 계좌 미배정 현금(계좌 통화) = 주문 가능 현금 − 계좌 전략들의 최신 원장(deposit) 합 — 전략 등록 폼 가용 예수금 경고용
// 주문 가능 현금: 증권사 USD 매수가능금액
// 미체결 BUY는 각 전략 원장 예수금이 체결 전까지 그대로 들고 있어 따로 빼지 않는다 — 접수(PLACED)분은 증권사 쪽에서도 빠져 보수적으로 이중 차감된다
@Component
@RequiredArgsConstructor
public class UnassignedCashCalculator {

    private final StrategyStore strategyStore;
    private final StrategyCycleStore strategyCycleStore;
    private final CyclePositionStore cyclePositionStore;
    private final MarginPort marginPort;

    // MOCK은 잔고가 고정값이라 무의미
    public static boolean applies(Broker broker) {
        return broker != Broker.MOCK;
    }

    // 시드 점유 전략(ARCHIVED 제외)과 각 전략의 최신 원장 — 원장 합산·미배정 계산이 한 번 읽은 목록을 공유한다
    public record SeedHolder(Strategy strategy, @Nullable CyclePosition latest, @Nullable StrategyCycle cycle) {
        // 최신 원장이 없으면 예수금 0
        public BigDecimal deposit() {
            return latest == null ? BigDecimal.ZERO : latest.deposit();
        }

        // 시드로 점유한 예수금 — 끝난 사이클은 재개 때 쓸 다음 시드만 점유한다(재투자 비율 밖 수익은 미배정 현금)
        public BigDecimal reserved() {
            return cycle != null && cycle.isEnded() ? cycle.nextSeed(strategy.cycleRestart(), cycle.endAmount()) : deposit();
        }

        // 최신 원장이 없으면 보유 0
        public BigDecimal holdings() {
            return latest == null ? BigDecimal.ZERO : latest.holdings();
        }
    }

    public List<SeedHolder> seedHolders(UUID accountId) {
        List<Strategy> holding = strategyStore.findByAccountId(accountId).stream()
                .filter(s -> !s.isArchived()) // 보관 전략의 잔여 예수금은 시드를 점유하지 않는다
                .toList();
        return withLatest(holding);
    }

    // 전략마다 최신 사이클의 최신 원장을 붙인다 — 전략 수와 무관하게 쿼리 2번(최신 사이클 일괄 → 최신 원장 일괄)
    // findLatestOneByStrategyId와 같은 기준: 최신 사이클이 없거나 그 사이클에 원장이 없으면 latest=null
    public List<SeedHolder> withLatest(List<Strategy> strategies) {
        if (strategies.isEmpty()) return List.of();
        Map<UUID, StrategyCycle> cycleByStrategyId =
                strategyCycleStore.findLatestByStrategyIds(strategies.stream().map(Strategy::id).toList());
        Map<UUID, CyclePosition> positionByCycleId = cycleByStrategyId.isEmpty() ? Map.of()
                : cyclePositionStore.findLatestByCycleIds(cycleByStrategyId.values().stream().map(StrategyCycle::id).toList());
        return strategies.stream()
                .map(s -> {
                    StrategyCycle cycle = cycleByStrategyId.get(s.id());
                    return new SeedHolder(s, cycle == null ? null : positionByCycleId.get(cycle.id()), cycle);
                })
                .toList();
    }

    // 시드 점유 전략들의 점유 예수금 합
    public static BigDecimal reserved(List<SeedHolder> holders) {
        return holders.stream().map(SeedHolder::reserved).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    // 주문 가능 현금 − reserved. 증권사가 금액을 주지 않으면 null
    public @Nullable BigDecimal available(BrokerAccountRef ref, BigDecimal reserved) {
        BigDecimal buyable = marginPort.getUsdBuyableAmount(ref);
        return buyable == null ? null : buyable.subtract(reserved);
    }

    // 조회 실패는 예외로 전파, 증권사가 금액을 주지 않으면 null — 호출부가 정책(경고 생략/skip)을 정한다
    // excludedStrategyId: 시드 수정 대상 전략 — 자기 원장은 그 시드로 다시 쓸 수 있어 reserved에서 뺀다(등록은 null)
    public BigDecimal available(UUID accountId, BrokerAccountRef ref, @Nullable UUID excludedStrategyId) {
        List<SeedHolder> others = seedHolders(accountId).stream()
                .filter(h -> !h.strategy().id().equals(excludedStrategyId))
                .toList();
        return available(ref, reserved(others));
    }
}
