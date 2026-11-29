package com.kista.api.admin.application.service;

import com.kista.shared.support.FixedClockTestConfig;
import java.time.Clock;
import com.kista.shared.contract.account.AccountSummaryResponse;
import com.kista.api.admin.domain.model.AdminStats;
import com.kista.shared.kernel.Broker;
import com.kista.api.admin.application.port.output.*;
import com.kista.api.user.application.port.output.UserPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.kista.api.admin.domain.model.AdminAccountQuery;
import com.kista.api.admin.domain.model.AdminPrivacyBaseQuery;
import com.kista.api.admin.domain.model.AdminTradeQuery;
import com.kista.shared.contract.privacy.PrivacyTradeBaseResponse;
import com.kista.shared.kernel.DateRangePreset;
import com.kista.shared.contract.trading.OrderResponse;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderStatus;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.InstantKeyset;
import com.kista.shared.kernel.KstDateRange;
import com.kista.shared.platform.page.PageQuery;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.kista.shared.kernel.UserStatus;

@ExtendWith(MockitoExtension.class)
class AdminQueryServiceTest {

    @Mock UserPort userPort;
    @Mock AccountQueryPort accountQueryPort;
    @Mock AuditLogPort auditLogPort;
    @Mock TradingQueryPort tradingQueryPort;
    @Mock PrivacyQueryPort privacyQueryPort;
    @Mock AppErrorLogPort appErrorLogPort;

    final Clock clock = FixedClockTestConfig.FIXED; // 고정 시각
    AdminQueryService service;

    @BeforeEach
    void setUp() {
        service = new AdminQueryService(userPort, accountQueryPort, auditLogPort, tradingQueryPort, privacyQueryPort, appErrorLogPort, clock);
    }

    @Test
    void getStats_상태별_카운트를_단일_GROUP_BY_조회로_합산한다() {
        Map<UserStatus, Long> byStatus = new EnumMap<>(UserStatus.class);
        byStatus.put(UserStatus.PENDING, 3L);
        byStatus.put(UserStatus.ACTIVE, 10L);
        byStatus.put(UserStatus.REJECTED, 2L);
        when(userPort.countGroupByStatus()).thenReturn(byStatus);
        when(accountQueryPort.countAll()).thenReturn(7L);

        AdminStats result = service.getStats();

        assertThat(result).isEqualTo(new AdminStats(15L, 3L, 10L, 2L, 7L));
        verify(userPort).countGroupByStatus();
    }

    @Test
    void getStats_특정_상태가_결과에_없으면_0으로_처리한다() {
        // ACTIVE만 존재 — PENDING/REJECTED 상태의 사용자가 아예 없는 경우
        Map<UserStatus, Long> byStatus = new EnumMap<>(UserStatus.class);
        byStatus.put(UserStatus.ACTIVE, 5L);
        when(userPort.countGroupByStatus()).thenReturn(byStatus);
        when(accountQueryPort.countAll()).thenReturn(0L);

        AdminStats result = service.getStats();

        assertThat(result).isEqualTo(new AdminStats(5L, 0L, 5L, 0L, 0L));
    }

    private static PrivacyTradeBaseResponse privacyBase(LocalDate releaseDate) {
        return new PrivacyTradeBaseResponse(UUID.randomUUID(), releaseDate, "SOXL", new BigDecimal("10000"),
                BigDecimal.ZERO, null, 0, List.of(), false, false);
    }

    private AdminPrivacyBaseQuery capturePrivacyQuery() {
        ArgumentCaptor<AdminPrivacyBaseQuery> captor = ArgumentCaptor.forClass(AdminPrivacyBaseQuery.class);
        verify(privacyQueryPort).findBases(captor.capture());
        return captor.getValue();
    }

    @Test
    void listPrivacyBases_필터없으면_전체_조건으로_size_더하기_1건을_조회한다() {
        when(privacyQueryPort.findBases(any())).thenReturn(List.of());

        service.listPrivacyBases(null, null, null, false, PageQuery.of(null, 30));

        assertThat(capturePrivacyQuery()).isEqualTo(new AdminPrivacyBaseQuery(null, null, false, null, null, 31));
    }

    @Test
    void listPrivacyBases_range는_KST_오늘_기준_시작일로_환산하고_ALL은_하한이_없다() {
        when(privacyQueryPort.findBases(any())).thenReturn(List.of());

        service.listPrivacyBases(DateRangePreset.LAST_30_DAYS, null, null, false, PageQuery.of(null, null));
        assertThat(capturePrivacyQuery().from()).isEqualTo(LocalDate.now(clock).minusDays(29)); // 오늘 포함 30일

        org.mockito.Mockito.clearInvocations(privacyQueryPort);
        service.listPrivacyBases(DateRangePreset.ALL, null, null, false, PageQuery.of(null, null));
        assertThat(capturePrivacyQuery().from()).isNull();
    }

