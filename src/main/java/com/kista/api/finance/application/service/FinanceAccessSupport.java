package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.adapter.out.user.FinanceMemberAdapter;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.GroupShareable;
import com.kista.api.finance.domain.model.RestoreBlockedException;

import java.util.UUID;
import java.util.function.Function;

// 장부 범위 해석(scopeOf)과 조회 → 접근권한 검증 공용 로직 — FinanceAccount/AssetSnapshot/FinanceBudget/
// FinanceTransaction/FinanceCategory 5개 서비스와 월 마감·일괄 등록이 재사용한다.
final class FinanceAccessSupport {

    private FinanceAccessSupport() {
    }

    // 요청자의 장부 범위 — "현재 그룹 조회 후 없으면 null" 해석의 단일 지점. 요청마다 한 번 부르고 값을 넘긴다
    static FinanceScope scopeOf(UUID userId, FinanceGroupStore financeGroupStore) {
        return new FinanceScope(userId, financeGroupStore.findCurrentGroupId(userId).orElse(null));
    }

    // finder로 엔티티를 조회한 뒤 곧바로 접근권한을 검증한다 — find와 검증 사이에 다른 조건이 끼지 않고
    // 호출부가 범위를 이어서 쓸 필요도 없는 호출부용.
    static <T extends GroupShareable<T>> T loadAccessible(
            Function<UUID, T> finder, UUID id, UUID userId, FinanceGroupStore financeGroupStore) {
        T existing = finder.apply(id);
        verifyAccessible(existing, userId, financeGroupStore);
        return existing;
    }

    // 이미 조회해 둔 엔티티를 검증한다 — find와 검증 사이에 다른 조건(시스템 카테고리 등)을 끼워 넣어야 하거나,
    // 검증에 쓰인 범위를 호출부가 이어서(카테고리/마감월 재검증 등) 재사용해야 하는 경우 사용한다.
    static <T extends GroupShareable<T>> FinanceScope verifyAccessible(T existing, UUID userId, FinanceGroupStore financeGroupStore) {
        FinanceScope scope = scopeOf(userId, financeGroupStore);
        existing.verifyWritableIn(scope);
        return scope;
    }

    // 삭제 실행 취소 공용 검사 — 삭제와 같은 접근 검사에 더해, 탈퇴한 사용자가 입력한 기록(탈퇴 cascade로 지워진
    // 그룹 공유 행)은 남은 그룹 멤버가 되살리지 못하게 한다. 본인 기록이면 사용자 조회를 건너뛴다
    static <T extends GroupShareable<T>> FinanceScope verifyRestorable(
            T existing, UUID userId, FinanceGroupStore financeGroupStore, FinanceMemberAdapter financeMemberAdapter) {
        FinanceScope scope = verifyAccessible(existing, userId, financeGroupStore);
        if (!existing.isOwnedBy(userId) && !financeMemberAdapter.exists(existing.userId())) {
            throw new RestoreBlockedException("탈퇴한 사용자의 기록은 복구할 수 없습니다.");
        }
        return scope;
    }
}
