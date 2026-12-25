package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.adapter.out.persistence.MonthlyClosingStore;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.MonthlyClosing;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("MonthlyClosingService 단위 테스트")
class MonthlyClosingServiceTest {

    @Mock MonthlyClosingStore monthlyClosingStore;
    @Mock FinanceGroupStore financeGroupStore;
    @InjectMocks MonthlyClosingService monthlyClosingService;

    private final UUID userId = UUID.randomUUID();
    private final UUID groupId = UUID.randomUUID();

    @Test
    @DisplayName("list는 findCurrentGroupId로 얻은 currentGroupId로 조회")
    void list_queriesWithCurrentGroupId() {
        when(financeGroupStore.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        MonthlyClosing closing = new MonthlyClosing(UUID.randomUUID(), groupId, userId, "2026-01", false, null, null);
        when(monthlyClosingStore.findActiveScope(new FinanceScope(userId, groupId))).thenReturn(List.of(closing));

        List<MonthlyClosing> result = monthlyClosingService.list(userId);

        assertThat(result).hasSize(1);
        verify(monthlyClosingStore).findActiveScope(new FinanceScope(userId, groupId));
    }

    @Test
    @DisplayName("list는 월마다 한 행 — 개인·그룹 행 중 완료인 행, 완료 여부가 같으면 그룹 행")
    void list_mergesPersonalAndGroupRowsPerMonth() {
        when(financeGroupStore.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        MonthlyClosing personalClosed = new MonthlyClosing(UUID.randomUUID(), null, userId, "2026-01", true, null, null);
        MonthlyClosing groupOpen = new MonthlyClosing(UUID.randomUUID(), groupId, userId, "2026-01", false, null, null);
        MonthlyClosing personalOpen = new MonthlyClosing(UUID.randomUUID(), null, userId, "2026-02", false, null, null);
        MonthlyClosing groupOpen2 = new MonthlyClosing(UUID.randomUUID(), groupId, userId, "2026-02", false, null, null);
        MonthlyClosing personalOnly = new MonthlyClosing(UUID.randomUUID(), null, userId, "2026-03", true, null, null);
        when(monthlyClosingStore.findActiveScope(new FinanceScope(userId, groupId)))
                .thenReturn(List.of(groupOpen, personalClosed, personalOpen, groupOpen2, personalOnly));

        assertThat(monthlyClosingService.list(userId)).containsExactly(personalClosed, groupOpen2, personalOnly);
    }

    @Test
    @DisplayName("그룹 소속 사용자의 마감 해제는 그룹에 들어오기 전 해 둔 개인 마감도 푼다")
    void setCompleted_false_inGroup_alsoReopensOwnPersonalClosing() {
        when(financeGroupStore.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(monthlyClosingStore.isMonthClosed(null, userId, "2026-08")).thenReturn(true);
        when(monthlyClosingStore.upsert(null, userId, "2026-08", false))
                .thenReturn(new MonthlyClosing(UUID.randomUUID(), null, userId, "2026-08", false, null, null));
        when(monthlyClosingStore.upsert(groupId, userId, "2026-08", false))
                .thenReturn(new MonthlyClosing(UUID.randomUUID(), groupId, userId, "2026-08", false, null, null));

        monthlyClosingService.setCompleted(userId, "2026-08", false);

        verify(monthlyClosingStore).upsert(null, userId, "2026-08", false);
        verify(monthlyClosingStore).upsert(groupId, userId, "2026-08", false);
    }

    @Test
    @DisplayName("마감은 그룹 행만 바꾸고 개인 행은 건드리지 않는다")
    void setCompleted_true_inGroup_touchesOnlyGroupRow() {
        when(financeGroupStore.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));

        monthlyClosingService.setCompleted(userId, "2026-08", true);

        verify(monthlyClosingStore).upsert(groupId, userId, "2026-08", true);
        verifyNoMoreInteractions(monthlyClosingStore);
    }

    @Test
    @DisplayName("올바른 'YYYY-MM' 형식 + 무그룹 유저면 upsert가 groupId=null로 호출됨(개인 마감)")
    void setCompleted_validMonth_noCurrentGroup_upsertsWithNullGroupId() {
        when(financeGroupStore.findCurrentGroupId(userId)).thenReturn(Optional.empty());
        MonthlyClosing closed = new MonthlyClosing(UUID.randomUUID(), null, userId, "2026-08", true, null, null);
        when(monthlyClosingStore.upsert(null, userId, "2026-08", true)).thenReturn(closed);

        MonthlyClosing result = monthlyClosingService.setCompleted(userId, "2026-08", true);

        assertThat(result).isEqualTo(closed);
        verify(monthlyClosingStore).upsert(null, userId, "2026-08", true);
    }

    @Test
    @DisplayName("현재 그룹이 있으면 upsert가 groupId로 호출됨(그룹 마감)")
    void setCompleted_validMonth_hasCurrentGroup_upsertsWithGroupId() {
        when(financeGroupStore.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        MonthlyClosing closed = new MonthlyClosing(UUID.randomUUID(), groupId, userId, "2026-08", true, null, null);
        when(monthlyClosingStore.upsert(groupId, userId, "2026-08", true)).thenReturn(closed);

        monthlyClosingService.setCompleted(userId, "2026-08", true);

        verify(monthlyClosingStore).upsert(groupId, userId, "2026-08", true);
    }

    @Test
    @DisplayName("잘못된 형식('2026-13')은 DateTimeParseException을 그대로 전파 (400 매핑은 ProblemDetailExceptionHandler 책임)")
    void setCompleted_malformedMonth_invalidRange_propagatesParseException() {
        assertThatThrownBy(() -> monthlyClosingService.setCompleted(userId, "2026-13", true))
                .isInstanceOf(DateTimeParseException.class);

        verifyNoInteractions(monthlyClosingStore);
    }

    @Test
    @DisplayName("잘못된 형식('August')은 DateTimeParseException을 그대로 전파")
    void setCompleted_malformedMonth_notNumeric_propagatesParseException() {
        assertThatThrownBy(() -> monthlyClosingService.setCompleted(userId, "August", true))
                .isInstanceOf(DateTimeParseException.class);

        verifyNoInteractions(monthlyClosingStore);
    }

    // V17 이후 userId는 영구 소유자 축 — completed=false(마감 해제)로 전환해도 upsert에 null이 아닌
    // 실제 userId가 그대로 넘어가야 한다(옛 closedBy처럼 null로 되돌리지 않음).
    @Test
    @DisplayName("completed=false(마감 해제)여도 upsert는 userId를 null로 되돌리지 않는다")
    void setCompleted_false_stillPassesRealUserId() {
        when(financeGroupStore.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        when(monthlyClosingStore.upsert(groupId, userId, "2026-08", false))
                .thenReturn(new MonthlyClosing(UUID.randomUUID(), groupId, userId, "2026-08", false, null, null));

        monthlyClosingService.setCompleted(userId, "2026-08", false);

        verify(monthlyClosingStore).upsert(groupId, userId, "2026-08", false);
    }

    // 마감 해제에는 절대 가드가 없어야 한다 — 이미 completed=true인 달도 upsert(completed=false)가 성공해야
    // 제품이 영구 동결되지 않는다.
    @Test
    @DisplayName("이미 마감된 달도 upsert(completed=false)로 해제 가능 — 마감 해제엔 가드 없음")
    void setCompleted_false_onAlreadyClosedMonth_succeeds() {
        when(financeGroupStore.findCurrentGroupId(userId)).thenReturn(Optional.of(groupId));
        MonthlyClosing reopened = new MonthlyClosing(UUID.randomUUID(), groupId, userId, "2026-08", false, null, null);
        when(monthlyClosingStore.upsert(groupId, userId, "2026-08", false)).thenReturn(reopened);

        MonthlyClosing result = monthlyClosingService.setCompleted(userId, "2026-08", false);

        assertThat(result.completed()).isFalse();
        verify(monthlyClosingStore).upsert(groupId, userId, "2026-08", false);
    }
}
