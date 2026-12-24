package com.kista.api.finance.adapter.out.persistence;

import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.FinanceTransaction;
import com.kista.api.finance.domain.model.FinanceTransactionCursor;
import com.kista.api.finance.domain.model.FinanceTransactionPageQuery;
import com.kista.api.finance.domain.model.FinanceTransactionPageRow;
import com.kista.api.finance.domain.model.FinanceTransactionSort;
import com.kista.api.finance.domain.model.LedgerActivity;
import jakarta.persistence.EntityManager;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.hibernate.query.NativeQuery;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class FinanceTransactionStore {

    private final FinanceTransactionJpaRepository jpaRepository;
    private final EntityManager entityManager; // keyset 동적 native 조회용
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // 집계·일괄 등록 미리보기 입력 — from/to는 선택적 필터(null이면 무시), 순서는 보장하지 않는다.
    // scope.groupId()는 무그룹 유저면 null(개인 데이터만 조회).
    public List<FinanceTransaction> findMyScope(FinanceScope scope, LocalDate from, LocalDate to) {
        return jpaRepository.findMyScope(scope.userId(), scope.groupId(), from, to).stream()
                .map(FinanceTransactionEntity::toDomain)
                .toList();
    }

    // 등록 리마인더용 기록 유무(거래·자산 합산) — 기간 무관 유무는 내 개인 ∪ 현재 그룹 기록만,
    // [from, to] 안 유무는 현재 그룹 활성 멤버의 개인 기록까지 본다("그룹 내 누구든 등록했으면 스킵"). 한 쿼리(EXISTS)로 조회
    public LedgerActivity ledgerActivity(FinanceScope scope, LocalDate from, LocalDate to) {
        // 가계부를 쓰는 사람인가: 내가 볼 수 있는 기록(내 개인 ∪ 현재 그룹)만 — 그룹원 개인 기록만으로는 사용자로 보지 않는다
        String mine = "deleted_at IS NULL AND ((group_id IS NULL AND user_id = CAST(:userId AS uuid)) OR group_id = CAST(:groupId AS uuid))";
        // 이번 달 등록했나: 여기에 현재 그룹 활성 멤버의 개인 기록까지 — 그룹에서 누구든 등록했으면 알리지 않는다
        String household = "deleted_at IS NULL AND ((group_id IS NULL AND user_id IN (SELECT CAST(:userId AS uuid) UNION "
                + "SELECT m.user_id FROM finance.finance_group_members m WHERE m.group_id = CAST(:groupId AS uuid) AND m.deleted_at IS NULL)) "
                + "OR group_id = CAST(:groupId AS uuid))";
        String sql = "SELECT EXISTS (SELECT 1 FROM finance.finance_transactions WHERE " + mine + ") "
                + "OR EXISTS (SELECT 1 FROM finance.finance_asset_snapshots WHERE " + mine + "), "
                + "EXISTS (SELECT 1 FROM finance.finance_transactions WHERE " + household + " AND transaction_date BETWEEN :from AND :to) "
                + "OR EXISTS (SELECT 1 FROM finance.finance_asset_snapshots WHERE " + household + " AND entry_date BETWEEN :from AND :to)";
        Object[] row = (Object[]) entityManager.createNativeQuery(sql)
                .setParameter("userId", scope.userId())
                .setParameter("groupId", scope.groupId())
                .setParameter("from", from)
                .setParameter("to", to)
                .getSingleResult();
        return new LedgerActivity((Boolean) row[0], (Boolean) row[1]);
    }

    // keyset 페이지 조회 — query.limit건까지 정렬 순서대로 반환
    public List<FinanceTransactionPageRow> findPage(FinanceTransactionPageQuery q) {
        FinanceTransactionSort sort = q.sort();
        // 정렬 표현식은 enum switch로만 만든다(사용자 문자열 SQL 삽입 금지)
        String x = switch (sort.key()) {
            case TRANSACTION_DATE -> "t.transaction_date";
            case AMOUNT -> "t.amount";
            case MEMO -> "NULLIF(t.memo, '')";
            case CATEGORY -> "c.name";
        };
        String dir = sort.ascending() ? "ASC" : "DESC";
        String op = sort.ascending() ? ">" : "<";
        Map<String, Object> params = new java.util.HashMap<>();
        List<String> where = new ArrayList<>();
        // 개인 ∪ 현재 그룹 스코프
        params.put("userId", q.userId());
        if (q.groupId() != null) {
            where.add("((t.user_id = :userId AND t.group_id IS NULL) OR t.group_id = :groupId)");
            params.put("groupId", q.groupId());
        } else {
            where.add("(t.user_id = :userId AND t.group_id IS NULL)");
        }
        if (q.from() != null) {
            where.add("t.transaction_date >= :from");
            params.put("from", q.from());
        }
        if (q.to() != null) {
            where.add("t.transaction_date <= :to");
            params.put("to", q.to());
        }
        if (q.categoryIds() != null) {
            where.add("t.category_id IN (:categoryIds)");
            params.put("categoryIds", q.categoryIds());
        }
        if (q.categoryType() != null) {
            where.add("c.type = :categoryType");
            params.put("categoryType", q.categoryType().name());
        }
        if (q.filterUserId() != null) {
            where.add("t.user_id = :filterUserId");
            params.put("filterUserId", q.filterUserId());
        }
        if (q.memo() != null) {
            where.add("strpos(lower(t.memo), lower(:memo)) > 0");
            params.put("memo", q.memo());
        }
        // keyset: 정렬 순서상 커서 행 다음만 — 값 없는 행은 항상 맨 뒤
        FinanceTransactionCursor cursor = q.cursor();
        if (cursor != null) {
            params.put("cid", cursor.id().toString());
            if (cursor.value() == null) {
                where.add("(" + x + " IS NULL AND t.id " + op + " CAST(:cid AS uuid))");
            } else {
                String cast = switch (sort.key()) {
                    case TRANSACTION_DATE -> "CAST(:cv AS date)";
                    case AMOUNT -> "CAST(:cv AS bigint)";
                    case MEMO, CATEGORY -> "CAST(:cv AS varchar)";
                };
                params.put("cv", cursor.value());
                where.add("((" + x + " IS NULL) OR " + x + " " + op + " " + cast
                        + " OR (" + x + " = " + cast + " AND t.id " + op + " CAST(:cid AS uuid)))");
            }
        }
        String sql = "SELECT t.*, c.name AS category_name, c.type AS category_type FROM finance.finance_transactions t "
                + "LEFT JOIN finance.finance_categories c ON c.id = t.category_id "
                + "WHERE t.deleted_at IS NULL AND " + String.join(" AND ", where)
                + " ORDER BY (" + x + " IS NULL), " + x + " " + dir + ", t.id " + dir
                + " LIMIT :limit";
        NativeQuery<?> query = entityManager.createNativeQuery(sql, Object[].class).unwrap(NativeQuery.class)
                .addEntity("t", FinanceTransactionEntity.class)
                .addScalar("category_name", String.class)
                .addScalar("category_type", String.class);
        params.forEach((k, v) -> {
            if (v instanceof java.util.Collection<?> c) {
                query.setParameterList(k, c);
            } else {
                query.setParameter(k, v);
            }
        });
        query.setParameter("limit", q.limit());
        return query.getResultList().stream()
                .map(r -> (Object[]) r)
                .map(r -> new FinanceTransactionPageRow(FinanceTransactionEntity.toDomain((FinanceTransactionEntity) r[0]), (String) r[1],
                        r[2] == null ? null : FinanceCategory.Type.valueOf((String) r[2])))
                .toList();
    }

    public Optional<FinanceTransaction> findById(UUID id) {
        return jpaRepository.findById(id).map(FinanceTransactionEntity::toDomain);
    }

    public FinanceTransaction findByIdOrThrow(UUID id) {
        return findById(id).orElseThrow(
                () -> new NoSuchElementException("거래내역을 찾을 수 없습니다: " + id));
    }

    public FinanceTransaction save(FinanceTransaction transaction) {
        FinanceTransactionEntity entity = FinanceTransactionEntity.fromModel(transaction);
        return FinanceTransactionEntity.toDomain(jpaRepository.save(entity));
    }

    // 삭제 실행 취소용 — 삭제된 행도 조회
    public Optional<FinanceTransaction> findIncludingDeleted(UUID id) {
        return jpaRepository.findIncludingDeleted(id).map(FinanceTransactionEntity::toDomain);
    }

    // 삭제 실행 취소
    public void restore(UUID id) {
        jpaRepository.restoreById(id);
    }

    public void softDelete(UUID id) {
        jpaRepository.softDeleteById(id, Instant.now(clock));
    }

    // 회원 탈퇴 시 내가 입력한 거래만
    public void softDeleteByUserId(UUID userId) {
        jpaRepository.softDeleteByUserId(userId, Instant.now(clock));
    }

    // 탈퇴 30일 뒤 — 그 사람이 입력했고 이미 소프트 삭제된 행만 하드 삭제
    public void purgeByUserId(UUID userId) {
        jpaRepository.purgeByUserId(userId);
    }
}
