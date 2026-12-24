package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.domain.model.FinanceGroup;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.GroupShareable;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

// shareToGroup/unshare 공용 로직(13 U6: 공유 전환 한 곳) — FinanceAccount/FinanceBudget/FinanceTransaction/
// AssetSnapshot/FinanceCategory 5개 서비스가 재사용한다. 그룹 필수 검증(requireCurrentGroup)은
// BulkFinanceRegisterService도 재사용.
@Slf4j
final class GroupShareSupport {

    private GroupShareSupport() {
    }

    // "소속된 그룹이 없습니다" 메시지의 단일 소유자 — 그룹 필수 검증이 필요한 모든 호출부가 이 메서드를 거친다.
    static UUID requireCurrentGroup(Optional<UUID> currentGroupId) {
        return currentGroupId.orElseThrow(() -> new IllegalStateException("소속된 그룹이 없습니다."));
    }

    // 신규 등록이 들어갈 장부의 groupId — shareToGroup=true면 현재 그룹(무그룹이면 거부), false면 개인 소유(null).
    static @Nullable UUID targetGroupId(boolean shareToGroup, FinanceScope scope) {
        return shareToGroup ? requireCurrentGroup(Optional.ofNullable(scope.groupId())) : null;
    }

    // 공유 전환 공용 흐름: 소유자 검증 → 내 장부의 기록인지 → 그룹 필수 → 서비스 가드(마감월·참조 검사) → 멱등 판정 →
    // withGroupId → 저장 → 로그. 서비스는 권한과 무관한 자기 가드(시스템 카테고리)를 먼저 부르고, 권한 검사 뒤에 돌
    // 가드(guard — 권한 없는 사람에게 마감 여부를 알리지 않도록 403이 409보다 먼저)와 저장 방법(persist)을 넘긴다.
    // 이미 같은 그룹에 공유된 상태면 저장 없이 existing을 그대로 돌려준다(멱등).
    static <T extends GroupShareable<T>> T share(T existing, FinanceScope scope,
                                                 String notOwnerMessage, String label, UnaryOperator<T> persist) {
        return share(existing, scope, notOwnerMessage, label, t -> { }, persist);
    }

    static <T extends GroupShareable<T>> T share(T existing, FinanceScope scope, String notOwnerMessage, String label,
                                                 Consumer<T> guard, UnaryOperator<T> persist) {
        if (!existing.isOwnedBy(scope.userId())) {
            throw new SecurityException(notOwnerMessage);
        }
        // 떠난 그룹에 남은 내 기록은 내 장부가 아니다 — 다른 그룹으로 옮기지 못한다(403)
        existing.verifyWritableIn(scope);
        UUID groupId = requireCurrentGroup(Optional.ofNullable(scope.groupId()));
        guard.accept(existing);
        if (groupId.equals(existing.groupId())) {
            return existing; // 이미 같은 그룹에 공유된 상태
        }
        T saved = persist.apply(existing.withGroupId(groupId));
        log.info("[userId={}] {} 그룹 공유 전환: id={}, groupId={}", scope.userId(), label, existing.id(), saved.groupId());
        return saved;
    }

    // 공유 해제 공용 흐름 — 현재 그 그룹 멤버면 누구나 가능(소유자 한정 아님, 문서화된 정책). 그룹을 떠난 입력자는 불가.
    // 해제하면 입력자 개인 장부로 가므로, 입력자가 그 그룹을 떠났으면 409로 막는다 — 남은 그룹원이 그 기록을 잃고
    // 그룹에서 고친 내용이 그룹 밖 사람에게 넘어간다.
    // 이미 개인 소유면 저장 없이 existing을 그대로 돌려준다(멱등). guard는 share와 같이 권한 검사 뒤에 돈다.
    static <T extends GroupShareable<T>> T unshare(T existing, FinanceScope scope, FinanceGroupStore financeGroupStore,
                                                   String label, UnaryOperator<T> persist) {
        return unshare(existing, scope, financeGroupStore, label, t -> { }, persist);
    }

    static <T extends GroupShareable<T>> T unshare(T existing, FinanceScope scope, FinanceGroupStore financeGroupStore,
                                                   String label, Consumer<T> guard, UnaryOperator<T> persist) {
        existing.verifyWritableIn(scope);
        if (existing.groupId() != null && !existing.isOwnedBy(scope.userId())
                && !existing.groupId().equals(financeGroupStore.findCurrentGroupId(existing.userId()).orElse(null))) {
            throw new FinanceGroup.MembershipConflictException("그룹을 떠난 사람이 입력한 기록은 공유 해제할 수 없습니다.");
        }
        guard.accept(existing);
        if (existing.groupId() == null) {
            return existing;
        }
        T saved = persist.apply(existing.withGroupId(null));
        log.info("[userId={}] {} 그룹 공유 해제: id={}", scope.userId(), label, existing.id());
        return saved;
    }
}
