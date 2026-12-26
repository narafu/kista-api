package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.trading.application.port.output.StrategyCyclePort;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCyclePageQuery;
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.trading.domain.model.VrRolloverHoldReason;
import jakarta.persistence.EntityManager;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

// 사이클 애그리게이트(사이클·VR 사이클 상세·투자금 변경 이력)의 저장소 — Entity·JpaRepository는 이 클래스 뒤에 숨는다
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class StrategyCycleStore implements StrategyCyclePort {

    private final StrategyCycleJpaRepository jpaRepository;
    private final EntityManager entityManager; // 동적 조건 native 조회, 잠금 뒤 재조회
    private final StrategyCycleVrJpaRepository vrRepository; // 옛 상세 테이블 — 쓰기 전용
    private final CycleCapitalEventJpaRepository capitalEventRepository;

    public StrategyCycle save(StrategyCycle cycle) {
        return toDomain(jpaRepository.save(toEntity(cycle)));
    }

    // 사이클 단위 동시 실행 직렬화 — 현재 트랜잭션 종료(커밋/롤백)까지 row lock 보유
    public void lockForUpdate(UUID cycleId) {
        // 존재 여부와 무관하게 잠금만 목적 — 호출부가 활성 트랜잭션 안에서 호출해야 잠금이 커밋까지 유지됨
        // 잠금 전에 같은 트랜잭션이 이 사이클을 읽었으면 잠금 조회도 옛 값을 돌려준다 — 기다리는 동안 커밋된 V·시작 금액·종료 여부를 다시 읽는다
        jpaRepository.lockById(cycleId).ifPresent(entityManager::refresh);
    }

    // 전략의 최신 사이클 행을 잠근다 — 전략 설정 변경(VR 재설정·DCA 규칙)을 배치·투자금 조정·다른 설정 변경과 한 줄로 세운다. 사이클이 없으면 잠그지 않는다
    // 기다리는 동안 새 사이클이 열렸으면 그 사이클을 다시 잠근다. 호출부가 활성 트랜잭션 안에서 부르고, 읽기·검증은 모두 이 뒤에 한다
    public void lockLatestByStrategyId(UUID strategyId) {
        Optional<UUID> expected = findLatestByStrategyId(strategyId).map(StrategyCycle::id);
        for (int attempt = 0; attempt < 2 && expected.isPresent(); attempt++) {
            lockForUpdate(expected.get());
            Optional<UUID> current = findLatestByStrategyId(strategyId).map(StrategyCycle::id);
            if (current.equals(expected)) return;
            expected = current;
        }
        // 두 번 연속 사이클이 바뀌는 일은 롤오버가 하루 한 번이라 없다 — 생기면 다시 시도하게 한다
        if (expected.isPresent()) throw new IllegalStateException("진행 중인 사이클이 방금 바뀌어 처리하지 못했습니다. 다시 시도하면 됩니다.");
    }

    // 전략의 현재 사이클 — createdAt 최신 1건
    public Optional<StrategyCycle> findLatestByStrategyId(UUID strategyId) {
        // createdAt 최신 1건
        return jpaRepository.findTop1ByStrategyIdOrderByCreatedAtDesc(strategyId)
                .map(this::toDomain);
    }

    // 전략의 최초 사이클 — VR 첫 등록 bootstrap 판정에 사용
    public Optional<StrategyCycle> findFirstByStrategyId(UUID strategyId) {
        // createdAt 가장 오래된 1건
        return jpaRepository.findTop1ByStrategyIdOrderByCreatedAtAsc(strategyId)
                .map(this::toDomain);
    }

    // 사이클 종료 기록 — holdings=0 청산 시 종료금액·종료일자 저장
    public void markEnded(UUID cycleId, BigDecimal endAmount, LocalDate endDate) {
        // 사이클 종료 기록
        mutate(cycleId, e -> {
            e.setEndAmount(endAmount);
            e.setEndDate(endDate);
        });
        // 종료 뒤 같은 트랜잭션에서 새 사이클을 여는 경로(VR 롤오버·재설정)가 있다 — 커밋 flush는 INSERT가 UPDATE보다 먼저라 uq_strategy_cycle_open 위반이 된다
        jpaRepository.flush();
    }

    // 시작 전 VR 재설정 — 사이클의 전략 버전 교체(새 버전 FK)
    public void updateStrategyVersion(UUID cycleId, UUID strategyVersionId) {
        mutate(cycleId, e -> e.setStrategyVersionId(strategyVersionId));
    }

    // 투자금 추가·인출 — 사이클 시작금액(startAmount)만 갱신, 개장 평가는 이력 합계로 통계가 더한다
    public void updateStartAmount(UUID cycleId, BigDecimal startAmount) {
        // 시드 수정
        mutate(cycleId, e -> e.setStartAmount(startAmount));
    }

    // 사이클 엔티티 조회 → 변경 → 명시적 save (dirty checking 대신 명시적 저장 유지)
    private void mutate(UUID cycleId, Consumer<StrategyCycleEntity> change) {
        StrategyCycleEntity e = jpaRepository.findLiveById(cycleId)
                .orElseThrow(() -> new IllegalStateException("사이클을 찾을 수 없습니다."));
        change.accept(e);
        jpaRepository.save(e);
    }

    // 여러 전략의 전체 사이클 배치 조회 (통계용) — createdAt 오름차순
    @Override
    public List<StrategyCycle> findByStrategyIds(Collection<UUID> strategyIds) {
        if (strategyIds.isEmpty()) return List.of();
        return jpaRepository.findByStrategyIdInOrderByCreatedAtAsc(strategyIds)
                .stream().map(this::toDomain).toList();
    }

    // 사용자 사이클 성과 목록 keyset 페이지 (created_at DESC, id DESC) — 본인 계좌의 비삭제 전략·사이클만, 필터 AND 적용
    @Override
    public List<StrategyCycle> findPageByUser(StrategyCyclePageQuery q) {
        // 삭제 표시는 루트(전략·계좌)에만 있다 — 사이클의 가시성은 전략이 정한다
        StringBuilder sql = new StringBuilder("""
                SELECT sc.* FROM trading.strategy_cycle sc
                JOIN trading.strategy s ON sc.strategy_id = s.id AND s.deleted_at IS NULL
                JOIN trading.accounts a ON s.account_id = a.id AND a.deleted_at IS NULL
                WHERE a.user_id = :userId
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
        // 종료 = end_amount·end_date 둘 다 기록 — markEnded가 둘을 함께 쓰므로 StrategyCycle.isEnded()(end_date)와 같은 집합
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

    // 여러 전략의 현재 사이클 배치 조회 (목록 조회 N+1 방지) — strategyId 기준 최신 1건씩
    public Map<UUID, StrategyCycle> findLatestByStrategyIds(Collection<UUID> strategyIds) {
        if (strategyIds.isEmpty()) return Map.of();
        return jpaRepository.findLatestByStrategyIdIn(strategyIds).stream()
                .map(this::toDomain)
                .collect(Collectors.toMap(StrategyCycle::strategyId, c -> c));
    }

    // 여러 전략의 최초 사이클 배치 조회 (목록 조회 N+1 방지) — strategyId 기준 최초 1건씩
    public Map<UUID, StrategyCycle> findFirstByStrategyIds(Collection<UUID> strategyIds) {
        if (strategyIds.isEmpty()) return Map.of();
        return jpaRepository.findFirstByStrategyIdIn(strategyIds).stream()
                .map(this::toDomain)
                .collect(Collectors.toMap(StrategyCycle::strategyId, c -> c));
    }

    private StrategyCycle toDomain(StrategyCycleEntity e) {
        return new StrategyCycle(
                e.getId(), e.getStrategyId(), e.getStrategyVersionId(),
                e.getStartAmount(), e.getOpenAmount(), e.getEndAmount(), e.getStartDate(), e.getEndDate(),
                e.getCreatedAt()
        );
    }

    private StrategyCycleEntity toEntity(StrategyCycle c) {
        // 기존 행이면 조회해 고친다 — 새 엔티티로 덮으면 VR 상세 컬럼이 지워진다
        StrategyCycleEntity e = PersistenceSupport.findOrCreate(c.id(), jpaRepository, StrategyCycleEntity::new);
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

    // 전략의 현재 활성 사이클 조회, 없으면 NoSuchElementException(404, ProblemDetailExceptionHandler)
    public StrategyCycle requireLatestByStrategyId(UUID strategyId) {
        return findLatestByStrategyId(strategyId)
                .orElseThrow(() -> new NoSuchElementException("활성 사이클 없음: strategyId=" + strategyId));
    }

    // --- VR 사이클 상세 (strategy_cycle의 vr_* 컬럼) ---

    // VR 사이클 상세 저장 — 사이클 행과 옛 상세 테이블에 함께 쓴다. 옛 테이블은 직전 이미지로 되돌릴 때 필요하고 다음 배포에서 지운다
    @Transactional
    public StrategyCycleVrDetail saveVrDetail(StrategyCycleVrDetail detail) {
        StrategyCycleEntity cycle = jpaRepository.findById(detail.strategyCycleId())
                .orElseThrow(() -> new NoSuchElementException("사이클을 찾을 수 없습니다: cycleId=" + detail.strategyCycleId()));
        cycle.setVrValue(detail.value());
        cycle.setVrGradient(detail.gradient());
        cycle.setVrPoolLimitRate(detail.poolLimitRate());
        cycle.setVrRampWeeks(rampWeeksOf(detail));
        jpaRepository.save(cycle);
        vrRepository.save(toEntity(detail));
        return detail;
    }

    // 롤오버 보류 사유 기록 — 직전 기록과 다르면(처음이거나 사유가 바뀌면) 저장하고 true. 호출측이 사이클 행을 잠근 상태여야 한다
    @Transactional
    public boolean markRolloverHold(UUID strategyCycleId, VrRolloverHoldReason reason) {
        StrategyCycleEntity cycle = jpaRepository.findById(strategyCycleId)
                .filter(c -> c.getVrValue() != null)
                .orElseThrow(() -> new NoSuchElementException("VR 사이클 상세가 없습니다: cycleId=" + strategyCycleId));
        if (cycle.getVrRolloverHoldReason() == reason) return false;
        cycle.setVrRolloverHoldReason(reason);
        jpaRepository.save(cycle);
        // 옛 상세 테이블에도 같은 사유를 남긴다
        vrRepository.findById(strategyCycleId).ifPresent(old -> {
            old.setRolloverHoldReason(reason);
            vrRepository.save(old);
        });
        return true;
    }

    // 사이클 ID 기준 단건 조회
    public Optional<StrategyCycleVrDetail> findVrDetail(UUID strategyCycleId) {
        return jpaRepository.findById(strategyCycleId).flatMap(this::vrDetailOf);
    }

    // 여러 사이클의 VR 상세 배치 조회 (목록 조회 N+1 방지)
    public Map<UUID, StrategyCycleVrDetail> findVrDetails(Collection<UUID> cycleIds) {
        if (cycleIds.isEmpty()) return Map.of();
        return jpaRepository.findAllById(cycleIds).stream()
                .flatMap(c -> vrDetailOf(c).stream())
                .collect(Collectors.toMap(StrategyCycleVrDetail::strategyCycleId, d -> d));
    }

    private Optional<StrategyCycleVrDetail> vrDetailOf(StrategyCycleEntity cycle) {
        if (cycle.getVrValue() == null) return Optional.empty();
        return Optional.of(new StrategyCycleVrDetail(
                cycle.getId(), cycle.getVrValue(), cycle.getVrGradient(), cycle.getVrPoolLimitRate(),
                cycle.getVrRampWeeks() != null ? cycle.getVrRampWeeks().longValue() : null));
    }

    private static Integer rampWeeksOf(StrategyCycleVrDetail detail) {
        return detail.rampWeeks() != null ? Math.toIntExact(detail.rampWeeks()) : null;
    }

    private StrategyCycleVrEntity toEntity(StrategyCycleVrDetail detail) {
        // find-or-create upsert — strategy_cycle_id PK 기준
        StrategyCycleVrEntity entity = PersistenceSupport.findOrCreate(
                detail.strategyCycleId(), vrRepository, StrategyCycleVrEntity::new);
        entity.setStrategyCycleId(detail.strategyCycleId());
        entity.setValue(detail.value());
        entity.setGradient(detail.gradient());
        entity.setPoolLimitRate(detail.poolLimitRate());
        entity.setRampWeeks(rampWeeksOf(detail));
        return entity;
    }

    // --- 투자금 변경 이력 (cycle_capital_event) ---

    public CycleCapitalEvent saveCapitalEvent(CycleCapitalEvent event) {
        return toDomain(capitalEventRepository.save(toEntity(event)));
    }

    // occurredAt 오름차순, 빈 입력이면 DB 조회 없이 빈 목록
    @Override
    public List<CycleCapitalEvent> findCapitalEvents(Collection<UUID> cycleIds) {
        if (cycleIds.isEmpty()) return List.of();
        return capitalEventRepository.findByStrategyCycleIdInOrderByOccurredAtAsc(cycleIds).stream()
                .map(this::toDomain).toList();
    }

    private CycleCapitalEventEntity toEntity(CycleCapitalEvent e) {
        CycleCapitalEventEntity entity = new CycleCapitalEventEntity();
        entity.setId(e.id());
        entity.setStrategyCycleId(e.strategyCycleId());
        entity.setCyclePositionId(e.cyclePositionId());
        entity.setKind(e.kind());
        entity.setDepositDelta(e.depositDelta());
        entity.setHoldingsDelta(e.holdingsDelta());
        entity.setPrincipalDelta(e.principalDelta());
        entity.setOccurredAt(e.occurredAt());
        return entity;
    }

    private CycleCapitalEvent toDomain(CycleCapitalEventEntity e) {
        return new CycleCapitalEvent(e.getId(), e.getStrategyCycleId(), e.getCyclePositionId(), e.getKind(),
                e.getDepositDelta(), e.getHoldingsDelta(), e.getPrincipalDelta(), e.getOccurredAt());
    }
}
