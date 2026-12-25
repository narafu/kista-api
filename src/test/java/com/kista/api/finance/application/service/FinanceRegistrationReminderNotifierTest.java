package com.kista.api.finance.application.service;

import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.api.finance.adapter.out.persistence.FinanceTransactionStore;
import com.kista.api.finance.application.event.FinanceRegistrationReminderDueEvent;
import com.kista.api.finance.adapter.out.user.FinanceMemberAdapter;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.LedgerActivity;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FinanceRegistrationReminderNotifierTest {

    private static final LocalDate FROM = LocalDate.of(2026, 8, 1);
    private static final LocalDate TO = LocalDate.of(2026, 8, 31);

    private final FinanceMemberAdapter financeMemberAdapter = mock(FinanceMemberAdapter.class);
    private final FinanceGroupStore financeGroupStore = mock(FinanceGroupStore.class);
    private final FinanceTransactionStore financeTransactionStore = mock(FinanceTransactionStore.class);
    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    private final FinanceRegistrationReminderNotifier notifier = new FinanceRegistrationReminderNotifier(
            financeMemberAdapter, financeGroupStore, financeTransactionStore, eventPublisher);

    @Test
    void 가계부를_쓰는데_이번달_등록이_없는_유저에게만_알림을_요청한다() {
        UUID registered = UUID.randomUUID();   // 이번 달 기록 있음
        UUID missing = UUID.randomUUID();      // 기록은 있는데 이번 달 없음 → 알림
        UUID neverUsed = UUID.randomUUID();    // 가계부 기록이 한 번도 없음(매매만 사용) → 알림 없음
        UUID groupMember = UUID.randomUUID();  // 그룹 소속 — 그룹 장부로 조회
        UUID groupId = UUID.randomUUID();
        when(financeMemberAdapter.activeMemberIds()).thenReturn(List.of(registered, missing, neverUsed, groupMember));
        when(financeGroupStore.findCurrentGroupId(any())).thenReturn(Optional.empty());
        when(financeGroupStore.findCurrentGroupId(groupMember)).thenReturn(Optional.of(groupId));
        when(financeTransactionStore.ledgerActivity(new FinanceScope(registered, null), FROM, TO)).thenReturn(new LedgerActivity(true, true));
        when(financeTransactionStore.ledgerActivity(new FinanceScope(missing, null), FROM, TO)).thenReturn(new LedgerActivity(true, false));
        when(financeTransactionStore.ledgerActivity(new FinanceScope(neverUsed, null), FROM, TO)).thenReturn(new LedgerActivity(false, false));
        when(financeTransactionStore.ledgerActivity(new FinanceScope(groupMember, groupId), FROM, TO)).thenReturn(new LedgerActivity(true, true));

        notifier.notifyUsersWithoutThisMonthRegistration(YearMonth.of(2026, 8));

        ArgumentCaptor<FinanceRegistrationReminderDueEvent> captor = ArgumentCaptor.forClass(FinanceRegistrationReminderDueEvent.class);
        verify(eventPublisher, times(1)).publishEvent(captor.capture());
        FinanceRegistrationReminderDueEvent event = captor.getValue();
        assertThat(event.userId()).isEqualTo(missing);
        assertThat(event.title()).isEqualTo("가계부 등록을 아직 안 하셨어요");
        assertThat(event.body()).isEqualTo("📒 8월 가계부(자산·수입·소비·저축) 등록이 아직 없어요. 지금 등록해보세요.");
    }

    @Test
    void 한_사용자_조회가_실패해도_나머지는_알림을_받는다() {
        UUID broken = UUID.randomUUID();
        UUID missing = UUID.randomUUID();
        when(financeMemberAdapter.activeMemberIds()).thenReturn(List.of(broken, missing));
        when(financeGroupStore.findCurrentGroupId(any())).thenReturn(Optional.empty());
        when(financeTransactionStore.ledgerActivity(argThat(scope -> scope != null && scope.userId().equals(broken)), any(), any())).thenThrow(new IllegalStateException("DB 오류입니다."));
        when(financeTransactionStore.ledgerActivity(new FinanceScope(missing, null), FROM, TO)).thenReturn(new LedgerActivity(true, false));

        notifier.notifyUsersWithoutThisMonthRegistration(YearMonth.of(2026, 8));

        ArgumentCaptor<FinanceRegistrationReminderDueEvent> captor = ArgumentCaptor.forClass(FinanceRegistrationReminderDueEvent.class);
        verify(eventPublisher, times(1)).publishEvent(captor.capture());
        assertThat(captor.getValue().userId()).isEqualTo(missing);
    }

    @Test
    void ACTIVE_유저가_없으면_이벤트를_발행하지_않는다() {
        when(financeMemberAdapter.activeMemberIds()).thenReturn(List.of());

        notifier.notifyUsersWithoutThisMonthRegistration(YearMonth.of(2026, 8));

        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }
}
