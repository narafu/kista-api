package com.kista.api.finance.application.service;

import com.kista.api.finance.application.port.output.FinanceCategoryPort;
import com.kista.api.finance.application.port.output.FinanceGroupPort;
import com.kista.api.finance.application.port.output.FinanceMemberPort;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.GroupShareable;
import com.kista.api.finance.domain.model.RestoreBlockedException;

import org.jspecify.annotations.Nullable;

import java.util.UUID;
import java.util.function.Function;

// 장부 범위 해석(scopeOf)과 조회 → 접근권한 검증 공용 로직 — FinanceAccount/AssetSnapshot/FinanceBudget/
// FinanceTransaction/FinanceCategory 5개 서비스와 월 마감·일괄 등록이 재사용한다.
final class FinanceAccessSupport {

    private FinanceAccessSupport() {
    }

    // 요청자의 장부 범위 — "현재 그룹 조회 후 없으면 null" 해석의 단일 지점. 요청마다 한 번 부르고 값을 넘긴다
    static FinanceScope scopeOf(UUID userId, FinanceGroupPort financeGroupPort) {
        return new FinanceScope(userId, financeGroupPort.findCurrentGroupId(userId).orElse(null));
    }

    // 기록(거래·자산·예산)이 참조할 카테고리 조회 — 활성 카테고리만(L8: 삭제된 카테고리로 새 기록을 만들거나 옮기지 않는다,
    // 없거나 삭제면 404). 기록이 이미 가리키던 카테고리를 그대로 두는 경우(keptId와 같음)는 삭제됐어도 돌려준다 —
    // 새 참조가 아니고, 카테고리가 지워진 기록의 금액·메모 수정이나 공유 전환이 막히면 안 된다.
    static FinanceCategory referenceCategory(FinanceCategoryPort categoryPort, UUID categoryId, @Nullable UUID keptId) {
        return categoryId.equals(keptId) ? categoryPort.findByIdOrThrow(categoryId) : categoryPort.findActiveByIdOrThrow(categoryId);
    }

    // finder로 엔티티를 조회한 뒤 곧바로 접근권한을 검증한다 — find와 검증 사이에 다른 조건이 끼지 않고
    // 호출부가 범위를 이어서 쓸 필요도 없는 호출부용.
    static <T extends GroupShareable<T>> T loadAccessible(
            Function<UUID, T> finder, UUID id, UUID userId, FinanceGroupPort financeGroupPort) {
        T existing = finder.apply(id);
        verifyAccessible(existing, userId, financeGroupPort);
        return existing;
    }

    // 이미 조회해 둔 엔티티를 검증한다 — find와 검증 사이에 다른 조건(시스템 카테고리 등)을 끼워 넣어야 하거나,
    // 검증에 쓰인 범위를 호출부가 이어서(카테고리/마감월 재검증 등) 재사용해야 하는 경우 사용한다.
    static <T extends GroupShareable<T>> FinanceScope verifyAccessible(T existing, UUID userId, FinanceGroupPort financeGroupPort) {
        FinanceScope scope = scopeOf(userId, financeGroupPort);
        existing.verifyWritableIn(scope);
        return scope;
    }

    // 삭제 실행 취소 공용 검사 — 삭제와 같은 접근 검사에 더해, 탈퇴한 사용자가 입력한 기록(탈퇴 cascade로 지워진
    // 그룹 공유 행)은 남은 그룹 멤버가 되살리지 못하게 한다. 본인 기록이면 사용자 조회를 건너뛴다
    static <T extends GroupShareable<T>> FinanceScope verifyRestorable(
            T existing, UUID userId, FinanceGroupPort financeGroupPort, FinanceMemberPort financeMemberPort) {
        FinanceScope scope = verifyAccessible(existing, userId, financeGroupPort);
        if (!existing.isOwnedBy(userId) && !financeMemberPort.exists(existing.userId())) {
            throw new RestoreBlockedException("탈퇴한 사용자의 기록은 복구할 수 없습니다.");
        }
        return scope;
    }
}
