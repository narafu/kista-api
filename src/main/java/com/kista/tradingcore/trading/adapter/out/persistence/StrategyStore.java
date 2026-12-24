package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.DcaStrategyConfig;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyInfiniteDetail;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.domain.model.StrategySummary;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

// 전략 애그리게이트(전략·버전·종류별 버전 상세)의 저장소 — Entity·JpaRepository는 이 클래스 뒤에 숨는다
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class StrategyStore implements StrategyPort {

    private final StrategyJpaRepository jpaRepository;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입
    private final StrategyVersionJpaRepository versionRepository;
    private final StrategyInfiniteJpaRepository infiniteRepository; // 옛 상세 테이블 — 쓰기 전용
    private final StrategyVrVersionJpaRepository vrRepository;       // 옛 상세 테이블 — 쓰기 전용
    private final StrategyDcaRuleJpaRepository dcaRuleRepository;
    private final StrategyDcaConditionJpaRepository dcaConditionRepository; // 규칙별 조건

    @Override
    public List<Strategy> findByAccountId(UUID accountId) {
        return jpaRepository.findAllByAccountId(accountId).stream()
                .map(this::toDomain)
                .sorted(Strategy.DISPLAY_ORDER) // 계좌 안 전략 표시 순서
                .toList();
    }

    public Optional<Strategy> findById(UUID id) {
        return jpaRepository.findById(id).map(this::toDomain);
    }

    // 없으면 NoSuchElementException
    @Override
    public Strategy findByIdOrThrow(UUID strategyId) {
        return findById(strategyId).orElseThrow(
                () -> new NoSuchElementException("전략을 찾을 수 없습니다."));
    }

    // 활성 사용자(activeUserIds) 소유의 ACTIVE 전략 전체 조회 (스케쥴러용) — 목록이 비면 쿼리 없이 빈 목록
    public List<Strategy> findAllActive(List<UUID> activeUserIds) {
        // 활성 사용자의 ACTIVE 전략 전체 조회 (스케쥴러용) — 빈 IN 목록은 SQL로 보내지 않는다
        if (activeUserIds.isEmpty()) return List.of();
        return jpaRepository.findAllActiveStrategies(activeUserIds).stream()
                .map(this::toDomain)
                .toList();
    }

    // PAUSED·ARCHIVED 전략 중 tradeDate에 접수된 주문(외부번호 보유·수동 보정 제외)이 있는 전략 — 마감 리포트 전용(보관 직전 접수분 체결이 원장에 남게)
    public List<Strategy> findNotActiveWithReportableOrders(LocalDate tradeDate, List<UUID> activeUserIds) {
        if (activeUserIds.isEmpty()) return List.of();
        return jpaRepository.findNotActiveWithReportableOrders(tradeDate, Order.UNKNOWN_LEG, activeUserIds).stream()
                .map(this::toDomain)
                .toList();
    }

    public Strategy save(Strategy strategy) {
        return toDomain(jpaRepository.save(toEntity(strategy)));
    }

    // 상태만 조건부 갱신 — 보관(ARCHIVED) 행은 건드리지 않는다. 오래된 스냅샷 save가 보관을 덮어쓰는 경합 방지. 갱신됐으면 true
    @Transactional // @Modifying JPQL은 자체 트랜잭션이 없고 스케쥴러 경로엔 바깥 트랜잭션도 없다
    public boolean updateStatusUnlessArchived(UUID id, StrategyStatus status) {
        return jpaRepository.updateStatusUnlessArchived(id, status, Instant.now(clock)) > 0;
    }

    // ACTIVE·미삭제면 true — 현재 트랜잭션이 끝날 때까지 공유 잠금을 쥐어 그 사이 정지·보관·삭제가 커밋되지 못하게 한다(잠금 순서: 사이클 행 → 전략 행)
    public boolean lockIfActive(UUID id) {
        return jpaRepository.lockActiveById(id).isPresent(); // 호출부의 트랜잭션 안에서만 잠금이 유지된다
    }

    // 재시작 정책만 갱신 — 오래된 스냅샷 save가 status 등 다른 컬럼을 덮어쓰지 않게 한다(보관 행은 건드리지 않는다). 갱신됐으면 true
    @Transactional
    public boolean updateCycleRestartUnlessArchived(UUID id, CycleRestartPolicy cycleRestart) {
        return jpaRepository.updateCycleRestartUnlessArchived(id, cycleRestart.autoStart(), cycleRestart.reinvestPercent(),
                Instant.now(clock)) > 0;
    }

    // PAUSED → ARCHIVED 조건부 확정 — 그 사이 재개 등으로 PAUSED가 아니면 false(덮어쓰지 않는다)
    @Transactional
    public boolean archiveIfPaused(UUID id) {
        return jpaRepository.archiveIfPaused(id, Instant.now(clock)) > 0;
    }

    public void delete(UUID id) {
        jpaRepository.softDeleteById(id, Instant.now(clock));
    }

    public void deleteByAccountId(UUID accountId) {
        jpaRepository.softDeleteByAccountId(accountId, Instant.now(clock));
    }

    public void deleteByUserId(UUID userId) {
        jpaRepository.softDeleteByUserId(userId, Instant.now(clock));
    }

    // 여러 계좌 ID → 전략 목록 배치 조회 (관리자 계좌 목록용) — 보관 포함, 필터를 넣으면 통계에서 보관 전략 성과가 사라진다
    @Override
    public Map<UUID, List<Strategy>> findByAccountIds(Collection<UUID> accountIds) {
        if (accountIds.isEmpty()) return Map.of();
        return jpaRepository.findAllByAccountIdIn(accountIds).stream()
                .map(this::toDomain)
                .sorted(Strategy.DISPLAY_ORDER) // groupingBy가 계좌별 리스트에 순서 보존
                .collect(Collectors.groupingBy(Strategy::accountId));
    }

    // strategy_cycle.id → strategyId + strategy.type 배치 조회 (관리자 거래내역용 — admin이 자체 조립)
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

    // 같은 계좌·종목의 전략 — 등록 중복 규칙(DCA는 방향별 공존) 판정용
    public List<Strategy> findByAccountIdAndTicker(UUID accountId, StrategyTicker ticker) {
        return jpaRepository.findAllByAccountIdAndTicker(accountId, ticker).stream().map(this::toDomain).toList();
    }

    // strategyId 집합 → 전략 배치 조회 (이력 entry의 ticker·type 조립용)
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

    // --- 전략 버전 (strategy_version) ---

    public StrategyVersion saveVersion(StrategyVersion version) {
        return toDomain(versionRepository.save(toEntity(version)));
    }

    public Optional<StrategyVersion> findVersionById(UUID id) {
        return versionRepository.findById(id).map(this::toDomain);
    }

    // 없으면 NoSuchElementException
    public StrategyVersion findVersionByIdOrThrow(UUID id) {
        return findVersionById(id).orElseThrow(
                () -> new NoSuchElementException("전략 버전을 찾을 수 없습니다: " + id));
    }

    public Optional<StrategyVersion> findActiveVersion(UUID strategyId) {
        return versionRepository.findTop1ByStrategyIdOrderByVersionNoDesc(strategyId)
                .map(this::toDomain);
    }

    // 여러 전략의 활성 버전 배치 조회 (목록 조회 N+1 방지) — strategyId 기준 versionNo 최대 1건씩
    public Map<UUID, StrategyVersion> findActiveVersions(Collection<UUID> strategyIds) {
        if (strategyIds.isEmpty()) return Map.of();
        return versionRepository.findActiveByStrategyIdIn(strategyIds).stream()
                .map(this::toDomain)
                .collect(Collectors.toMap(StrategyVersion::strategyId, v -> v));
    }

    public int nextVersionNo(UUID strategyId) {
        return versionRepository.findMaxVersionNoByStrategyId(strategyId) + 1;
    }

    private StrategyVersion toDomain(StrategyVersionEntity entity) {
        return new StrategyVersion(
                entity.getId(),
                entity.getStrategyId(),
                entity.getVersionNo(),
                entity.getCreatedAt()
        );
    }

    private StrategyVersionEntity toEntity(StrategyVersion version) {
        StrategyVersionEntity entity = PersistenceSupport.findOrCreate(version.id(), versionRepository, StrategyVersionEntity::new);
        entity.setId(version.id());
        entity.setStrategyId(version.strategyId());
        entity.setVersionNo(version.versionNo());
        return entity;
    }

    // --- INFINITE 버전 상세 (strategy_version.division_count) ---

    public Optional<StrategyInfiniteDetail> findInfiniteDetail(UUID strategyVersionId) {
        return versionRepository.findById(strategyVersionId).flatMap(this::infiniteDetailOf);
    }

    // 전략의 현재 버전 상세 — 현재 버전에 상세가 없으면 옛 버전으로 내려가지 않고 빈 값
    public Optional<StrategyInfiniteDetail> findActiveInfiniteDetail(UUID strategyId) {
        return versionRepository.findTop1ByStrategyIdOrderByVersionNoDesc(strategyId).flatMap(this::infiniteDetailOf);
    }

    // 여러 버전의 INFINITE 상세 배치 조회 (목록 조회 N+1 방지)
    public Map<UUID, StrategyInfiniteDetail> findInfiniteDetails(Collection<UUID> strategyVersionIds) {
        if (strategyVersionIds.isEmpty()) return Map.of();
        return versionRepository.findAllById(strategyVersionIds).stream()
                .flatMap(v -> infiniteDetailOf(v).stream())
                .collect(Collectors.toMap(StrategyInfiniteDetail::strategyVersionId, d -> d));
    }

    // 버전 행과 옛 상세 테이블에 함께 쓴다 — 옛 테이블은 직전 이미지로 되돌릴 때 필요하고 다음 배포에서 지운다
    @Transactional
    public StrategyInfiniteDetail saveInfiniteDetail(StrategyInfiniteDetail detail) {
        StrategyVersionEntity version = requireVersion(detail.strategyVersionId());
        version.setDivisionCount(detail.divisionCount());
        versionRepository.save(version);
        infiniteRepository.save(toEntity(detail));
        return detail;
    }

    private Optional<StrategyInfiniteDetail> infiniteDetailOf(StrategyVersionEntity version) {
        return Optional.ofNullable(version.getDivisionCount()).map(n -> new StrategyInfiniteDetail(version.getId(), n));
    }

    private StrategyInfiniteEntity toEntity(StrategyInfiniteDetail detail) {
        StrategyInfiniteEntity entity = PersistenceSupport.findOrCreate(detail.strategyVersionId(), infiniteRepository, StrategyInfiniteEntity::new);
        entity.setStrategyVersionId(detail.strategyVersionId());
        entity.setDivisionCount(detail.divisionCount());
        return entity;
    }

    // --- VR 버전 상세 (strategy_version의 VR 컬럼) ---

    // VR 상세 저장 — 버전 행과 옛 상세 테이블에 함께 쓴다(saveInfiniteDetail과 같은 이유)
    @Transactional
    public StrategyVrDetail saveVrDetail(StrategyVrDetail detail) {
        StrategyVersionEntity version = requireVersion(detail.strategyVersionId());
        version.setIntervalWeeks(detail.intervalWeeks());
        version.setBandWidth(detail.bandWidth());
        version.setRecurringAmount(detail.recurringAmount());
        version.setInitialGradient(detail.initialGradient());
        version.setGGraceWeeks(detail.gGraceWeeks());
        version.setGStepWeeks(detail.gStepWeeks());
        version.setGMax(detail.gMax());
        version.setInitialPoolLimitRate(detail.initialPoolLimitRate());
        version.setPGraceWeeks(detail.pGraceWeeks());
        version.setPStepWeeks(detail.pStepWeeks());
        version.setPoolLimitFloor(detail.poolLimitFloor());
        versionRepository.save(version);
        vrRepository.save(toEntity(detail));
        return detail;
    }

    // 버전 ID 기준 단건 조회
    public Optional<StrategyVrDetail> findVrDetail(UUID strategyVersionId) {
        return versionRepository.findById(strategyVersionId).flatMap(this::vrDetailOf);
    }

    // 전략의 활성 버전 VR 상세 조회 (version_no 최대 버전)
    public Optional<StrategyVrDetail> findActiveVrDetail(UUID strategyId) {
        return versionRepository.findTop1ByStrategyIdOrderByVersionNoDesc(strategyId).flatMap(this::vrDetailOf);
    }

    // 여러 버전의 VR 상세 배치 조회 (목록 조회 N+1 방지)
    public Map<UUID, StrategyVrDetail> findVrDetails(Collection<UUID> strategyVersionIds) {
        if (strategyVersionIds.isEmpty()) return Map.of();
        return versionRepository.findAllById(strategyVersionIds).stream()
                .flatMap(v -> vrDetailOf(v).stream())
                .collect(Collectors.toMap(StrategyVrDetail::strategyVersionId, d -> d));
    }

    // 상세를 붙일 버전 행 — 버전을 먼저 저장한 뒤 상세를 저장한다
    private StrategyVersionEntity requireVersion(UUID id) {
        return versionRepository.findById(id)
                .orElseThrow(() -> new NoSuchElementException("전략 버전을 찾을 수 없습니다: " + id));
    }

    private Optional<StrategyVrDetail> vrDetailOf(StrategyVersionEntity version) {
        if (version.getIntervalWeeks() == null) return Optional.empty();
        return Optional.of(new StrategyVrDetail(
                version.getId(),
                version.getIntervalWeeks(),
                version.getBandWidth(),
                version.getRecurringAmount(),
                version.getInitialGradient(),
                version.getGGraceWeeks(),
                version.getGStepWeeks(),
                version.getGMax(),
                version.getInitialPoolLimitRate(),
                version.getPGraceWeeks(),
                version.getPStepWeeks(),
                version.getPoolLimitFloor()
        ));
    }

    private StrategyVrVersionEntity toEntity(StrategyVrDetail detail) {
        // find-or-create upsert — strategy_version_id PK 기준
        StrategyVrVersionEntity entity = PersistenceSupport.findOrCreate(
                detail.strategyVersionId(), vrRepository, StrategyVrVersionEntity::new);
        entity.setStrategyVersionId(detail.strategyVersionId());
        entity.setIntervalWeeks(detail.intervalWeeks());
        entity.setBandWidth(detail.bandWidth());
        entity.setRecurringAmount(detail.recurringAmount());
        entity.setInitialGradient(detail.initialGradient());
        entity.setGGraceWeeks(detail.gGraceWeeks());
        entity.setGStepWeeks(detail.gStepWeeks());
        entity.setGMax(detail.gMax());
        entity.setInitialPoolLimitRate(detail.initialPoolLimitRate());
        entity.setPGraceWeeks(detail.pGraceWeeks());
        entity.setPStepWeeks(detail.pStepWeeks());
        entity.setPoolLimitFloor(detail.poolLimitFloor());
        return entity;
    }

    // --- DCA 버전 규칙·조건 (strategy_dca_rule·strategy_dca_condition) ---

    // 버전 규칙 저장 (같은 버전 재저장은 교체) — ruleKey는 호출부가 확정해 넘긴다
    @Transactional
    public DcaStrategyConfig saveDcaConfig(UUID strategyVersionId, DcaStrategyConfig config) {
        // 버전 규칙 교체 — 즉시 삭제(조건은 CASCADE) 후 입력 순서대로 insert
        dcaRuleRepository.deleteAllByStrategyVersionId(strategyVersionId);
        List<DcaRule> rules = config.rules();
        List<StrategyDcaRuleEntity> savedRules = dcaRuleRepository.saveAll(IntStream.range(0, rules.size())
                .mapToObj(i -> StrategyDcaRuleEntity.of(strategyVersionId, i, rules.get(i))).toList());
        List<StrategyDcaConditionEntity> conditions = dcaConditionRepository.saveAll(IntStream.range(0, rules.size())
                .boxed()
                .flatMap(i -> IntStream.range(0, rules.get(i).conditions().size()).mapToObj(j ->
                        StrategyDcaConditionEntity.of(savedRules.get(i).getId(), j, rules.get(i).conditions().get(j))))
                .toList());
        return toDomain(savedRules, conditions);
    }

    // 전략의 활성 버전 DCA 설정 조회 (version_no 최대 버전)
    public Optional<DcaStrategyConfig> findActiveDcaConfig(UUID strategyId) {
        return Optional.ofNullable(findActiveDcaConfigs(List.of(strategyId)).get(strategyId));
    }

    // 여러 전략의 활성 DCA 설정 배치 조회 — 키는 strategyId
    public Map<UUID, DcaStrategyConfig> findActiveDcaConfigs(Collection<UUID> strategyIds) {
        if (strategyIds.isEmpty()) return Map.of();
        // 활성 versionId 링크 → 규칙·조건 일괄 조회(각 1회, N+1 방지) → strategyId 키로 조립
        var links = dcaRuleRepository.findActiveLinks(strategyIds);
        if (links.isEmpty()) return Map.of(); // 활성 버전이 없으면 후속 IN 쿼리 생략
        List<StrategyDcaRuleEntity> rules = dcaRuleRepository.findByStrategyVersionIdInOrderBySortOrderAsc(
                links.stream().map(StrategyDcaRuleJpaRepository.StrategyVersionLink::getStrategyVersionId).toList());
        List<StrategyDcaConditionEntity> conditions = dcaConditionRepository.findByRuleIdInOrderBySortOrderAsc(
                rules.stream().map(StrategyDcaRuleEntity::getId).toList());
        Map<UUID, List<StrategyDcaRuleEntity>> rulesByVersion = rules.stream()
                .collect(Collectors.groupingBy(StrategyDcaRuleEntity::getStrategyVersionId));
        return links.stream().collect(Collectors.toMap(
                StrategyDcaRuleJpaRepository.StrategyVersionLink::getStrategyId,
                l -> toDomain(rulesByVersion.get(l.getStrategyVersionId()), conditions)));
    }

    // 규칙(sort_order 순) + 조건(규칙별 sort_order 순) → 설정
    private DcaStrategyConfig toDomain(List<StrategyDcaRuleEntity> rules, List<StrategyDcaConditionEntity> conditions) {
        Map<UUID, List<StrategyDcaConditionEntity>> byRule = conditions.stream()
                .collect(Collectors.groupingBy(StrategyDcaConditionEntity::getRuleId));
        return new DcaStrategyConfig(rules.stream()
                .map(r -> r.toDomain(byRule.getOrDefault(r.getId(), List.of()).stream()
                        .map(StrategyDcaConditionEntity::toDomain).toList()))
                .toList());
    }
}
