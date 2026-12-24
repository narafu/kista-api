package com.kista.api.finance.adapter.out.persistence;

import com.kista.api.finance.domain.model.FinanceAccount;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.GroupHandover;
import com.kista.shared.platform.crypto.AccountNoHasher;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class FinanceAccountStore {

    private final FinanceAccountJpaRepository jpaRepository;
    private final AccountNoHasher hasher;  // accountNo 장부 안 중복 체크용 HMAC-SHA256 해시
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // scope.groupId()는 무그룹 유저면 null(개인 계좌만 조회).
    public List<FinanceAccount> findMyScope(FinanceScope scope) {
        return jpaRepository.findMyScope(scope.userId(), scope.groupId()).stream()
                .map(FinanceAccountEntity::toDomain)
                .toList();
    }

    // 삭제된 계좌도 조회됨 — 과거 자산 기록 렌더링(AssetSnapshotQueryService.views) 전용. 수정·삭제 같은
    // 쓰기 경로에서 쓰면 안 됨(FinanceAccount에 deletedAt 필드가 없어 save()가 merge 시 삭제 상태를
    // 조용히 되살릴 수 있다) — 그런 경로는 findActiveByIdOrThrow를 쓴다.
    public Optional<FinanceAccount> findById(UUID id) {
        return jpaRepository.findById(id).map(FinanceAccountEntity::toDomain);
    }

    public FinanceAccount findByIdOrThrow(UUID id) {
        return findById(id).orElseThrow(
                () -> new NoSuchElementException("계좌를 찾을 수 없습니다: " + id));
    }

    public Optional<FinanceAccount> findActiveById(UUID id) {
        return jpaRepository.findByIdAndDeletedAtIsNull(id).map(FinanceAccountEntity::toDomain);
    }

    public FinanceAccount findActiveByIdOrThrow(UUID id) {
        return findActiveById(id).orElseThrow(
                () -> new NoSuchElementException("계좌를 찾을 수 없습니다: " + id));
    }

    // ids의 계좌를 한 번에(삭제된 계좌 포함, 없는 id는 빠진다) — 자산 기록 표시 보강 전용(findById와 같은 읽기 모드)
    public List<FinanceAccount> findAllByIds(Collection<UUID> ids) {
        return jpaRepository.findAllById(ids).stream().map(FinanceAccountEntity::toDomain).toList();
    }

    // 장부 안 계좌번호 중복 체크(HMAC-SHA256 해시 기반) — ledgerGroupId가 있으면 그 그룹 장부, null이면 ledgerUserId의
    // 개인 장부에서 활성 계좌만 본다(uq_finance_accounts_personal·group_account_no_hash와 같은 범위). 다른 사용자·다른 장부의
    // 같은 번호는 허용한다(배우자가 공동 계좌를 각자 개인 장부에 등록). excludeId는 자기 자신 제외용, 신규 등록은 null.
    public boolean existsByAccountNo(String accountNo, UUID ledgerUserId, @Nullable UUID ledgerGroupId, @Nullable UUID excludeId) {
        // 플레인텍스트 해시 후 DB 조회 — AES는 비결정론적이라 해시 경유 필수
        return jpaRepository.existsInLedger(hasher.hash(accountNo), ledgerUserId, ledgerGroupId, excludeId);
    }

    // 장부 안 계좌번호 유니크 위반(경쟁으로 서비스 검사를 지난 것)은 DuplicateAccountNoException(409)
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

    // 삭제 실행 취소 — 조회는 findByIdOrThrow(삭제 행 포함). 유니크 위반은 DuplicateAccountNoException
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

    public void softDelete(UUID id) {
        jpaRepository.softDeleteById(id, Instant.now(clock));
    }

    // 회원 탈퇴 시 그 사람이 만든 그룹 공유 계좌(삭제된 행 포함)의 소유자를 그룹의 현재 OWNER로 넘긴다
    public void reassignGroupOwned(GroupHandover handover) {
        jpaRepository.anonymizeGroupOwned(handover.groupId(), handover.fromUserId());
        jpaRepository.reassignGroupOwned(handover.groupId(), handover.fromUserId(), handover.toUserId());
    }

    // 회원 탈퇴 시 내가 만든 계좌(개인·그룹) — 그룹 공유분은 먼저 reassignGroupOwned로 넘긴다
    public void softDeleteByUserId(UUID userId) {
        jpaRepository.softDeleteByUserId(userId, Instant.now(clock));
    }

    // 계좌번호·명의·메모는 비우고 계좌 이름·기관과 잔액 기록만 넘긴다(되돌릴 수 없다)
    // before 전에 지운 계좌의 계좌번호를 비운다(되돌릴 수 없다). 이름·기관·명의는 과거 자산 기록 표시에 쓰여 남기고 메모도 그대로 둔다. 반환: 비운 계좌 수
    public int blankAccountNoDeletedBefore(Instant before) {
        return jpaRepository.blankAccountNoDeletedBefore(before);
    }


    public int purgeByUserId(UUID userId) {
        jpaRepository.purgeByUserId(userId);
        return jpaRepository.anonymizeRemaining(userId);
    }
}
