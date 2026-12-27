package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.shared.kernel.Quantities;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.persistence.UuidV7;
import com.kista.tradingcore.trading.domain.model.SplitApplication;
import com.kista.tradingcore.trading.domain.model.SplitApplicationStatus;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import com.kista.tradingcore.trading.domain.model.SplitValues;
import com.kista.tradingcore.trading.domain.model.StockSplit;
import jakarta.persistence.EntityManager;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

// 주식분할과 전략별 적용 기록의 저장소
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class StockSplitStore {

    private final StockSplitJpaRepository splitRepo;
    private final SplitApplicationJpaRepository applicationRepo;
    private final EntityManager entityManager; // 잠금 뒤 재조회

    // id가 없으면 삽입, 있으면 갱신 — 결정한 관리자는 그대로 둔다
    @Transactional
    public StockSplit save(StockSplit split) {
        return toDomain(splitRepo.save(toEntity(split)));
    }

    // 결정한 관리자까지 기록
    @Transactional
    public StockSplit save(StockSplit split, UUID decidedBy) {
        StockSplitEntity entity = toEntity(split);
        entity.setDecidedBy(decidedBy);
        return toDomain(splitRepo.save(entity));
    }

    public Optional<StockSplit> findById(UUID id) {
        return splitRepo.findById(id).map(this::toDomain);
    }

    // 반영·확정·해제·공시 갱신을 한 줄로 세운다 — 호출부의 트랜잭션 안에서 불러야 잠금이 커밋까지 유지된다
    public Optional<StockSplit> lockForUpdate(UUID splitId) {
        // 같은 트랜잭션이 먼저 읽었으면 잠금 조회도 옛 값을 돌려주므로 다시 읽는다
        return splitRepo.lockById(splitId).map(entity -> {
            entityManager.refresh(entity);
            return toDomain(entity);
        });
    }

    // 분할일 내림차순
    public List<StockSplit> findAll() {
        return splitRepo.findAllByOrderByExDateDescTickerAsc().stream().map(this::toDomain).toList();
    }

    // (종목, 분할일)이 이미 있으면 false
    @Transactional
    public boolean insertIfAbsent(StockSplit split) {
        SplitRatio ratio = split.ratio();
        return splitRepo.insertIgnoringConflict(split.id() != null ? split.id() : UuidV7.next(), split.ticker().name(), split.exDate(),
                ratio != null ? ratio.from() : null, ratio != null ? ratio.to() : null,
                split.source().name(), split.externalId(), split.status().name()) == 1;
    }

    // 해제(DISMISSED)한 분할도 포함, 분할일 오름차순
    public List<StockSplit> findByTickersSince(Collection<StrategyTicker> tickers, LocalDate exDateFrom) {
        if (tickers.isEmpty()) return List.of();
        return splitRepo.findByTickerInAndExDateGreaterThanEqualOrderByExDateAsc(tickers, exDateFrom)
                .stream().map(this::toDomain).toList();
    }

    // createdBefore 전에 만든 대상 전략에 PENDING 행을 만든다 — 새로 만든 행 수
    @Transactional
    public int ensurePending(StockSplit split, Instant createdBefore) {
        return applicationRepo.insertPending(split.id(), split.ticker().name(), createdBefore);
    }

    // 반영해야 하는데 아직 반영하지 않은 전략 수 — 발효 전이면 앞으로 대상이 될 전략 수다
    public int countUnapplied(StockSplit split, Instant createdBefore) {
        return applicationRepo.countUnapplied(split.id(), split.ticker().name(), createdBefore);
    }

    public Set<UUID> findPendingStrategyIds(Collection<UUID> strategyIds) {
        return findPendingStrategyIds(strategyIds, null);
    }

    // 분할일이 exDateTo 이하인 분할의 반영을 기다리는 전략 — null이면 분할일을 가리지 않는다
    public Set<UUID> findPendingStrategyIds(Collection<UUID> strategyIds, @Nullable LocalDate exDateTo) {
        if (strategyIds.isEmpty()) return Set.of();
        return Set.copyOf(applicationRepo.findPendingStrategyIds(strategyIds, exDateTo));
    }

    // 분할일이 exDate보다 뒤인 분할을 이미 원장에 반영한 전략
    public Set<UUID> findStrategyIdsAppliedAfter(Collection<UUID> strategyIds, LocalDate exDate) {
        if (strategyIds.isEmpty()) return Set.of();
        return Set.copyOf(applicationRepo.findStrategyIdsAppliedAfter(strategyIds, exDate));
    }

    public Optional<SplitApplication> findApplication(UUID splitId, UUID strategyId) {
        return applicationRepo.findByStockSplitIdAndStrategyId(splitId, strategyId).map(this::toDomain);
    }

    public List<SplitApplication> findApplications(UUID splitId) {
        return applicationRepo.findByStockSplitIdOrderById(splitId).stream().map(this::toDomain).toList();
    }

    // 반영 완료 기록 — 분할일 오름차순
    public Map<StockSplit, SplitApplication> findAppliedByStrategyId(UUID strategyId) {
        Map<UUID, SplitApplication> bySplitId = applicationRepo
                .findByStrategyIdAndStatus(strategyId, SplitApplicationStatus.APPLIED).stream()
                .map(this::toDomain)
                .collect(Collectors.toMap(SplitApplication::stockSplitId, Function.identity()));
        Map<StockSplit, SplitApplication> result = new LinkedHashMap<>();
        splitRepo.findAllById(bySplitId.keySet()).stream()
                .sorted(Comparator.comparing(StockSplitEntity::getExDate))
                .forEach(e -> result.put(toDomain(e), bySplitId.get(e.getId())));
        return result;
    }

    // 분할일이 바뀌면 PENDING만 지운다
    @Transactional
    public void deletePending(UUID splitId) {
        applicationRepo.deletePending(splitId);
    }

    // PENDING에서만 APPLIED로 바꾼다 — 바꿨으면 true
    @Transactional
    public boolean markApplied(SplitApplication applied) {
        SplitValues before = applied.before();
        SplitValues after = applied.applied();
        return applicationRepo.markApplied(applied.id(), applied.strategyCycleId(), applied.cyclePositionId(), applied.cashInLieu(),
                before.holdings(), before.avgPrice(), before.closingPrice(),
                after.holdings(), after.avgPrice(), after.closingPrice(),
                applied.appliedBy(), applied.appliedAt()) == 1;
    }

    // APPLIED이고 비어 있을 때만 기록 — 기록했으면 true
    @Transactional
    public boolean recordCashInLieu(UUID applicationId, BigDecimal amount) {
        return applicationRepo.recordCashInLieu(applicationId, amount) == 1;
    }

    public Set<UUID> findConversionPositionIds(Collection<UUID> cycleIds) {
        if (cycleIds.isEmpty()) return Set.of();
        return Set.copyOf(applicationRepo.findConversionPositionIds(cycleIds));
    }

    private StockSplitEntity toEntity(StockSplit s) {
        StockSplitEntity e = PersistenceSupport.findOrCreate(s.id(), splitRepo, StockSplitEntity::new);
        e.setId(s.id()); // null이면 @UuidGenerator가 UUID v7 생성
        e.setTicker(s.ticker());
        e.setExDate(s.exDate());
        e.setFromQuantity(s.ratio() != null ? s.ratio().from() : null);
        e.setToQuantity(s.ratio() != null ? s.ratio().to() : null);
        e.setSource(s.source());
        e.setExternalId(s.externalId());
        e.setStatus(s.status());
        return e;
    }

    private StockSplit toDomain(StockSplitEntity e) {
        // numeric(12,4)의 꼬리 0을 떼야 입력한 비율과 같은 값이 된다
        SplitRatio ratio = e.getFromQuantity() == null ? null
                : new SplitRatio(Quantities.normalize(e.getFromQuantity()), Quantities.normalize(e.getToQuantity()));
        return new StockSplit(e.getId(), e.getTicker(), e.getExDate(), ratio, e.getSource(), e.getExternalId(), e.getStatus());
    }

    private SplitApplication toDomain(SplitApplicationEntity e) {
        return new SplitApplication(e.getId(), e.getStrategyId(), e.getStockSplitId(), e.getStrategyCycleId(), e.getCyclePositionId(),
                e.getCashInLieu(), e.getStatus(),
                values(e.getBeforeHoldings(), e.getBeforeAvgPrice(), e.getBeforeClosingPrice()),
                values(e.getAppliedHoldings(), e.getAppliedAvgPrice(), e.getAppliedClosingPrice()),
                e.getAppliedBy(), e.getAppliedAt());
    }

    // 보유 수량이 없으면 반영 전(PENDING) 행이다
    private static @Nullable SplitValues values(@Nullable BigDecimal holdings, @Nullable BigDecimal avgPrice, @Nullable BigDecimal closingPrice) {
        return holdings == null ? null : new SplitValues(holdings, avgPrice, closingPrice);
    }
}
