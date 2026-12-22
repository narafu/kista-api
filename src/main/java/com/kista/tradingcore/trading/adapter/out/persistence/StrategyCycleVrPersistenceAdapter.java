package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.trading.domain.model.VrRolloverHoldReason;
import com.kista.tradingcore.trading.application.port.output.StrategyCycleVrPort;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
class StrategyCycleVrPersistenceAdapter implements StrategyCycleVrPort {

    private final StrategyCycleVrJpaRepository jpaRepository;

    @Override
    public StrategyCycleVrDetail save(StrategyCycleVrDetail detail) {
        return toDomain(jpaRepository.save(toEntity(detail)));
    }

    @Override
    public boolean markRolloverHold(UUID strategyCycleId, VrRolloverHoldReason reason) {
        StrategyCycleVrEntity entity = jpaRepository.findById(strategyCycleId)
                .orElseThrow(() -> new NoSuchElementException("VR 사이클 상세가 없습니다: cycleId=" + strategyCycleId));
        if (entity.getRolloverHoldReason() == reason) return false;
        entity.setRolloverHoldReason(reason);
        jpaRepository.save(entity);
        return true;
    }

    @Override
    public Optional<StrategyCycleVrDetail> findByCycleId(UUID strategyCycleId) {
        return jpaRepository.findById(strategyCycleId).map(this::toDomain);
    }

    @Override
    public Map<UUID, StrategyCycleVrDetail> findByCycleIds(Collection<UUID> cycleIds) {
        if (cycleIds.isEmpty()) return Map.of();
        return jpaRepository.findAllById(cycleIds).stream()
                .map(this::toDomain)
                .collect(Collectors.toMap(StrategyCycleVrDetail::strategyCycleId, d -> d));
    }

    private StrategyCycleVrDetail toDomain(StrategyCycleVrEntity entity) {
        return new StrategyCycleVrDetail(
                entity.getStrategyCycleId(),
                entity.getValue(),
                entity.getGradient(),
                entity.getPoolLimitRate(),
                entity.getRampWeeks() != null ? entity.getRampWeeks().longValue() : null
        );
    }

    private StrategyCycleVrEntity toEntity(StrategyCycleVrDetail detail) {
        // find-or-create upsert — strategy_cycle_id PK 기준
        StrategyCycleVrEntity entity = PersistenceSupport.findOrCreate(
                detail.strategyCycleId(), jpaRepository, StrategyCycleVrEntity::new);
        entity.setStrategyCycleId(detail.strategyCycleId());
        entity.setValue(detail.value());
        entity.setGradient(detail.gradient());
        entity.setPoolLimitRate(detail.poolLimitRate());
        entity.setRampWeeks(detail.rampWeeks() != null ? Math.toIntExact(detail.rampWeeks()) : null);
        return entity;
    }
}
