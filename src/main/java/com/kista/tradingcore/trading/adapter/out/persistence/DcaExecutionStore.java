package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.shared.kernel.DcaSkipReason;
import com.kista.tradingcore.trading.domain.model.DcaExecution;
import com.kista.tradingcore.trading.domain.model.DcaExecutionFilter;
import com.kista.tradingcore.trading.domain.model.DcaExecutionPageQuery;
import com.kista.tradingcore.trading.domain.model.DcaExecutionRanked;
import jakarta.persistence.EntityManager;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.hibernate.query.NativeQuery;
import org.hibernate.id.uuid.UuidVersion7Strategy;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class DcaExecutionStore {

    private static final int DETAIL_MAX = 500; // detail 컬럼 길이

    private final DcaExecutionJpaRepository jpaRepository;
    private final EntityManager entityManager; // 동적 조건 native 조회

    // (strategyId, ruleKey, tradeDate) 최초 1회만 삽입 — 삽입했으면 true, UNIQUE 충돌이면 false
    @Transactional
    public boolean insertIfAbsent(DcaExecution e) {
        // native insert는 @UuidGenerator가 동작하지 않아 Hibernate의 v7 생성기를 직접 사용
        UUID id = UuidVersion7Strategy.INSTANCE.generateUuid(null);
        String detail = e.detail() != null && e.detail().length() > DETAIL_MAX ? e.detail().substring(0, DETAIL_MAX) : e.detail();
        return jpaRepository.insertIgnoringConflict(id, e.strategyId(), e.ruleKey(), e.direction().name(), e.tradeDate(), e.status().name(),
                e.skipReason() != null ? e.skipReason().name() : null, e.orderId(), e.quantity(), e.referencePrice(), detail) == 1;
    }

    // 접수 거절된 주문의 ORDERED 이력을 SKIPPED로 전이 — status=ORDERED이고 order_id가 같은 행만, 바꿨으면 true
    @Transactional
    public boolean markOrderedSkipped(UUID strategyId, String ruleKey, LocalDate tradeDate, UUID orderId, DcaSkipReason reason, String detail) {
        String d = detail != null && detail.length() > DETAIL_MAX ? detail.substring(0, DETAIL_MAX) : detail;
        return jpaRepository.markOrderedSkipped(strategyId, ruleKey, tradeDate, orderId, reason.name(), d) == 1;
    }

    // 규칙·거래일 단건 조회
    public Optional<DcaExecution> find(UUID strategyId, String ruleKey, LocalDate tradeDate) {
        return jpaRepository.findByStrategyIdAndRuleKeyAndTradeDate(strategyId, ruleKey, tradeDate).map(this::toDomain);
    }

    // 전략×규칙별 최신 회차 1건 (배치 조회) — strategyId → ruleKey → 최신 회차
    public Map<UUID, Map<String, DcaExecution>> findLatestByStrategyIds(Collection<UUID> strategyIds) {
        if (strategyIds.isEmpty()) return Map.of();
        return jpaRepository.findLatestByStrategyIds(strategyIds).stream()
                .map(this::toDomain)
                .collect(Collectors.groupingBy(DcaExecution::strategyId,
                        Collectors.toMap(DcaExecution::ruleKey, d -> d)));
    }

    // 회차 이력 keyset 페이지 (trade_date DESC, 현재 버전 규칙 순위 ASC·삭제 규칙은 맨 뒤, id DESC) — 필터 AND 적용
    public List<DcaExecutionRanked> findPage(DcaExecutionPageQuery q) {
        // 규칙 순위 = 전략 현재 버전(규칙이 있는 버전 중 version_no 최대, StrategyDcaDetailPersistenceAdapter와 같은 정의)의 같은 rule_key의 sort_order, 없으면 맨 뒤
        String rank = "COALESCE(cur.sort_order, " + DcaExecutionPageQuery.RANK_REMOVED + ")";
        StringBuilder sql = new StringBuilder("""
                WITH cur AS (
                    SELECT r.rule_key, r.sort_order FROM trading.strategy_dca_rule r
                    WHERE r.strategy_version_id = (
                        SELECT sv.id FROM trading.strategy_version sv
                        WHERE sv.strategy_id = :strategyId
                          AND EXISTS (SELECT 1 FROM trading.strategy_dca_rule x WHERE x.strategy_version_id = sv.id)
                        ORDER BY sv.version_no DESC LIMIT 1)
                )
                SELECT e.*, %s AS rule_rank FROM trading.dca_execution e
                LEFT JOIN cur ON cur.rule_key = e.rule_key
                WHERE e.strategy_id = :strategyId
                """.formatted(rank));
        DcaExecutionFilter f = q.filter();
        Map<String, Object> params = new HashMap<>();
        params.put("strategyId", q.strategyId());
        // 필터는 있는 것만 조건으로 붙인다(조건 문자열은 고정 리터럴, 값은 전부 바인딩)
        if (f.from() != null) {
            sql.append(" AND e.trade_date >= :from");
            params.put("from", f.from());
        }
        if (f.to() != null) {
            sql.append(" AND e.trade_date <= :to");
            params.put("to", f.to());
        }
        if (f.direction() != null) {
            sql.append(" AND e.direction = :direction");
            params.put("direction", f.direction().name());
        }
        if (f.ruleKey() != null) {
            sql.append(" AND e.rule_key = :ruleKey");
            params.put("ruleKey", f.ruleKey());
        }
        // keyset: 혼합 정렬(날짜 DESC, 순위 ASC, id DESC)상 커서 행 다음만
        if (q.cursorTradeDate() != null) {
            sql.append(" AND (e.trade_date < :cursorDate OR (e.trade_date = :cursorDate AND (")
                    .append(rank).append(" > :cursorRank OR (").append(rank).append(" = :cursorRank AND e.id < :cursorId))))");
            params.put("cursorDate", q.cursorTradeDate());
            params.put("cursorRank", q.cursorRank());
            params.put("cursorId", q.cursorId());
        }
        sql.append(" ORDER BY e.trade_date DESC, ").append(rank).append(" ASC, e.id DESC LIMIT :limit");
        params.put("limit", q.limit());
        // 엔티티와 SQL이 계산한 순위(rule_rank)를 함께 읽는다 — 커서 순위의 단일 출처
        NativeQuery<?> query = entityManager.createNativeQuery(sql.toString(), Object[].class).unwrap(NativeQuery.class)
                .addEntity("e", DcaExecutionEntity.class).addScalar("rule_rank", Integer.class);
        params.forEach(query::setParameter);
        return query.getResultList().stream()
                .map(r -> (Object[]) r)
                .map(r -> new DcaExecutionRanked(toDomain((DcaExecutionEntity) r[0]), (Integer) r[1]))
                .toList();
    }

    private DcaExecution toDomain(DcaExecutionEntity e) {
        return new DcaExecution(e.getId(), e.getStrategyId(), e.getRuleKey(), e.getDirection(), e.getTradeDate(), e.getStatus(), e.getSkipReason(),
                e.getOrderId(), e.getQuantity(), e.getReferencePrice(), e.getDetail(), e.getCreatedAt());
    }
}