    @Test
    void listPrivacyBases_from_to_sinceYearlyReset을_그대로_넘긴다() {
        when(privacyQueryPort.findBases(any())).thenReturn(List.of());
        service.listPrivacyBases(null, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 31), false, PageQuery.of(null, null));
        AdminPrivacyBaseQuery byDates = capturePrivacyQuery();
        assertThat(byDates.from()).isEqualTo(LocalDate.of(2026, 1, 1));
        assertThat(byDates.to()).isEqualTo(LocalDate.of(2026, 3, 31));

        org.mockito.Mockito.clearInvocations(privacyQueryPort);
        service.listPrivacyBases(null, null, null, true, PageQuery.of(null, null));
        assertThat(capturePrivacyQuery().sinceYearlyReset()).isTrue();
    }

    @Test
    void listPrivacyBases_필터를_둘_이상_주면_IAE() {
        assertThatThrownBy(() -> service.listPrivacyBases(DateRangePreset.ALL, null, null, true, PageQuery.of(null, null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageEndingWith("니다.");
        assertThatThrownBy(() -> service.listPrivacyBases(DateRangePreset.LAST_7_DAYS, LocalDate.of(2026, 1, 1), null, false, PageQuery.of(null, null)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.listPrivacyBases(null, LocalDate.of(2026, 1, 1), null, true, PageQuery.of(null, null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void listPrivacyBases_from이_to보다_늦으면_IAE() {
        assertThatThrownBy(() -> service.listPrivacyBases(null, LocalDate.of(2026, 2, 1), LocalDate.of(2026, 1, 1), false, PageQuery.of(null, null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void listPrivacyBases_초과분으로_hasMore를_판정하고_nextCursor로_다음_조회_조건을_복원한다() {
        var rows = List.of(privacyBase(LocalDate.of(2026, 6, 3)), privacyBase(LocalDate.of(2026, 6, 2)), privacyBase(LocalDate.of(2026, 6, 1)));
        when(privacyQueryPort.findBases(any())).thenReturn(rows);

        CursorPage<PrivacyTradeBaseResponse> page = service.listPrivacyBases(null, null, null, false, PageQuery.of(null, 2));

        assertThat(page.items()).containsExactlyElementsOf(rows.subList(0, 2));
        assertThat(page.hasMore()).isTrue();

        org.mockito.Mockito.clearInvocations(privacyQueryPort);
        service.listPrivacyBases(null, null, null, false, PageQuery.of(page.nextCursor(), 2));
        AdminPrivacyBaseQuery next = capturePrivacyQuery();
        assertThat(next.cursorReleaseDate()).isEqualTo(LocalDate.of(2026, 6, 2));
        assertThat(next.cursorId()).isEqualTo(rows.get(1).id());
    }

    @Test
    void listPrivacyBases_깨진_커서는_IAE() {
        assertThatThrownBy(() -> service.listPrivacyBases(null, null, null, false, PageQuery.of("not-a-cursor", null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void listPrivacyBaseSeries_최근_5년_전량을_커서_없이_조회한다() {
        when(privacyQueryPort.findBases(any())).thenReturn(List.of());

        service.listPrivacyBaseSeries();

        assertThat(capturePrivacyQuery()).isEqualTo(new AdminPrivacyBaseQuery(
                LocalDate.now(clock).minusYears(5).plusDays(1), null, false, null, null, null));
    }

    private static AccountSummaryResponse account(Instant createdAt) {
        return new AccountSummaryResponse(UUID.randomUUID(), UUID.randomUUID(), "n", "1234", Broker.TOSS, createdAt);
    }

    @Test
    void listAccounts_전량_포트로_위임한다() {
        when(accountQueryPort.findAll()).thenReturn(List.of());

        service.listAccounts();

        verify(accountQueryPort).findAll();
    }

    @Test
    void listAccountPage_size보다_한건_더_읽어_hasMore와_nextCursor를_만든다() {
        UUID userId = UUID.randomUUID();
        List<AccountSummaryResponse> fetched = List.of(
                account(Instant.parse("2026-07-03T00:00:00Z")), account(Instant.parse("2026-07-02T00:00:00.123456Z")),
                account(Instant.parse("2026-07-01T00:00:00Z")));
        ArgumentCaptor<AdminAccountQuery> captor = ArgumentCaptor.forClass(AdminAccountQuery.class);
        when(accountQueryPort.findPage(captor.capture())).thenReturn(fetched);

        CursorPage<AccountSummaryResponse> page = service.listAccountPage(
                userId, Broker.TOSS, StrategyType.INFINITE, null, null, PageQuery.of(null, 2));

        assertThat(captor.getValue()).isEqualTo(new AdminAccountQuery(userId, Broker.TOSS, StrategyType.INFINITE, null, null, null, 3));
        assertThat(page.items()).hasSize(2);
        assertThat(page.hasMore()).isTrue();
        // 커서는 마지막 노출 행(createdAt|id)이고 마이크로초가 보존된다
        InstantKeyset next = InstantKeyset.decode(page.nextCursor());
        assertThat(next.createdAt()).isEqualTo(Instant.parse("2026-07-02T00:00:00.123456Z"));
        assertThat(next.id()).isEqualTo(page.items().getLast().id());
    }

    @Test
    void listAccountPage_커서를_풀어_포트에_전달하고_잘못된_커서는_IAE() {
        InstantKeyset after = new InstantKeyset(Instant.parse("2026-07-01T00:00:00Z"), UUID.randomUUID());
        when(accountQueryPort.findPage(org.mockito.ArgumentMatchers.any())).thenReturn(List.of());

        service.listAccountPage(null, null, null, null, null,
                PageQuery.of(InstantKeyset.encode(after.createdAt(), after.id()), 10));

        ArgumentCaptor<AdminAccountQuery> captor = ArgumentCaptor.forClass(AdminAccountQuery.class);
        verify(accountQueryPort).findPage(captor.capture());
        assertThat(captor.getValue().after()).isEqualTo(after);
        assertThatThrownBy(() -> service.listAccountPage(null, null, null, null, null, PageQuery.of("bad!", 10)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("커서가 올바르지 않습니다.");
    }

    @Test
    void listAccountPage_from이_to보다_늦으면_IAE() {
        assertThatThrownBy(() -> service.listAccountPage(null, null, null,
                LocalDate.of(2026, 7, 2), LocalDate.of(2026, 7, 1), PageQuery.of(null, 10)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void listUserAccounts_사용자만_필터하고_limit_없이_전량_조회한다() {
        UUID userId = UUID.randomUUID();
        when(accountQueryPort.findPage(new AdminAccountQuery(userId, null, null, null, null, null, null))).thenReturn(List.of());

        service.listUserAccounts(userId);

        verify(accountQueryPort).findPage(new AdminAccountQuery(userId, null, null, null, null, null, null));
    }

    @Test
    void listTrades_기간_생략이면_30일_기본값_없이_전체_조회한다() {
        ArgumentCaptor<AdminTradeQuery> captor = ArgumentCaptor.forClass(AdminTradeQuery.class);
        when(tradingQueryPort.findOrders(captor.capture())).thenReturn(List.of());

        CursorPage<OrderResponse> page = service.listTrades(null, null, null, null, null, PageQuery.of(null, 50));

        assertThat(captor.getValue()).isEqualTo(new AdminTradeQuery(null, null, null, null, null, null, null, 51));
        assertThat(page.hasMore()).isFalse();
        assertThat(page.nextCursor()).isNull();
    }

    @Test
    void listTrades_커서는_tradeDate와_id이고_다음_페이지_조회에_그대로_쓰인다() {
        UUID accountId = UUID.randomUUID();
        OrderResponse o1 = order(LocalDate.of(2026, 7, 3));
        OrderResponse o2 = order(LocalDate.of(2026, 7, 2));
        when(tradingQueryPort.findOrders(org.mockito.ArgumentMatchers.any())).thenReturn(List.of(o1, o2));

        CursorPage<OrderResponse> first = service.listTrades(null, accountId, null, null, null, PageQuery.of(null, 1));
        service.listTrades(null, accountId, null, null, null, PageQuery.of(first.nextCursor(), 1));

        ArgumentCaptor<AdminTradeQuery> captor = ArgumentCaptor.forClass(AdminTradeQuery.class);
        verify(tradingQueryPort, org.mockito.Mockito.times(2)).findOrders(captor.capture());
        assertThat(first.items()).containsExactly(o1);
        assertThat(captor.getAllValues().getLast().cursorTradeDate()).isEqualTo(o1.tradeDate());
        assertThat(captor.getAllValues().getLast().cursorId()).isEqualTo(o1.id());
        assertThat(captor.getAllValues().getLast().accountId()).isEqualTo(accountId);
    }

    @Test
    void listTrades_from이_to보다_늦으면_IAE() {
        assertThatThrownBy(() -> service.listTrades(null, null, null,
                LocalDate.of(2026, 7, 2), LocalDate.of(2026, 7, 1), PageQuery.of(null, 10)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void listAuditLogs_날짜를_KST_반열린_구간으로_바꿔_포트에_전달한다() {
        when(auditLogPort.findPage(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of());

        service.listAuditLogs(LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 2), PageQuery.of(null, 10));

        // 7/1 00:00 KST = 6/30 15:00Z, 7/2 포함이라 상한은 7/3 00:00 KST = 7/2 15:00Z(미포함)
        verify(auditLogPort).findPage(
                new KstDateRange(Instant.parse("2026-06-30T15:00:00Z"), Instant.parse("2026-07-02T15:00:00Z")), null, 11);
    }

    private static OrderResponse order(LocalDate tradeDate) {
        return new OrderResponse(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID(), tradeDate,
                StrategyTicker.SOXL, OrderType.LIMIT, OrderTiming.AT_OPEN, OrderDirection.SELL,
                "SELL_01", BigDecimal.ONE, BigDecimal.TEN, OrderStatus.PLACED, "E1", null, null);
    }
}
