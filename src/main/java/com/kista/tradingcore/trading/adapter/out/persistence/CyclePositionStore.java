package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.trading.domain.model.CycleHistoryQuery;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.CyclePositionHistoryEntry;
import com.kista.tradingcore.trading.domain.model.CyclePositionInfiniteDetail;
import com.kista.tradingcore.trading.domain.model.Strategy;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

// 포지션 원장(포지션·INFINITE 상세)의 저장소 — Entity·JpaRepository는 이 클래스 뒤에 숨는다
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class CyclePositionStore implements CyclePositionPort {

    private final CyclePositionJpaRepository positionRepo;
    private final StrategyCycleJpaRepository cycleRepo; // strategy_cycle 조인: 현재 사이클 조회
    private final StrategyStore strategyStore;          // ticker 조회: strategy_cycle → strategy
    private final SplitApplicationJpaRepository splitApplicationRepo; // 이력의 분할 환산 행 판별

    public CyclePosition save(CyclePosition position) {
        return toDomain(positionRepo.save(toEntity(position)));
    }

    // 전략 기준 현재 포지션 조회 (strategy → strategy_cycle → cycle_position 조인)
    // 최신 cycle_position.createdAt 순 limit건 반환
    public List<CyclePosition> findLatestByStrategyId(UUID strategyId, int limit) {
        // 현재 사이클(latest strategy_cycle) 의 최신 포지션 N건 반환
        return cycleRepo.findTop1ByStrategyIdOrderByCreatedAtDesc(strategyId)
                .map(sc -> positionRepo.findByStrategyCycleIdOrderByCreatedAtDesc(
                        sc.getId(), PageRequest.of(0, limit)))
                .orElse(List.of())
                .stream()
                .map(this::toDomain)
                .toList();
    }

    // 사이클 ID 기준 최신 N개 포지션 (리버스모드 별지점 계산용 — 최근 closing_price 추출)
    public List<CyclePosition> findLatestByCycleId(UUID cycleId, int limit) {
        // strategy_cycle_id 기준 최신 N건 직접 조회 (리버스모드 별지점 계산용)
        return positionRepo.findByStrategyCycleIdOrderByCreatedAtDesc(cycleId, PageRequest.of(0, limit))
                .stream()
                .map(this::toDomain)
                .toList();
    }

    // INFINITE 상세가 있는 최신 포지션 N건 — 리포트·등록 개장 행만, 수동 보정·로테이션 개장 행 제외(새 사이클은 보유 0 시작이라 리버스 전 창이 리포트 행으로 참)
    public List<CyclePosition> findLatestWithInfiniteDetailByCycleId(UUID cycleId, int limit) {
        return positionRepo.findLatestWithInfiniteDetailByCycleId(cycleId, PageRequest.of(0, limit))
                .stream()
                .map(this::toDomain)
                .toList();
    }

    // 포지션 행 여러 건 — 없는 id는 빠진다
    public List<CyclePosition> findByIds(Collection<UUID> positionIds) {
        return positionRepo.findAllById(positionIds).stream().map(this::toDomain).toList();
    }

    // 사이클 ID 기준 개장 포지션 1건 — 생성일이 가장 오래된 활성 포지션
    public Optional<CyclePosition> findFirstOne(UUID cycleId) {
        return positionRepo.findTop1ByStrategyCycleIdOrderByCreatedAtAsc(cycleId)
                .map(this::toDomain);
    }

    // 여러 사이클의 개장 포지션 배치 조회 (목록 조회 N+1 방지) — cycleId 기준 가장 오래된 1건씩
    public Map<UUID, CyclePosition> findFirstByCycleIds(Collection<UUID> cycleIds) {
        if (cycleIds.isEmpty()) return Map.of();
        return positionRepo.findFirstByStrategyCycleIdIn(cycleIds).stream()
                .map(this::toDomain)
                .collect(Collectors.toMap(CyclePosition::strategyCycleId, p -> p));
    }

    // 여러 사이클의 최신 포지션 배치 조회 (목록 조회 N+1 방지) — cycleId 기준 최신 1건씩
    @Override
    public Map<UUID, CyclePosition> findLatestByCycleIds(Collection<UUID> cycleIds) {
        if (cycleIds.isEmpty()) return Map.of();
        return positionRepo.findLatestByStrategyCycleIdIn(cycleIds).stream()
                .map(this::toDomain)
                .collect(Collectors.toMap(CyclePosition::strategyCycleId, p -> p));
    }

    // 사용자 스코프 스냅샷 범위 조회 (통계 equity curve용) — created_at 오름차순
    // 사이클 ID 목록 스코프 범위 조회 (통계 equity curve type 필터용 — 이미 알고 있는 cycleIds로 DB 조회 자체를 좁힘) — created_at 오름차순
    @Override
    public List<CyclePosition> findByCycleIdsAndRange(Set<UUID> cycleIds, Instant from, Instant to) {
        if (cycleIds.isEmpty()) return List.of(); // 불필요한 쿼리 방지
        return positionRepo.findByCycleIdsAndRange(cycleIds, from, to)
                .stream().map(this::toDomain).toList();
    }

    // 개별 전략 스코프 월별 수익률 계산용 — created_at 오름차순
    @Override
    public List<CyclePosition> findByStrategyAndRange(UUID strategyId, Instant from, Instant to) {
        return positionRepo.findByStrategyIdAndDateRange(strategyId, from, to)
                .stream().map(this::toDomain).toList().reversed();
    }

    // keyset 페이지 조회 (created_at DESC, id DESC) — query.limit건 반환 (hasMore 판단용으로 size+1 전달)
    @Override
    public List<CyclePositionHistoryEntry> findByAccountIdWithCursor(UUID accountId, CycleHistoryQuery q) {
        return toEntries(positionRepo.findByAccountIdWithCursor(accountId, q.from(), q.toExclusive(),
                q.afterCreatedAt(), q.afterId(), PageRequest.of(0, q.limit())));
    }

    public List<CyclePositionHistoryEntry> findByStrategyIdWithCursor(UUID strategyId, CycleHistoryQuery q) {
        Strategy strategy = strategyStore.findById(strategyId).orElse(null);
        List<CyclePositionEntity> entities = positionRepo.findByStrategyIdWithCursor(strategyId, q.from(), q.toExclusive(),
                q.afterCreatedAt(), q.afterId(), PageRequest.of(0, q.limit()));
        Set<UUID> conversionIds = findSplitConversionIds(cycleIdsOf(entities));
        return entities.stream().map(e -> toEntry(e, strategy, conversionIds)).toList();
    }

    // 특정 포지션 행의 잔고(보유·평단·예수금) in-place 갱신 — 투자금 추가용(행·detail 유지)
    public void updateBalance(UUID cyclePositionId, AccountBalance balance) {
        CyclePositionEntity entity = positionRepo.findLiveById(cyclePositionId)
                .orElseThrow(() -> new NoSuchElementException("포지션 이력이 없습니다."));
        entity.setHoldings(balance.holdings());
        entity.setAvgPrice(balance.avgPrice());
        entity.setDeposit(balance.deposit());
        positionRepo.save(entity);
    }

    // cycle_position 목록에서 strategy_cycle → strategy 경유 ticker 맵 구성
    private Map<UUID, Strategy> buildStrategyMapFromPositions(List<CyclePositionEntity> entities) {
        Set<UUID> cycleIds = cycleIdsOf(entities);
        if (cycleIds.isEmpty()) return Map.of();
        // strategy_cycle 1회 조회 후 재사용 (이전: findAllById 3회 호출)
        List<StrategyCycleEntity> cycles = cycleRepo.findAllById(cycleIds);
        // strategy_id → strategy
        Set<UUID> strategyIds = cycles.stream()
                .map(StrategyCycleEntity::getStrategyId)
                .collect(Collectors.toSet());
        Map<UUID, Strategy> strategyMap = strategyStore.findAllByIds(strategyIds);
        // cycleId → strategy 역매핑 (삭제된 전략은 키 없음 — toMap은 null 값을 허용하지 않는다)
        Map<UUID, Strategy> result = new java.util.HashMap<>();
        cycles.forEach(sc -> {
            Strategy s = strategyMap.get(sc.getStrategyId());
            if (s != null) result.put(sc.getId(), s);
        });
        return result;
    }

    // 포지션 목록 → 히스토리 entry 목록 (전략 맵 1회 구성 후 일괄 변환)
    private List<CyclePositionHistoryEntry> toEntries(List<CyclePositionEntity> entities) {
        Map<UUID, Strategy> strategyMap = buildStrategyMapFromPositions(entities);
        Set<UUID> conversionIds = findSplitConversionIds(cycleIdsOf(entities));
        return entities.stream().map(e -> toEntry(e, strategyMap.get(e.getStrategyCycleId()), conversionIds)).toList();
    }

    private static Set<UUID> cycleIdsOf(List<CyclePositionEntity> entities) {
        return entities.stream()
                .map(CyclePositionEntity::getStrategyCycleId)
                .collect(Collectors.toSet());
    }

    // 분할 반영이 추가한 포지션 행 id — 끝수 대금 행은 적용 기록이 가리키지 않아 빠진다
    @Override
    public Set<UUID> findSplitConversionIds(Set<UUID> cycleIds) {
        if (cycleIds.isEmpty()) return Set.of();
        return Set.copyOf(splitApplicationRepo.findConversionPositionIds(cycleIds));
    }

    // strategy가 없으면(삭제 등) accountId·ticker·type null
    private CyclePositionHistoryEntry toEntry(CyclePositionEntity e, Strategy strategy, Set<UUID> conversionIds) {
        return new CyclePositionHistoryEntry(
                e.getId(), strategy != null ? strategy.accountId() : null,
                strategy != null ? strategy.ticker() : null, strategy != null ? strategy.type() : null,
                e.getDeposit(), e.getClosingPrice(), e.getAvgPrice(),
                e.getHoldings(), e.getCreatedAt(), conversionIds.contains(e.getId())
        );
    }

    private CyclePosition toDomain(CyclePositionEntity e) {
        return new CyclePosition(
                e.getId(), e.getStrategyCycleId(),
                e.getDeposit(), e.getClosingPrice(), e.getAvgPrice(),
                e.getHoldings(), e.getCreatedAt()
        );
    }

    private CyclePositionEntity toEntity(CyclePosition p) {
        // 기존 행이면 조회해 고친다 — 새 엔티티로 덮으면 reverse_mode가 지워진다
        CyclePositionEntity e = PersistenceSupport.findOrCreate(p.id(), positionRepo, CyclePositionEntity::new);
        e.setId(p.id()); // null이면 @UuidGenerator가 UUID v7 생성
        e.setStrategyCycleId(p.strategyCycleId());
        e.setDeposit(p.deposit());
        e.setClosingPrice(p.closingPrice());
        e.setAvgPrice(p.avgPrice());
        e.setHoldings(p.holdings());
        return e;
    }

    // 사이클 ID 기준 최신 포지션 1건
    public Optional<CyclePosition> findLatestOne(UUID cycleId) {
        return findLatestByCycleId(cycleId, 1).stream().findFirst();
    }

    // 전략 ID 기준 최신 포지션 1건
    public Optional<CyclePosition> findLatestOneByStrategyId(UUID strategyId) {
        return findLatestByStrategyId(strategyId, 1).stream().findFirst();
    }

    // --- INFINITE 포지션 상세 (cycle_position.reverse_mode) ---

    public List<CyclePositionInfiniteDetail> findLatestInfiniteDetails(UUID cycleId, int limit) {
        return positionRepo.findLatestWithInfiniteDetailByCycleId(cycleId, PageRequest.of(0, limit))
                .stream()
                .map(this::infiniteDetailOf)
                .toList();
    }

    // 사이클별 최신 INFINITE 상세 배치 조회 — 목록 N+1 방지 (키=cycleId)
    public Map<UUID, CyclePositionInfiniteDetail> findLatestInfiniteDetailsByCycleIds(Collection<UUID> cycleIds) {
        if (cycleIds.isEmpty()) return Map.of();
        return positionRepo.findLatestWithInfiniteDetailByCycleIdIn(cycleIds).stream()
                .collect(Collectors.toMap(CyclePositionEntity::getStrategyCycleId, this::infiniteDetailOf));
    }

    // INFINITE 상세 저장 — 이미 있는 포지션 행의 컬럼을 채운다
    @Transactional
    public CyclePositionInfiniteDetail saveInfiniteDetail(CyclePositionInfiniteDetail detail) {
        CyclePositionEntity position = positionRepo.findById(detail.cyclePositionId())
                .orElseThrow(() -> new NoSuchElementException("포지션 이력이 없습니다."));
        position.setReverseMode(detail.isReverseMode());
        positionRepo.save(position);
        return detail;
    }

    // reverse_mode가 있는 행만 넘긴다
    private CyclePositionInfiniteDetail infiniteDetailOf(CyclePositionEntity position) {
        return new CyclePositionInfiniteDetail(position.getId(), position.getReverseMode());
    }
}
