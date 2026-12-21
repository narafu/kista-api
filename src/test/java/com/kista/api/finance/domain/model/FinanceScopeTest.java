package com.kista.api.finance.domain.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 장부 범위 규칙의 단일 지점(FinanceScope·GroupShareable 기본 메서드)을 고정한다
@DisplayName("FinanceScope — 기록이 속한 장부 = 요청자의 현재 장부")
class FinanceScopeTest {

    private final UUID me = UUID.randomUUID();
    private final UUID other = UUID.randomUUID();
    private final UUID myGroup = UUID.randomUUID();
    private final UUID oldGroup = UUID.randomUUID();

    private FinanceTransaction tx(UUID owner, UUID group) {
        return new FinanceTransaction(UUID.randomUUID(), group, UUID.randomUUID(), owner, LocalDate.of(2026, 1, 1), 1L, null, null);
    }

    @Test
    void 개인_기록은_소유자만_쓴다() {
        assertThat(tx(me, null).isInLedgerOf(new FinanceScope(me, myGroup))).isTrue();
        assertThat(tx(other, null).isInLedgerOf(new FinanceScope(me, myGroup))).isFalse();
    }

    @Test
    void 그룹_기록은_지금_그_그룹_멤버만_쓰고_떠난_입력자는_못_쓴다() {
        assertThat(tx(other, myGroup).isInLedgerOf(new FinanceScope(me, myGroup))).isTrue();
        assertThat(tx(me, oldGroup).isInLedgerOf(new FinanceScope(me, myGroup))).isFalse();
        assertThat(tx(me, oldGroup).isInLedgerOf(new FinanceScope(me, null))).isFalse();
        assertThatThrownBy(() -> tx(me, oldGroup).verifyWritableIn(new FinanceScope(me, null)))
                .isInstanceOf(SecurityException.class)
                .hasMessage("거래내역에 대한 접근 권한이 없습니다");
    }

    @Test
    void 시스템_카테고리는_누구나_참조하고_다른_장부_카테고리는_참조하지_못한다() {
        FinanceCategory system = new FinanceCategory(UUID.randomUUID(), null, null, null, FinanceCategory.Type.EXPENSE, "생활비", 0, null);
        FinanceCategory oldGroupCategory = new FinanceCategory(UUID.randomUUID(), oldGroup, null, me, FinanceCategory.Type.EXPENSE, "공동", 0, null);

        assertThatCode(() -> new FinanceScope(me, null).verifyReferable(system, null)).doesNotThrowAnyException();
        assertThatCode(() -> new FinanceScope(me, myGroup).verifyReferable(system, myGroup)).doesNotThrowAnyException();
        assertThatThrownBy(() -> new FinanceScope(me, myGroup).verifyReferable(oldGroupCategory, null)).isInstanceOf(SecurityException.class);
    }

    // L2: 그룹 기록은 시스템이거나 그 그룹 카테고리만 — 내 개인 카테고리도 안 된다
    @Test
    void 그룹_기록은_개인_카테고리를_쓰지_못하고_개인_기록은_그룹_카테고리를_쓸_수_있다() {
        FinanceCategory mine = new FinanceCategory(UUID.randomUUID(), null, null, me, FinanceCategory.Type.EXPENSE, "내 용돈", 0, null);
        FinanceCategory groupCategory = new FinanceCategory(UUID.randomUUID(), myGroup, null, other, FinanceCategory.Type.EXPENSE, "공동", 0, null);
        FinanceScope scope = new FinanceScope(me, myGroup);

        assertThatThrownBy(() -> scope.verifyReferable(mine, myGroup)).isInstanceOf(IllegalArgumentException.class);
        assertThatCode(() -> scope.verifyReferable(groupCategory, myGroup)).doesNotThrowAnyException();
        assertThatCode(() -> scope.verifyReferable(groupCategory, null)).doesNotThrowAnyException();
        assertThatCode(() -> scope.verifyReferable(mine, null)).doesNotThrowAnyException();
    }

    // L5: 계좌는 내 장부 것이어야 하고, 그룹 기록은 그 그룹 계좌나 본인 개인 계좌만
    @Test
    void 자산_기록의_계좌는_내_장부_것이어야_한다() {
        FinanceAccount mine = account(null, me);
        FinanceAccount othersPersonal = account(null, other);
        FinanceAccount groupAccount = account(myGroup, other);
        FinanceScope scope = new FinanceScope(me, myGroup);

        assertThatCode(() -> scope.verifyReferable(mine, myGroup)).doesNotThrowAnyException();
        assertThatCode(() -> scope.verifyReferable(groupAccount, myGroup)).doesNotThrowAnyException();
        assertThatCode(() -> scope.verifyReferable(groupAccount, null)).doesNotThrowAnyException();
        assertThatThrownBy(() -> scope.verifyReferable(othersPersonal, null)).isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> scope.verifyReferable(account(oldGroup, me), null)).isInstanceOf(SecurityException.class);
    }

    private FinanceAccount account(UUID group, UUID owner) {
        return new FinanceAccount(UUID.randomUUID(), group, owner, FinanceAccount.Type.BANK, "통장", null, null, null, null, null);
    }
}
