package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.domain.model.FinanceGroup;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.FinanceTransaction;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// 13 U6: 공유 전환의 저장·로그까지 GroupShareSupport 한 곳으로 모았다. 서비스 테스트 5개가 애그리게이트별 경로를 보고,
// 여기서는 그 테스트들이 다루지 않는 "같은 그룹에 이미 공유됨 → 저장하지 않고 그대로 반환"과 흐름 순서를 고정한다.
@DisplayName("GroupShareSupport — 공유 전환·해제 공용 흐름")
class GroupShareSupportTest {

    private final UUID ownerId = UUID.randomUUID();
    private final UUID groupId = UUID.randomUUID();
    private final FinanceGroupStore groupStore = mock(FinanceGroupStore.class);
    private final List<FinanceTransaction> persisted = new ArrayList<>();
    private final UnaryOperator<FinanceTransaction> persist = t -> {
        persisted.add(t);
        return t;
    };

    private FinanceTransaction tx(UUID userId, UUID group) {
        return new FinanceTransaction(UUID.randomUUID(), group, UUID.randomUUID(), userId,
                LocalDate.of(2026, 1, 1), 1000L, null, null);
    }

    @Test
    void 개인_소유를_현재_그룹으로_바꿔_저장한다() {
        FinanceTransaction existing = tx(ownerId, null);

        FinanceTransaction result = GroupShareSupport.share(existing, new FinanceScope(ownerId, groupId), "not owner", "거래내역", persist);

        assertThat(result).isEqualTo(existing.withGroupId(groupId));
        assertThat(persisted).containsExactly(existing.withGroupId(groupId));
    }

    @Test
    void 이미_같은_그룹에_공유됐으면_저장하지_않고_그대로_돌려준다() {
        FinanceTransaction existing = tx(ownerId, groupId);

        assertThat(GroupShareSupport.share(existing, new FinanceScope(ownerId, groupId), "not owner", "거래내역", persist)).isSameAs(existing);
        assertThat(persisted).isEmpty();
    }

    // 떠난 그룹에 남은 내 기록은 내 장부가 아니다 — 지금 그룹으로 옮기지 못한다(예전엔 409 충돌, 이제 403)
    @Test
    void 떠난_그룹에_남은_내_기록은_지금_그룹으로_옮기지_못한다() {
        FinanceTransaction existing = tx(ownerId, UUID.randomUUID());

        assertThatThrownBy(() -> GroupShareSupport.share(existing, new FinanceScope(ownerId, groupId), "not owner", "거래내역", persist))
                .isInstanceOf(SecurityException.class);
        assertThat(persisted).isEmpty();
    }

    @Test
    void 해제는_지금_그_그룹_멤버면_입력자가_아니어도_되고_떠난_입력자는_못_한다() {
        FinanceTransaction shared = tx(ownerId, groupId);
        UUID otherMember = UUID.randomUUID();
        when(groupStore.findCurrentGroupId(ownerId)).thenReturn(Optional.of(groupId)); // 입력자도 아직 그룹원

        assertThat(GroupShareSupport.unshare(shared, new FinanceScope(otherMember, groupId), groupStore, "거래내역", persist))
                .isEqualTo(shared.withGroupId(null));
        assertThatThrownBy(() -> GroupShareSupport.unshare(shared, new FinanceScope(ownerId, null), groupStore, "거래내역", persist))
                .isInstanceOf(SecurityException.class);
        assertThatThrownBy(() -> GroupShareSupport.unshare(shared, new FinanceScope(ownerId, UUID.randomUUID()), groupStore, "거래내역", persist))
                .isInstanceOf(SecurityException.class);
    }

    @Test
    void 입력자가_그룹을_떠났으면_남은_그룹원의_해제는_409다() {
        FinanceTransaction shared = tx(ownerId, groupId);
        FinanceScope remaining = new FinanceScope(UUID.randomUUID(), groupId);
        when(groupStore.findCurrentGroupId(ownerId)).thenReturn(Optional.empty(), Optional.of(UUID.randomUUID())); // 무그룹, 다른 그룹

        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> GroupShareSupport.unshare(shared, remaining, groupStore, "거래내역", persist))
                    .isInstanceOf(FinanceGroup.MembershipConflictException.class);
        }
        assertThat(persisted).isEmpty();
    }

    @Test
    void 소유자_검증이_그룹_필수_검증보다_먼저다() {
        FinanceTransaction existing = tx(UUID.randomUUID(), null);

        assertThatThrownBy(() -> GroupShareSupport.share(existing, new FinanceScope(ownerId, null), "not owner", "거래내역", persist))
                .isInstanceOf(SecurityException.class)
                .hasMessage("not owner");
    }

    @Test
    void 무그룹이면_공유_전환을_거부한다() {
        assertThatThrownBy(() -> GroupShareSupport.share(tx(ownerId, null), new FinanceScope(ownerId, null), "not owner", "거래내역", persist))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("소속된 그룹이 없습니다.");
    }

    @Test
    void 해제는_그룹_공유를_개인_소유로_바꿔_저장하고_이미_개인이면_저장하지_않는다() {
        FinanceTransaction shared = tx(ownerId, groupId);
        FinanceTransaction personal = tx(ownerId, null);

        assertThat(GroupShareSupport.unshare(shared, new FinanceScope(ownerId, groupId), groupStore, "거래내역", persist))
                .isEqualTo(shared.withGroupId(null));
        assertThat(GroupShareSupport.unshare(personal, new FinanceScope(ownerId, groupId), groupStore, "거래내역", persist)).isSameAs(personal);
        assertThat(persisted).containsExactly(shared.withGroupId(null));
    }
}
