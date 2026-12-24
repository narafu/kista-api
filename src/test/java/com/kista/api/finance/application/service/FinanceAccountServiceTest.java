package com.kista.api.finance.application.service;

import com.kista.api.finance.domain.model.RestoreBlockedException;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.FinanceAccount;
import com.kista.api.finance.domain.model.FinanceAccountCommand;
import com.kista.api.finance.application.port.output.AssetSnapshotPort;
import com.kista.api.finance.application.port.output.FinanceAccountPort;
import com.kista.api.finance.application.port.output.FinanceGroupPort;
import com.kista.api.finance.application.port.output.FinanceMemberPort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("FinanceAccountService 단위 테스트")
class FinanceAccountServiceTest {

    @Mock FinanceAccountPort accountPort;
    @Mock FinanceGroupPort financeGroupPort;
    @Mock AssetSnapshotPort assetSnapshotPort;
    @Mock FinanceMemberPort financeMemberPort;
    @InjectMocks FinanceAccountService accountService;

    private final UUID userId = UUID.randomUUID();
    private final UUID groupId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();

    private FinanceAccount personalAccount() {
        return new FinanceAccount(accountId, null, userId, FinanceAccount.Type.SECURITIES,
                "토스증권", "1234", null, null, null, null);
    }

    private FinanceAccountCommand command() {
        return new FinanceAccountCommand(FinanceAccount.Type.BANK, "카카오뱅크", "5678", "메모", null, null);
    }

    @Test
    @DisplayName("list는 findCurrentGroupId로 얻은 currentGroupId로 조회")
    void list_queriesWithCurrentGroupId() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(accountPort.findMyScope(new FinanceScope(userId, groupId))).thenReturn(List.of(personalAccount()));

        List<FinanceAccount> result = accountService.list(userId);

