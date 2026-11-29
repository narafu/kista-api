package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCyclePageQuery;
import com.kista.tradingcore.trading.application.port.output.StrategyCyclePort;
import jakarta.persistence.EntityManager;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
class StrategyCyclePersistenceAdapter implements StrategyCyclePort {

    private final StrategyCycleJpaRepository jpaRepository;
    private final EntityManager entityManager; // 동적 조건 native 조회
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    @Override
    public StrategyCycle save(StrategyCycle cycle) {
        return toDomain(jpaRepository.save(toEntity(cycle)));
    }

    @Override
    public void lockForUpdate(UUID cycleId) {
        // 존재 여부와 무관하게 잠금만 목적 — 호출부가 활성 트랜잭션 안에서 호출해야 잠금이 커밋까지 유지됨
        jpaRepository.lockById(cycleId);
    }

    @Override
    public Optional<StrategyCycle> findLatestByStrategyId(UUID strategyId) {
        // @SQLRestriction 적용 — deleted_at IS NULL 중 createdAt 최신 1건
        return jpaRepository.findTop1ByStrategyIdOrderByCreatedAtDesc(strategyId)
                .map(this::toDomain);
    }

    @Override
    public Optional<StrategyCycle> findFirstByStrategyId(UUID strategyId) {
        // @SQLRestriction 적용 — deleted_at IS NULL 중 createdAt 가장 오래된 1건
        return jpaRepository.findTop1ByStrategyIdOrderByCreatedAtAsc(strategyId)
                .map(this::toDomain);
    }

    @Override
    public void markEnded(UUID cycleId, BigDecimal endAmount, LocalDate endDate) {
        // 사이클 종료 기록
        mutate(cycleId, e -> {
            e.setEndAmount(endAmount);
            e.setEndDate(endDate);
        });
        // 종료 뒤 같은 트랜잭션에서 새 사이클을 여는 경로(VR 롤오버·재설정)가 있다 — 커밋 flush는 INSERT가 UPDATE보다 먼저라 uq_strategy_cycle_open 위반이 된다
        jpaRepository.flush();
    }

    @Override
    public void updateStrategyVersion(UUID cycleId, UUID strategyVersionId) {
        mutate(cycleId, e -> e.setStrategyVersionId(strategyVersionId));
    }

    @Override
    public void updateStartAmount(UUID cycleId, BigDecimal startAmount) {
        // 시드 수정
        mutate(cycleId, e -> e.setStartAmount(startAmount));
    }

    // 사이클 엔티티 조회 → 변경 → 명시적 save (dirty checking 대신 명시적 저장 유지)
    private void mutate(UUID cycleId, Consumer<StrategyCycleEntity> change) {
        StrategyCycleEntity e = jpaRepository.findById(cycleId)
                .orElseThrow(() -> new IllegalStateException("사이클을 찾을 수 없습니다."));
        change.accept(e);
        jpaRepository.save(e);
    }

    @Override
    public List<StrategyCycle> findByStrategyIds(Collection<UUID> strategyIds) {
        if (strategyIds.isEmpty()) return List.of();
        return jpaRepository.findByStrategyIdInAndDeletedAtIsNullOrderByCreatedAtAsc(strategyIds)
                .stream().map(this::toDomain).toList();
    }

    @Override
    public List<StrategyCycle> findPageByUser(StrategyCyclePageQuery q) {
        // native는 @SQLRestriction이 적용되지 않아 사이클·전략·계좌 deleted_at을 직접 건다
        StringBuilder sql = new StringBuilder("""
                SELECT sc.* FROM trading.strategy_cycle sc
                JOIN trading.strategy s ON sc.strategy_id = s.id AND s.deleted_at IS NULL
                JOIN trading.accounts a ON s.account_id = a.id AND a.deleted_at IS NULL
                WHERE a.user_id = :userId AND sc.deleted_at IS NULL
                """);
        Map<String, Object> params = new HashMap<>();
        params.put("userId", q.userId());
        // 필터는 있는 것만 조건으로 붙인다(조건 문자열은 고정 리터럴, 값은 전부 바인딩)
        if (q.type() != null) {
            sql.append(" AND s.type = :type");
            params.put("type", q.type().name());
        }
        if (q.accountId() != null) {
            sql.append(" AND s.account_id = :accountId");
            params.put("accountId", q.accountId());
        }
        if (q.ticker() != null) {
            sql.append(" AND s.ticker = :ticker");
            params.put("ticker", q.ticker().name());
        }
        // 종료 = end_amount·end_date 둘 다 기록 (CycleView.closed()와 같은 정의)
        if (q.closed() != null) {
            sql.append(q.closed()
                    ? " AND sc.end_amount IS NOT NULL AND sc.end_date IS NOT NULL"
                    : " AND (sc.end_amount IS NULL OR sc.end_date IS NULL)");
        }
        // keyset: 정렬(created_at DESC, id DESC)상 커서 행 다음만
        if (q.afterCreatedAt() != null) {
            sql.append(" AND (sc.created_at, sc.id) < (:afterCreatedAt, :afterId)");
            params.put("afterCreatedAt", q.afterCreatedAt());
            params.put("afterId", q.afterId());
        }
        sql.append(" ORDER BY sc.created_at DESC, sc.id DESC LIMIT :limit");
        params.put("limit", q.limit());
        var query = entityManager.createNativeQuery(sql.toString(), StrategyCycleEntity.class);
        params.forEach(query::setParameter);
        @SuppressWarnings("unchecked")
        List<StrategyCycleEntity> rows = query.getResultList();
        return rows.stream().map(this::toDomain).toList();
    }

    @Override
    public Map<UUID, StrategyCycle> findLatestByStrategyIds(Collection<UUID> strategyIds) {
        if (strategyIds.isEmpty()) return Map.of();
        return jpaRepository.findLatestByStrategyIdIn(strategyIds).stream()
                .map(this::toDomain)
                .collect(Collectors.toMap(StrategyCycle::strategyId, c -> c));
    }

    @Override
    public void deleteByStrategyId(UUID strategyId) {
        jpaRepository.softDeleteByStrategyId(strategyId, Instant.now(clock));
    }

    @Override
    public void deleteByAccountId(UUID accountId) {
        jpaRepository.softDeleteByAccountId(accountId, Instant.now(clock));
    }

    @Override
    public void deleteByUserId(UUID userId) {
        jpaRepository.softDeleteByUserId(userId, Instant.now(clock));
    }

    private StrategyCycle toDomain(StrategyCycleEntity e) {
        return new StrategyCycle(
                e.getId(), e.getStrategyId(), e.getStrategyVersionId(),
                e.getStartAmount(), e.getOpenAmount(), e.getEndAmount(), e.getStartDate(), e.getEndDate(),
                e.getCreatedAt(), e.getDeletedAt()
        );
    }

    private StrategyCycleEntity toEntity(StrategyCycle c) {
        StrategyCycleEntity e = new StrategyCycleEntity();
        e.setId(c.id()); // null이면 @UuidGenerator가 UUID v7 생성
        e.setStrategyId(c.strategyId());
        e.setStrategyVersionId(c.strategyVersionId());
        e.setStartAmount(c.startAmount());
        e.setOpenAmount(c.openAmount());
        e.setEndAmount(c.endAmount());
        e.setStartDate(c.startDate());
        e.setEndDate(c.endDate());
        return e;
    }
}
