package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.shared.kernel.*;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.KeysetCursor;
import com.kista.shared.platform.page.PageQuery;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.trading.adapter.out.persistence.DcaExecutionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.domain.model.DcaExecution;
import com.kista.tradingcore.trading.domain.model.DcaExecutionFilter;
import com.kista.tradingcore.trading.domain.model.DcaExecutionPageQuery;
import com.kista.tradingcore.trading.domain.model.DcaExecutionRanked;
import com.kista.tradingcore.trading.domain.model.DcaExecutionRow;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.Strategy;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DcaExecutionQueryServiceTest {

    StrategyStore strategyStore = mock(StrategyStore.class);
    AccountPort accountPort = mock(AccountPort.class);
    DcaExecutionStore executionStore = mock(DcaExecutionStore.class);
    OrderStore orderStore = mock(OrderStore.class);
    MarketCalendarPort calendar = mock(MarketCalendarPort.class);
    DcaExecutionQueryService service = new DcaExecutionQueryService(strategyStore, accountPort, executionStore, orderStore, calendar);

    // 팩토리가 id를 비워 두므로 커서 인코딩용으로 id를 채운 사본을 만든다
    private static DcaExecution withId(DcaExecution e) {
        return new DcaExecution(UUID.randomUUID(), e.strategyId(), e.ruleKey(), e.direction(), e.tradeDate(), e.status(), e.skipReason(),
                e.orderId(), e.quantity(), e.referencePrice(), e.detail(), e.createdAt());
    }

    private Strategy dca(UUID strategyId) {
        Strategy dca = aStrategy().id(strategyId).type(StrategyType.DCA).ticker(StrategyTicker.UPRO).build();
        when(strategyStore.findByIdOrThrow(strategyId)).thenReturn(dca);
        return dca;
    }

    @Test
    void joins_orders_and_us_session_dates() {
        UUID strategyId = UUID.randomUUID();
        Strategy dca = dca(strategyId);
        UUID orderId = UUID.randomUUID();
        DcaExecution ordered = DcaExecution.ordered(strategyId, "buy-key", OrderDirection.BUY, LocalDate.of(2026, 9, 30), orderId, BigDecimal.valueOf(3), null);
        DcaExecution skipped = DcaExecution.skipped(strategyId, "sell-key", OrderDirection.BUY, LocalDate.of(2026, 8, 31), DcaSkipReason.CONDITION_NOT_MET, "x", null);
        DcaExecution removed = DcaExecution.skipped(strategyId, "removed-key", OrderDirection.BUY, LocalDate.of(2026, 8, 30), DcaSkipReason.CONDITION_NOT_MET, "x", null);
        when(executionStore.findPage(any())).thenReturn(List.of(new DcaExecutionRanked(ordered, 0), new DcaExecutionRanked(skipped, 1), new DcaExecutionRanked(removed, DcaExecutionPageQuery.RANK_REMOVED)));
        when(calendar.usSessionDateOf(any())).thenAnswer(inv -> inv.<LocalDate>getArgument(0).minusDays(1));
        Order order = anOrder()
                .id(orderId)
                .accountId(dca.accountId())
                .tradeDate(LocalDate.of(2026, 9, 30))
                .ticker(StrategyTicker.UPRO)
                .orderType(OrderType.MOO)
                .timing(OrderTiming.AT_OPEN)
                .quantity(BigDecimal.valueOf(3))
                .status(OrderStatus.FILLED)
                .externalOrderId("E1")
                .filledQuantity(BigDecimal.valueOf(3))
                .filledPrice(new BigDecimal("80"))
                .build();
        when(orderStore.findAllByIds(List.of(orderId))).thenReturn(List.of(order));

        CursorPage<DcaExecutionRow> page = service.list(strategyId, UUID.randomUUID(), DcaExecutionFilter.NONE, PageQuery.of(null, 50));

        assertThat(page.hasMore()).isFalse();
        assertThat(page.nextCursor()).isNull();
        assertThat(page.items().get(0).order()).isEqualTo(order);
        assertThat(page.items().get(0).usSessionDate()).isEqualTo(LocalDate.of(2026, 9, 29));
        assertThat(page.items().get(1).order()).isNull();
        // 방향은 기록 시점 값 — 규칙 삭제 여부와 무관하게 설정 조회 없이 이력 행에서 나온다
        assertThat(page.items()).extracting(r -> r.execution().direction()).doesNotContainNull();
    }

    @Test
    void next_cursor_carries_rank_from_query_row() {
        UUID strategyId = UUID.randomUUID();
        dca(strategyId);
        LocalDate day = LocalDate.of(2026, 9, 30);
        DcaExecution first = withId(DcaExecution.skipped(strategyId, "k1", OrderDirection.BUY, day, DcaSkipReason.CONDITION_NOT_MET, "x", null));
        DcaExecution extra = withId(DcaExecution.skipped(strategyId, "gone", OrderDirection.BUY, day, DcaSkipReason.CONDITION_NOT_MET, "x", null));
        when(calendar.usSessionDateOf(any())).thenReturn(day);

        // size=1에서 2건이 오면 hasMore — 커서는 첫 행(k1, 순위 1)의 tradeDate|rank|id
        when(executionStore.findPage(any())).thenReturn(List.of(new DcaExecutionRanked(first, 1), new DcaExecutionRanked(extra, DcaExecutionPageQuery.RANK_REMOVED)));
        CursorPage<DcaExecutionRow> page = service.list(strategyId, UUID.randomUUID(), DcaExecutionFilter.NONE, PageQuery.of(null, 1));
        assertThat(page.hasMore()).isTrue();
        assertThat(page.nextCursor()).isEqualTo(KeysetCursor.encode(day.toString(), "1", first.id().toString()));

        // 삭제된 규칙이 마지막 행이면 순위는 Integer.MAX_VALUE
        when(executionStore.findPage(any())).thenReturn(List.of(new DcaExecutionRanked(extra, DcaExecutionPageQuery.RANK_REMOVED), new DcaExecutionRanked(first, 1)));
        assertThat(service.list(strategyId, UUID.randomUUID(), DcaExecutionFilter.NONE, PageQuery.of(null, 1)).nextCursor())
                .isEqualTo(KeysetCursor.encode(day.toString(), Integer.toString(Integer.MAX_VALUE), extra.id().toString()));
    }

    @Test
    void decodes_cursor_into_query_and_fetches_one_extra() {
        UUID strategyId = UUID.randomUUID();
        dca(strategyId);
        when(executionStore.findPage(any())).thenReturn(List.of());
        UUID cursorId = UUID.randomUUID();
        String cursor = KeysetCursor.encode("2026-09-30", "2", cursorId.toString());

        service.list(strategyId, UUID.randomUUID(), DcaExecutionFilter.NONE, PageQuery.of(cursor, 10));

        verify(executionStore).findPage(new DcaExecutionPageQuery(strategyId, DcaExecutionFilter.NONE, LocalDate.of(2026, 9, 30), 2, cursorId, 11));
    }

    @Test
    void invalid_cursor_throws_iae_without_query() {
        UUID strategyId = UUID.randomUUID();
        dca(strategyId);

        assertThatThrownBy(() -> service.list(strategyId, UUID.randomUUID(), DcaExecutionFilter.NONE, PageQuery.of("not-a-cursor", 10)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("커서가 올바르지 않습니다.");
        verify(executionStore, never()).findPage(any());
    }

    @Test
    void rejects_non_dca_strategy() {
        UUID strategyId = UUID.randomUUID();
        when(strategyStore.findByIdOrThrow(strategyId)).thenReturn(aStrategy().id(strategyId).build());

        assertThatThrownBy(() -> service.list(strategyId, UUID.randomUUID(), DcaExecutionFilter.NONE, PageQuery.of(null, null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void rejects_when_account_not_owned() {
        UUID strategyId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        UUID requester = UUID.randomUUID();
        when(strategyStore.findByIdOrThrow(strategyId)).thenReturn(aStrategy()
                .id(strategyId)
                .accountId(accountId)
                .type(StrategyType.DCA)
                .ticker(StrategyTicker.UPRO)
                .build());
        when(accountPort.requireOwnedAccount(accountId, requester)).thenThrow(new SecurityException("소유권 불일치"));

        assertThatThrownBy(() -> service.list(strategyId, requester, DcaExecutionFilter.NONE, PageQuery.of(null, null))).isInstanceOf(SecurityException.class);
        verify(executionStore, never()).findPage(any());
    }
}
