package com.kista.api.finance.adapter.out.persistence;

import com.kista.shared.platform.crypto.AccountNoHasher;
import org.springframework.dao.DataIntegrityViolationException;
import com.kista.api.finance.domain.model.FinanceAccount;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.GroupHandover;
import com.kista.api.finance.application.port.output.FinanceAccountPort;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class FinanceAccountPersistenceAdapter implements FinanceAccountPort {

    private final FinanceAccountJpaRepository jpaRepository;
    private final AccountNoHasher hasher;  // accountNo 장부 안 중복 체크용 HMAC-SHA256 해시
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    @Override
    public List<FinanceAccount> findMyScope(FinanceScope scope) {
        return jpaRepository.findMyScope(scope.userId(), scope.groupId()).stream()
                .map(FinanceAccountEntity::toDomain)
                .toList();
    }

    @Override
    public Optional<FinanceAccount> findById(UUID id) {
        return jpaRepository.findById(id).map(FinanceAccountEntity::toDomain);
    }

    @Override
    public Optional<FinanceAccount> findActiveById(UUID id) {
        return jpaRepository.findByIdAndDeletedAtIsNull(id).map(FinanceAccountEntity::toDomain);
    }

    @Override
    public List<FinanceAccount> findAllByIds(Collection<UUID> ids) {
        return jpaRepository.findAllById(ids).stream().map(FinanceAccountEntity::toDomain).toList();
    }

    @Override
    public boolean existsByAccountNo(String accountNo, UUID ledgerUserId, UUID ledgerGroupId, UUID excludeId) {
        // 플레인텍스트 해시 후 DB 조회 — AES는 비결정론적이라 해시 경유 필수
        return jpaRepository.existsInLedger(hasher.hash(accountNo), ledgerUserId, ledgerGroupId, excludeId);
    }

    @Override
    public FinanceAccount save(FinanceAccount account) {
        // 계좌명은 중복을 허용한다. 장부 안 계좌번호 유니크 위반(서비스 검사와 저장 사이의 경쟁)만 409로 바꾼다
        FinanceAccountEntity entity = FinanceAccountEntity.fromModel(account);
        if (account.accountNo() != null) {
            entity.setAccountNoHash(hasher.hash(account.accountNo())); // 장부 안 중복 체크용 해시 — 평문 기준
        }
        try {
            return FinanceAccountEntity.toDomain(jpaRepository.saveAndFlush(entity));
        } catch (DataIntegrityViolationException e) {
            throw translateAccountNoConflict(e);
        }
    }

    @Override
    public void restore(UUID id) {
        try {
            jpaRepository.restoreById(id);
        } catch (DataIntegrityViolationException e) {
            throw translateAccountNoConflict(e);
        }
    }

    // 계좌번호 유니크 인덱스(uq_finance_accounts_*_account_no_hash) 위반이면 409 도메인 예외, 그 밖의 위반은 그대로(500 + 오류 보고)
    private static RuntimeException translateAccountNoConflict(DataIntegrityViolationException e) {
        String message = e.getMostSpecificCause().getMessage();
        return message != null && message.contains("account_no_hash") ? new FinanceAccount.DuplicateAccountNoException() : e;
    }

    @Override
    public void softDelete(UUID id) {
        jpaRepository.softDeleteById(id, Instant.now(clock));
    }

    @Override
    public void reassignGroupOwned(GroupHandover handover) {
        jpaRepository.anonymizeGroupOwned(handover.groupId(), handover.fromUserId());
        jpaRepository.reassignGroupOwned(handover.groupId(), handover.fromUserId(), handover.toUserId());
    }

    @Override
    public void softDeleteByUserId(UUID userId) {
        jpaRepository.softDeleteByUserId(userId, Instant.now(clock));
    }

    @Override
    public int blankAccountNoDeletedBefore(Instant before) {
        return jpaRepository.blankAccountNoDeletedBefore(before);
    }

    @Override
    public int purgeByUserId(UUID userId) {
        jpaRepository.purgeByUserId(userId);
        return jpaRepository.anonymizeRemaining(userId);
    }
}
