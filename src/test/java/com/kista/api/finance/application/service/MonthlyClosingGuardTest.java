package com.kista.api.finance.application.service;

import com.kista.api.finance.application.port.output.FinanceGroupPort;
import com.kista.api.finance.application.port.output.MonthlyClosingPort;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.domain.model.FinanceTransaction;
import com.kista.api.finance.domain.model.MonthlyClosing;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// L10: 마감 판정은 보는 사람의 범위가 아니라 기록의 장부 기준
@ExtendWith(MockitoExtension.class)
@DisplayName("MonthlyClosingGuard — 기록의 장부로 마감 판정")
class MonthlyClosingGuardTest {

    @Mock MonthlyClosingPort monthlyClosingPort;
    @Mock FinanceGroupPort financeGroupPort;
    @InjectMocks MonthlyClosingGuard guard;

    private static final LocalDate NOV = LocalDate.of(2025, 11, 10);
    private final UUID me = UUID.randomUUID();
    private final UUID owner = UUID.randomUUID();
    private final UUID myGroup = UUID.randomUUID();
    private final UUID recordGroup = UUID.randomUUID();

    private FinanceTransaction tx(UUID userId, UUID groupId) {
        return new FinanceTransaction(UUID.randomUUID(), groupId, UUID.randomUUID(), userId, NOV, 1L, null, null);
    }

    @Test
    void 그룹_기록은_그_기록의_그룹_마감_행만_본다() {
        when(monthlyClosingPort.isMonthClosed(recordGroup, null, "2025-11")).thenReturn(true);

        assertThatThrownBy(() -> guard.verifyMonthOpen(new FinanceScope(me, myGroup), tx(owner, recordGroup), NOV))
                .isInstanceOf(MonthlyClosing.MonthClosedException.class);
        verifyNoInteractions(financeGroupPort);
    }

    @Test
    void 개인_기록은_소유자_개인_행과_요청자인_소유자의_현재_그룹_행을_본다() {
        when(monthlyClosingPort.isMonthClosed(myGroup, me, "2025-11")).thenReturn(false);

        assertThatCode(() -> guard.verifyMonthOpen(new FinanceScope(me, myGroup), tx(me, null), NOV)).doesNotThrowAnyException();
        verifyNoInteractions(financeGroupPort);
    }

    @Test
    void 남의_개인_장부로_보내는_해제는_소유자의_현재_그룹을_조회해_판정한다() {
        when(financeGroupPort.findCurrentGroupId(owner)).thenReturn(Optional.empty());
        when(monthlyClosingPort.isMonthClosed(null, owner, "2025-11")).thenReturn(true);

        assertThatThrownBy(() -> guard.verifyMonthOpen(new FinanceScope(me, myGroup), tx(owner, null), NOV))
                .isInstanceOf(MonthlyClosing.MonthClosedException.class);
    }
}
