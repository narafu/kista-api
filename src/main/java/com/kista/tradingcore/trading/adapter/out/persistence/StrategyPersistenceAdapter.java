package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategySummary;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;

@Component
@RequiredArgsConstructor
class StrategyPersistenceAdapter implements StrategyPort {

    private final StrategyJpaRepository jpaRepository;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    @Override
    public List<Strategy> findByAccountId(UUID accountId) {
        return jpaRepository.findAllByAccountId(accountId).stream()
                .map(this::toDomain)
                .sorted(Strategy.DISPLAY_ORDER) // 계좌 안 전략 표시 순서
                .toList();
    }

    @Override
    public Optional<Strategy> findById(UUID id) {
        return jpaRepository.findById(id).map(this::toDomain);
    }

    @Override
    public List<Strategy> findAllActive(List<UUID> activeUserIds) {
        // 활성 사용자의 ACTIVE 전략 전체 조회 (스케쥴러용) — 빈 IN 목록은 SQL로 보내지 않는다
        if (activeUserIds.isEmpty()) return List.of();
        return jpaRepository.findAllActiveStrategies(activeUserIds).stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    public List<Strategy> findNotActiveWithReportableOrders(LocalDate tradeDate, List<UUID> activeUserIds) {
        if (activeUserIds.isEmpty()) return List.of();
        return jpaRepository.findNotActiveWithReportableOrders(tradeDate, Order.UNKNOWN_LEG, activeUserIds).stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    public Strategy save(Strategy strategy) {
        return toDomain(jpaRepository.save(toEntity(strategy)));
    }

    @Override
    @Transactional // @Modifying JPQL은 자체 트랜잭션이 없고 스케쥴러 경로엔 바깥 트랜잭션도 없다
    public boolean updateStatusUnlessArchived(UUID id, StrategyStatus status) {
        return jpaRepository.updateStatusUnlessArchived(id, status, Instant.now(clock)) > 0;
    }

    @Override
    public boolean lockIfActive(UUID id) {
        return jpaRepository.lockActiveById(id).isPresent(); // 호출부의 트랜잭션 안에서만 잠금이 유지된다
    }

    @Override
    public boolean lockIfPaused(UUID id) {
        return jpaRepository.lockPausedById(id).isPresent(); // 호출부의 트랜잭션 안에서만 잠금이 유지된다
    }

    @Override
    @Transactional
    public boolean updateCycleRestartUnlessArchived(UUID id, CycleRestartPolicy cycleRestart) {
        return jpaRepository.updateCycleRestartUnlessArchived(id, cycleRestart.autoStart(), cycleRestart.reinvestPercent(),
                Instant.now(clock)) > 0;
    }

    @Override
    @Transactional
    public boolean archiveIfPaused(UUID id) {
        return jpaRepository.archiveIfPaused(id, Instant.now(clock)) > 0;
    }

    @Override
    public void delete(UUID id) {
        jpaRepository.softDeleteById(id, Instant.now(clock));
    }

    @Override
    public void deleteByAccountId(UUID accountId) {
        jpaRepository.softDeleteByAccountId(accountId, Instant.now(clock));
    }

    @Override
    public void deleteByUserId(UUID userId) {
        jpaRepository.softDeleteByUserId(userId, Instant.now(clock));
    }

    @Override
    public Map<UUID, List<Strategy>> findByAccountIds(Collection<UUID> accountIds) {
        if (accountIds.isEmpty()) return Map.of();
        return jpaRepository.findAllByAccountIdIn(accountIds).stream()
                .map(this::toDomain)
                .sorted(Strategy.DISPLAY_ORDER) // groupingBy가 계좌별 리스트에 순서 보존
                .collect(Collectors.groupingBy(Strategy::accountId));
    }

    @Override
    public Map<UUID, StrategySummary> findSummariesByCycleIds(Collection<UUID> cycleIds) {
        if (cycleIds.isEmpty()) return Map.of();
        return jpaRepository.findStrategySummariesByCycleIds(cycleIds).stream()
                .collect(Collectors.toMap(
                        StrategyJpaRepository.CycleStrategySummaryProjection::getCycleId,
                        r -> new StrategySummary(
                                r.getStrategyId(),
                                StrategyType.valueOf(r.getStrategyType())
                        )
                ));
    }

    @Override
    public List<Strategy> findByAccountIdAndTicker(UUID accountId, StrategyTicker ticker) {
        return jpaRepository.findAllByAccountIdAndTicker(accountId, ticker).stream().map(this::toDomain).toList();
    }

    @Override
    public Map<UUID, Strategy> findAllByIds(Collection<UUID> strategyIds) {
        if (strategyIds.isEmpty()) return Map.of();
        return jpaRepository.findAllById(strategyIds).stream()
                .collect(Collectors.toMap(StrategyEntity::getId, this::toDomain));
    }

    private Strategy toDomain(StrategyEntity e) {
        return new Strategy(
                e.getId(), e.getAccountId(), e.getType(), e.getStatus(),
                e.getTicker(), new CycleRestartPolicy(e.isCycleAutoStart(), e.getCycleReinvestPercent())
        );
    }

    private StrategyEntity toEntity(Strategy s) {
        StrategyEntity e = PersistenceSupport.findOrCreate(s.id(), jpaRepository, StrategyEntity::new);
        e.setId(s.id()); // null이면 @UuidGenerator가 UUID v7 생성
        e.setAccountId(s.accountId());
        e.setType(s.type());
        e.setStatus(s.status());
        e.setTicker(s.ticker());
        e.setCycleAutoStart(s.cycleRestart().autoStart());
        e.setCycleReinvestPercent(s.cycleRestart().reinvestPercent());
        return e;
    }
}
