package com.kista.api.finance.application.port.output;

import com.kista.api.finance.domain.model.FinanceAccount;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.GroupHandover;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

public interface FinanceAccountPort {
    // scope.groupId()는 무그룹 유저면 null(개인 계좌만 조회).
    List<FinanceAccount> findMyScope(FinanceScope scope);
    // 삭제된 계좌도 조회됨 — 과거 자산 기록 렌더링(AssetSnapshotQueryService.views) 전용. 수정·삭제 같은
    // 쓰기 경로에서 쓰면 안 됨(FinanceAccount에 deletedAt 필드가 없어 save()가 merge 시 삭제 상태를
    // 조용히 되살릴 수 있다) — 그런 경로는 findActiveByIdOrThrow를 쓴다.
    Optional<FinanceAccount> findById(UUID id);
    Optional<FinanceAccount> findActiveById(UUID id);
    // ids의 계좌를 한 번에(삭제된 계좌 포함, 없는 id는 빠진다) — 자산 기록 표시 보강 전용(findById와 같은 읽기 모드)
    List<FinanceAccount> findAllByIds(Collection<UUID> ids);

    default FinanceAccount findByIdOrThrow(UUID id) {
        return findById(id).orElseThrow(
                () -> new NoSuchElementException("계좌를 찾을 수 없습니다: " + id));
    }

    default FinanceAccount findActiveByIdOrThrow(UUID id) {
        return findActiveById(id).orElseThrow(
                () -> new NoSuchElementException("계좌를 찾을 수 없습니다: " + id));
    }

    // 장부 안 계좌번호 중복 체크(HMAC-SHA256 해시 기반) — ledgerGroupId가 있으면 그 그룹 장부, null이면 ledgerUserId의
    // 개인 장부에서 활성 계좌만 본다(uq_finance_accounts_personal·group_account_no_hash와 같은 범위). 다른 사용자·다른 장부의
    // 같은 번호는 허용한다(배우자가 공동 계좌를 각자 개인 장부에 등록). excludeId는 자기 자신 제외용, 신규 등록은 null.
    boolean existsByAccountNo(String accountNo, UUID ledgerUserId, @Nullable UUID ledgerGroupId, @Nullable UUID excludeId);

    // 장부 안 계좌번호 유니크 위반(경쟁으로 서비스 검사를 지난 것)은 DuplicateAccountNoException(409)
    FinanceAccount save(FinanceAccount account);
    void restore(UUID id);  // 삭제 실행 취소 — 조회는 findByIdOrThrow(삭제 행 포함). 유니크 위반은 DuplicateAccountNoException
    void softDelete(UUID id);
    void softDeleteByUserId(UUID userId); // 회원 탈퇴 시 내가 만든 계좌(개인·그룹) — 그룹 공유분은 먼저 reassignGroupOwned로 넘긴다

    // 회원 탈퇴 시 그 사람이 만든 그룹 공유 계좌(삭제된 행 포함)의 소유자를 그룹의 현재 OWNER로 넘긴다.
    // 계좌번호·명의·메모는 비우고 계좌 이름·기관과 잔액 기록만 넘긴다(되돌릴 수 없다)
    void reassignGroupOwned(GroupHandover handover);

    // before 전에 지운 계좌의 계좌번호를 비운다(되돌릴 수 없다). 이름·기관·명의는 과거 자산 기록 표시에 쓰여 남기고 메모도 그대로 둔다. 반환: 비운 계좌 수
    int blankAccountNoDeletedBefore(Instant before);

    // 탈퇴 30일 뒤 — 그 사람이 만들었고 이미 소프트 삭제된 계좌를 하드 삭제한다. 다른 사람의 자산 기록이 참조하는 계좌는
    // 계좌번호·명의·메모만 비우고 남긴다. 반환: 남긴 계좌 수
    int purgeByUserId(UUID userId);
}