        assertThat(result).hasSize(1);
        verify(accountPort).findMyScope(new FinanceScope(userId, groupId));
    }

    @Test
    @DisplayName("get은 그룹 공유 계좌를 같은 그룹의 다른 멤버에게도 돌려준다")
    void get_sharedAccount_allowsOtherGroupMember() {
        UUID memberId = UUID.randomUUID();
        FinanceAccount shared = personalAccount().withGroupId(groupId);
        when(accountPort.findActiveByIdOrThrow(accountId)).thenReturn(shared);
        when(financeGroupPort.findCurrentGroupId(memberId)).thenReturn(Optional.of(groupId));

        assertThat(accountService.get(accountId, memberId)).isEqualTo(shared);
    }

    @Test
    @DisplayName("get은 다른 사람의 개인 계좌를 같은 그룹원에게도 거부한다")
    void get_othersPersonalAccount_throws() {
        UUID memberId = UUID.randomUUID();
        when(accountPort.findActiveByIdOrThrow(accountId)).thenReturn(personalAccount());
        when(financeGroupPort.findCurrentGroupId(memberId)).thenReturn(Optional.of(groupId));

        assertThatThrownBy(() -> accountService.get(accountId, memberId)).isInstanceOf(SecurityException.class);
    }

    @Test
    @DisplayName("create는 shareToGroup=false면 개인 소유(groupId=null)로 저장")
    void create_shareToGroupFalse_savesAsPersonal() {
        when(accountPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        FinanceAccount result = accountService.create(userId, false, command());

        assertThat(result.groupId()).isNull();
        assertThat(result.userId()).isEqualTo(userId);
        assertThat(result.name()).isEqualTo("카카오뱅크");
    }

    @Test
    @DisplayName("create는 shareToGroup=true면 등록자의 현재 그룹 소유로 저장")
    void create_shareToGroupTrue_savesAsGroupOwned() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(accountPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        FinanceAccount result = accountService.create(userId, true, command());

        assertThat(result.groupId()).isEqualTo(groupId);
        assertThat(result.userId()).isEqualTo(userId);
    }

    @Test
    @DisplayName("create는 shareToGroup=true인데 무그룹 유저면 IllegalStateException")
    void create_shareToGroupTrue_noGroup_throwsIllegalState() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> accountService.create(userId, true, command()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("소속된 그룹이 없습니다.");

        verify(accountPort, never()).save(any());
    }

    @Test
    @DisplayName("update는 load-then-verify 패턴 — 기존 계좌의 groupId로 접근 검증")
    void update_loadsThenVerifiesAccess() {
        when(accountPort.findActiveByIdOrThrow(accountId)).thenReturn(personalAccount());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        when(accountPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        FinanceAccount result = accountService.update(accountId, userId, command());

        assertThat(result.name()).isEqualTo("카카오뱅크");
        assertThat(result.id()).isEqualTo(accountId);
        assertThat(result.userId()).isEqualTo(userId); // 기존 소유자 유지
        verify(accountPort).findActiveByIdOrThrow(accountId);
    }

    @Test
    @DisplayName("update 시 접근 불가한 계좌면 SecurityException")
    void update_notAccessible_throwsSecurityException() {
        FinanceAccount othersAccount = new FinanceAccount(accountId, null, UUID.randomUUID(),
                FinanceAccount.Type.SECURITIES, "토스증권", "1234", null, null, null, null);
        when(accountPort.findActiveByIdOrThrow(accountId)).thenReturn(othersAccount);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> accountService.update(accountId, userId, command()))
                .isInstanceOf(SecurityException.class);

        verify(accountPort, never()).save(any());
    }

    @Test
    @DisplayName("delete는 load-then-verify 후 softDelete 호출")
    void delete_loadsThenVerifiesThenSoftDeletes() {
        when(accountPort.findByIdOrThrow(accountId)).thenReturn(personalAccount());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        when(assetSnapshotPort.existsVisibleByAccountId(accountId, new FinanceScope(userId, null))).thenReturn(false);

        accountService.delete(accountId, userId);

        verify(accountPort).softDelete(accountId);
    }

    @Test
    @DisplayName("delete는 매핑된 자산 기록이 있으면 LinkedAssetSnapshotsException으로 거부")
    void delete_withLinkedAssetSnapshots_throwsLinkedAssetSnapshotsException() {
        when(accountPort.findByIdOrThrow(accountId)).thenReturn(personalAccount());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        when(assetSnapshotPort.existsVisibleByAccountId(accountId, new FinanceScope(userId, null))).thenReturn(true);

        assertThatThrownBy(() -> accountService.delete(accountId, userId))
                .isInstanceOf(FinanceAccount.LinkedAssetSnapshotsException.class);

        verify(accountPort, never()).softDelete(accountId);
    }

    // 삭제된 계좌는 findActiveByIdOrThrow가 못 찾아야 함 — findByIdOrThrow(삭제 계좌도 조회됨)를 쓰면
    // save() merge 시 deletedAt이 조용히 풀려 되살아난다(코드리뷰에서 발견, 2026-08-19).
    @Test
    @DisplayName("update는 삭제된 계좌를 되살리지 못하고 404로 거부됨")
    void update_deletedAccount_throwsNotFound() {
        when(accountPort.findActiveByIdOrThrow(accountId))
                .thenThrow(new java.util.NoSuchElementException("계좌를 찾을 수 없습니다: " + accountId));

        assertThatThrownBy(() -> accountService.update(accountId, userId, command()))
                .isInstanceOf(java.util.NoSuchElementException.class);
        verify(accountPort, never()).save(any());
    }

    @Test
    @DisplayName("create는 들어갈 장부(개인)에 같은 계좌번호가 있으면 409 — 문구에 계좌번호를 싣지 않는다")
    void create_duplicateAccountNo_throwsDuplicateAccountNoException() {
        when(accountPort.existsByAccountNo("5678", userId, null, null)).thenReturn(true);

        assertThatThrownBy(() -> accountService.create(userId, false, command()))
                .isInstanceOf(FinanceAccount.DuplicateAccountNoException.class)
                .hasMessage("이 장부에 이미 등록된 계좌번호입니다.");

        verify(accountPort, never()).save(any());
    }

    @Test
    @DisplayName("update는 계좌번호가 같은 장부의 다른 계좌와 중복이면 DuplicateAccountNoException")
    void update_duplicateAccountNo_throwsDuplicateAccountNoException() {
        when(accountPort.findActiveByIdOrThrow(accountId)).thenReturn(personalAccount());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        when(accountPort.existsByAccountNo("5678", userId, null, accountId)).thenReturn(true);

        assertThatThrownBy(() -> accountService.update(accountId, userId, command()))
                .isInstanceOf(FinanceAccount.DuplicateAccountNoException.class);

        verify(accountPort, never()).save(any());
    }

    // ----- shareToGroup -----

    @Test
    @DisplayName("shareToGroup은 본인 소유 개인 계좌를 현재 그룹으로 전환")
    void shareToGroup_ownedPersonalAccount_movesToCurrentGroup() {
        when(accountPort.findActiveByIdOrThrow(accountId)).thenReturn(personalAccount());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(accountPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        FinanceAccount result = accountService.shareToGroup(accountId, userId);

        assertThat(result.groupId()).isEqualTo(groupId);
    }

    @Test
    @DisplayName("create shareToGroup=true는 그룹 장부 범위로 중복을 본다")
    void create_shareToGroup_checksGroupLedger() {
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(accountPort.existsByAccountNo("5678", userId, groupId, null)).thenReturn(true);

        assertThatThrownBy(() -> accountService.create(userId, true, command()))
                .isInstanceOf(FinanceAccount.DuplicateAccountNoException.class);
        verify(accountPort, never()).save(any());
    }

    @Test
    @DisplayName("shareToGroup은 그룹 장부에 같은 계좌번호가 있으면 409 — 범위가 바뀌며 생기는 충돌")
    void shareToGroup_accountNoTakenInGroup_throwsConflict() {
        when(accountPort.findActiveByIdOrThrow(accountId)).thenReturn(personalAccount());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(accountPort.existsByAccountNo("1234", userId, groupId, accountId)).thenReturn(true);

        assertThatThrownBy(() -> accountService.shareToGroup(accountId, userId))
                .isInstanceOf(FinanceAccount.DuplicateAccountNoException.class);
        verify(accountPort, never()).save(any());
    }

    @Test
    @DisplayName("unshare는 소유자 개인 장부에 같은 계좌번호가 있으면 409")
    void unshare_accountNoTakenInOwnersPersonalLedger_throwsConflict() {
        UUID owner = UUID.randomUUID();
        FinanceAccount groupAccount = new FinanceAccount(accountId, groupId, owner, FinanceAccount.Type.BANK,
                "가족 통장", "1234", null, null, null, null);
        when(accountPort.findActiveByIdOrThrow(accountId)).thenReturn(groupAccount);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(financeGroupPort.findCurrentGroupId(owner)).thenReturn(Optional.of(groupId)); // 입력자도 아직 그룹원
        when(accountPort.existsByAccountNo("1234", owner, null, accountId)).thenReturn(true);

        assertThatThrownBy(() -> accountService.unshare(accountId, userId))
                .isInstanceOf(FinanceAccount.DuplicateAccountNoException.class);
        verify(accountPort, never()).save(any());
    }

    @Test
    @DisplayName("shareToGroup은 본인 소유가 아니면 SecurityException")
    void shareToGroup_notOwner_throwsSecurityException() {
        FinanceAccount othersAccount = new FinanceAccount(accountId, null, UUID.randomUUID(),
                FinanceAccount.Type.SECURITIES, "토스증권", "1234", null, null, null, null);
        when(accountPort.findActiveByIdOrThrow(accountId)).thenReturn(othersAccount);

        assertThatThrownBy(() -> accountService.shareToGroup(accountId, userId))
                .isInstanceOf(SecurityException.class);

        verify(accountPort, never()).save(any());
    }

    @Test
    @DisplayName("shareToGroup은 무그룹 유저면 IllegalStateException")
    void shareToGroup_noCurrentGroup_throwsIllegalState() {
        when(accountPort.findActiveByIdOrThrow(accountId)).thenReturn(personalAccount());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> accountService.shareToGroup(accountId, userId))
                .isInstanceOf(IllegalStateException.class);

        verify(accountPort, never()).save(any());
    }

    @Test
    @DisplayName("shareToGroup은 떠난 그룹에 남은 내 기록이면 내 장부가 아니라 403(예전엔 409 충돌)")
    void shareToGroup_recordLeftInAnotherGroup_throwsSecurity() {
        FinanceAccount alreadyShared = new FinanceAccount(accountId, UUID.randomUUID(), userId,
                FinanceAccount.Type.SECURITIES, "토스증권", "1234", null, null, null, null);
        when(accountPort.findActiveByIdOrThrow(accountId)).thenReturn(alreadyShared);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));

        assertThatThrownBy(() -> accountService.shareToGroup(accountId, userId))
                .isInstanceOf(SecurityException.class);

        verify(accountPort, never()).save(any());
    }

    // ----- unshare -----

    @Test
    @DisplayName("unshare는 그룹 공유 계좌를 개인 소유로 되돌리고 소유자는 유지")
    void unshare_groupSharedAccount_movesToPersonalKeepingOwner() {
        UUID ownerId = UUID.randomUUID();
        FinanceAccount sharedAccount = new FinanceAccount(accountId, groupId, ownerId,
                FinanceAccount.Type.SECURITIES, "토스증권", "1234", null, null, null, null);
        when(accountPort.findActiveByIdOrThrow(accountId)).thenReturn(sharedAccount);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(financeGroupPort.findCurrentGroupId(ownerId)).thenReturn(Optional.of(groupId)); // 입력자도 아직 그룹원
        when(accountPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        FinanceAccount result = accountService.unshare(accountId, userId);

        assertThat(result.groupId()).isNull();
        assertThat(result.userId()).isEqualTo(ownerId);
    }

    @Test
    @DisplayName("unshare는 같은 그룹 소속이면 소유자가 아니어도 허용")
    void unshare_nonOwnerSameGroupMember_allowed() {
        UUID ownerId = UUID.randomUUID();
        FinanceAccount sharedAccount = new FinanceAccount(accountId, groupId, ownerId,
                FinanceAccount.Type.SECURITIES, "토스증권", "1234", null, null, null, null);
        when(accountPort.findActiveByIdOrThrow(accountId)).thenReturn(sharedAccount);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(financeGroupPort.findCurrentGroupId(ownerId)).thenReturn(Optional.of(groupId)); // 입력자도 아직 그룹원
        when(accountPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        FinanceAccount result = accountService.unshare(accountId, userId);

        assertThat(result.groupId()).isNull();
    }

    @Test
    @DisplayName("unshare는 소유자도 아니고 같은 그룹도 아니면 SecurityException")
    void unshare_notOwnerAndNotSameGroup_throwsSecurityException() {
        FinanceAccount sharedAccount = new FinanceAccount(accountId, UUID.randomUUID(), UUID.randomUUID(),
                FinanceAccount.Type.SECURITIES, "토스증권", "1234", null, null, null, null);
        when(accountPort.findActiveByIdOrThrow(accountId)).thenReturn(sharedAccount);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));

        assertThatThrownBy(() -> accountService.unshare(accountId, userId))
                .isInstanceOf(SecurityException.class);

        verify(accountPort, never()).save(any());
    }

    @Test
    @DisplayName("unshare는 이미 개인 소유면 그대로 반환(멱등)")
    void unshare_alreadyPersonal_isIdempotent() {
        when(accountPort.findActiveByIdOrThrow(accountId)).thenReturn(personalAccount());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));

        FinanceAccount result = accountService.unshare(accountId, userId);

        assertThat(result.groupId()).isNull();
        verify(accountPort, never()).save(any());
    }

    // ----- restore (삭제 실행 취소) -----

    @Test
    @DisplayName("restore는 접근 검사 후 포트 restore 호출")
    void restore_callsPortRestore() {
        when(accountPort.findByIdOrThrow(accountId)).thenReturn(personalAccount());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        when(accountPort.existsByAccountNo("1234", userId, null, accountId)).thenReturn(false);

        accountService.restore(accountId, userId);

        verify(accountPort).restore(accountId);
    }

    @Test
    @DisplayName("restore는 같은 계좌번호가 활성으로 있으면 DuplicateAccountNoException")
    void restore_duplicateAccountNo_throws() {
        when(accountPort.findByIdOrThrow(accountId)).thenReturn(personalAccount());
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        when(accountPort.existsByAccountNo("1234", userId, null, accountId)).thenReturn(true);

        assertThatThrownBy(() -> accountService.restore(accountId, userId))
                .isInstanceOf(FinanceAccount.DuplicateAccountNoException.class);
        verify(accountPort, never()).restore(any());
    }

    @Test
    @DisplayName("restore는 다른 사용자 개인 계좌면 SecurityException")
    void restore_othersPersonal_throwsSecurityException() {
        FinanceAccount others = new FinanceAccount(accountId, null, UUID.randomUUID(), FinanceAccount.Type.SECURITIES,
                "토스증권", "1234", null, null, null, null);
        when(accountPort.findByIdOrThrow(accountId)).thenReturn(others);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> accountService.restore(accountId, userId))
                .isInstanceOf(SecurityException.class);
        verify(accountPort, never()).restore(any());
    }

    @Test
    @DisplayName("restore는 내 그룹이 아닌 그룹 공유 계좌면 SecurityException(그룹 공유 잠금)")
    void restore_otherGroupShared_throwsSecurityException() {
        FinanceAccount shared = new FinanceAccount(accountId, UUID.randomUUID(), UUID.randomUUID(), FinanceAccount.Type.SECURITIES,
                "토스증권", "1234", null, null, null, null);
        when(accountPort.findByIdOrThrow(accountId)).thenReturn(shared);
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));

        assertThatThrownBy(() -> accountService.restore(accountId, userId))
                .isInstanceOf(SecurityException.class);
        verify(accountPort, never()).restore(any());
    }

    @Test
    @DisplayName("restore는 없는 id면 NoSuchElementException")
    void restore_unknownId_throwsNoSuchElement() {
        when(accountPort.findByIdOrThrow(accountId)).thenThrow(new java.util.NoSuchElementException("없음"));

        assertThatThrownBy(() -> accountService.restore(accountId, userId))
                .isInstanceOf(java.util.NoSuchElementException.class);
        verify(accountPort, never()).restore(any());
    }

    @Test
    @DisplayName("restore는 같은 그룹 공유 기록의 입력자가 탈퇴했으면 RestoreBlockedException(409), restore 미호출")
    void restore_leftMemberShared_throwsRestoreBlocked() {
        UUID leaver = UUID.randomUUID();
        when(accountPort.findByIdOrThrow(accountId)).thenReturn(new FinanceAccount(accountId, groupId, leaver,
                FinanceAccount.Type.SECURITIES, "토스증권", "1234", null, null, null, null));
        when(financeGroupPort.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(financeMemberPort.exists(leaver)).thenReturn(false);

        assertThatThrownBy(() -> accountService.restore(accountId, userId))
                .isInstanceOf(RestoreBlockedException.class);
        verify(accountPort, never()).restore(any());
    }
}
