package com.kista.tradingcore.account.adapter.out.persistence;

import com.kista.shared.platform.crypto.AccountNoHasher;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.account.domain.model.AccountPageQuery;
import jakarta.persistence.EntityManager;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class AccountPersistenceAdapter implements AccountPort {

    private final AccountJpaRepository jpaRepository;
    private final AccountNoHasher hasher;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입
    private final EntityManager entityManager; // 필터·커서 조합 native 조회용

    @Override
    public List<Account> findByUserId(UUID userId) {
        return jpaRepository.findByUserId(userId).stream()
                .map(this::toDomain)
                .sorted(Account.DISPLAY_ORDER) // 계좌 목록·전체 전략 목록 공통 표시 순서
                .toList();
    }

    @Override
    public Optional<Account> findById(UUID id) {
        return jpaRepository.findById(id).map(this::toDomain);
    }

    @Override
    public int countByUserId(UUID userId) {
        return jpaRepository.countByUserId(userId);
    }

    @Override
    public List<Account> findAll() {
        return jpaRepository.findAllByOrderByCreatedAtDesc().stream()
                .map(this::toDomain)
                .toList();
    }

    @Override
    public List<Account> findPage(AccountPageQuery q) {
        // 필터·커서는 있는 것만 조건으로 붙인다(조건 문자열은 고정 리터럴, 값은 전부 바인딩). native라 소프트 삭제를 직접 건다
        StringBuilder sql = new StringBuilder("SELECT a.* FROM trading.accounts a WHERE a.deleted_at IS NULL");
        Map<String, Object> params = new HashMap<>();
        if (q.userId() != null) {
            sql.append(" AND a.user_id = :userId");
            params.put("userId", q.userId());
        }
        if (q.broker() != null) {
            sql.append(" AND a.broker = :broker");
            params.put("broker", q.broker().name());
        }
        if (q.strategyType() != null) {
            sql.append(" AND EXISTS (SELECT 1 FROM trading.strategy s WHERE s.account_id = a.id AND s.type = :type AND s.deleted_at IS NULL)");
            params.put("type", q.strategyType().name());
        }
        if (q.from() != null) {
            sql.append(" AND a.created_at >= :from");
            params.put("from", q.from());
        }
        if (q.toExclusive() != null) {
            sql.append(" AND a.created_at < :toExclusive");
            params.put("toExclusive", q.toExclusive());
        }
        // keyset: 정렬(created_at DESC, id DESC)상 커서 행 다음만
        if (q.cursorCreatedAt() != null) {
            sql.append(" AND (a.created_at, a.id) < (:cursorAt, :cursorId)");
            params.put("cursorAt", q.cursorCreatedAt());
            params.put("cursorId", q.cursorId());
        }
        sql.append(" ORDER BY a.created_at DESC, a.id DESC");
        if (q.limit() != null) {
            sql.append(" LIMIT :limit");
            params.put("limit", q.limit());
        }
        var query = entityManager.createNativeQuery(sql.toString(), AccountEntity.class);
        params.forEach(query::setParameter);
        @SuppressWarnings("unchecked")
        List<AccountEntity> rows = query.getResultList();
        return rows.stream().map(this::toDomain).toList();
    }

    @Override
    public Account save(Account account) {
        // 암호화는 AesStringConverter, 해시만 여기서 평문으로 계산 — 전역 중복 체크용 HMAC-SHA256, 키 전용 증권사는 앱키
        AccountEntity entity = AccountEntity.fromModel(account, hasher.hash(account.dedupeKey()));
        AccountEntity saved = jpaRepository.save(entity);
        return toDomain(saved);
    }

    @Override
    public void delete(UUID id) {
        jpaRepository.softDeleteById(id, Instant.now(clock));
    }

    @Override
    public void deleteByUserId(UUID userId) {
        jpaRepository.softDeleteByUserId(userId, Instant.now(clock));
    }

    @Override
    public long countAll() {
        return jpaRepository.count();
    }

    @Override
    public boolean existsByDedupeKey(String dedupeKey) {
        // 플레인텍스트 해시 후 DB 조회 — AES-GCM은 비결정론적이므로 해시 경유 필수
        return jpaRepository.existsByAccountNoHashAndDeletedAtIsNull(hasher.hash(dedupeKey));
    }

    // Entity → Account 도메인 모델 변환
    private Account toDomain(AccountEntity e) {
        return new Account(
                e.getId(), e.getUserId(), e.getNickname(),
                e.getAccountNo(), e.getAppKey(), e.getSecretKey(),
                e.getBrokerAccountCode(),
                e.getBroker(),
                e.getCreatedAt(),
                e.getApiKeyExpiresAt()
        );
    }

    @Override
    public void anonymizeDeletedByUserId(UUID userId) {
        jpaRepository.renameDeletedByUserId(userId, "삭제된 계좌"); // nickname은 NOT NULL
    }
}
