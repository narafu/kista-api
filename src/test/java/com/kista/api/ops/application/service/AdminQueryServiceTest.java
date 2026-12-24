package com.kista.api.ops.application.service;

import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.shared.support.FixedClockTestConfig;
import java.time.Clock;
import com.kista.api.ops.domain.model.AccountSummaryResponse;
import com.kista.api.ops.domain.model.AdminStats;
import com.kista.api.ops.domain.model.AuditAction;
import com.kista.tradingcore.trading.domain.model.AdminOrderFilter;
import com.kista.shared.kernel.Broker;
import com.kista.api.user.application.port.output.UserPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.account.domain.model.AccountPageQuery;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.privacy.domain.model.PrivacyBasePageQuery;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBaseView;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.domain.model.AdminOrderPageQuery;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.api.ops.domain.model.PrivacyTradeBaseResponse;
import com.kista.api.ops.domain.model.OrderResponse;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.InstantKeyset;
import com.kista.shared.platform.time.KstDateRange;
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
import static com.kista.tradingcore.support.TradingFixtures.anAccount;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import com.kista.api.user.domain.model.UserStatus;

@ExtendWith(MockitoExtension.class)
class AdminQueryServiceTest {

    @Mock UserPort userPort;
    @Mock AccountPort accountPort;
    @Mock AuditLogStore auditLogStore;
    @Mock OrderPort orderPort;
    @Mock StrategyPort strategyPort;
    @Mock PrivacyTradePort privacyTradePort;
    @Mock AppErrorLogStore appErrorLogStore;

    final Clock clock = FixedClockTestConfig.FIXED; // 고정 시각
    AdminQueryService service;

    @BeforeEach
    void setUp() {
        service = new AdminQueryService(userPort, accountPort, auditLogStore, orderPort, strategyPort, privacyTradePort, appErrorLogStore, clock);
    }

    @Test
    void resolveErrorLog_조치_완료하고_감사로그를_남긴다() {
        java.util.UUID adminId = java.util.UUID.randomUUID(), id = java.util.UUID.randomUUID();

        service.resolveErrorLog(adminId, id);

        org.mockito.Mockito.verify(appErrorLogStore).resolve(id);
        org.mockito.Mockito.verify(auditLogStore).log(adminId, AuditAction.ERROR_LOG_RESOLVE, id, null);
    }

    @Test
    void getStats_상태별_카운트를_단일_GROUP_BY_조회로_합산한다() {
        Map<UserStatus, Long> byStatus = new EnumMap<>(UserStatus.class);
        byStatus.put(UserStatus.PENDING, 3L);
        byStatus.put(UserStatus.ACTIVE, 10L);
        byStatus.put(UserStatus.REJECTED, 2L);
        when(userPort.countGroupByStatus()).thenReturn(byStatus);
        when(accountPort.countAll()).thenReturn(7L);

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
        when(accountPort.countAll()).thenReturn(0L);

        AdminStats result = service.getStats();

        assertThat(result).isEqualTo(new AdminStats(5L, 0L, 5L, 0L, 0L));
    }

    private static PrivacyTradeBaseView privacyBase(LocalDate releaseDate) {
        return new PrivacyTradeBaseView(UUID.randomUUID(), releaseDate, "SOXL", new BigDecimal("10000"),
                BigDecimal.ZERO, null, 0, List.of(), false, false);
    }

    private PrivacyBasePageQuery capturePrivacyQuery() {
        ArgumentCaptor<PrivacyBasePageQuery> captor = ArgumentCaptor.forClass(PrivacyBasePageQuery.class);
        verify(privacyTradePort).findPageForAdmin(captor.capture());
        return captor.getValue();
    }

    @Test
    void listPrivacyBases_필터없으면_전체_조건으로_size_더하기_1건을_조회한다() {
        when(privacyTradePort.findPageForAdmin(any())).thenReturn(List.of());

        service.listPrivacyBases(null, null, false, PageQuery.of(null, 30));

        assertThat(capturePrivacyQuery()).isEqualTo(new PrivacyBasePageQuery(null, null, false, null, null, 31));
    }

    @Test
    void listPrivacyBases_from_to_sinceYearlyReset을_그대로_넘긴다() {
        when(privacyTradePort.findPageForAdmin(any())).thenReturn(List.of());
        service.listPrivacyBases(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 3, 31), false, PageQuery.of(null, null));
        PrivacyBasePageQuery byDates = capturePrivacyQuery();
        assertThat(byDates.from()).isEqualTo(LocalDate.of(2026, 1, 1));
        assertThat(byDates.to()).isEqualTo(LocalDate.of(2026, 3, 31));

        org.mockito.Mockito.clearInvocations(privacyTradePort);
        service.listPrivacyBases(null, null, true, PageQuery.of(null, null));
        assertThat(capturePrivacyQuery().sinceYearlyReset()).isTrue();
    }

    @Test
    void listPrivacyBases_기간과_sinceYearlyReset을_함께_주면_IAE() {
        assertThatThrownBy(() -> service.listPrivacyBases(LocalDate.of(2026, 1, 1), null, true, PageQuery.of(null, null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void listPrivacyBases_from이_to보다_늦으면_IAE() {
        assertThatThrownBy(() -> service.listPrivacyBases(LocalDate.of(2026, 2, 1), LocalDate.of(2026, 1, 1), false, PageQuery.of(null, null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void listPrivacyBases_초과분으로_hasMore를_판정하고_nextCursor로_다음_조회_조건을_복원한다() {
        var rows = List.of(privacyBase(LocalDate.of(2026, 6, 3)), privacyBase(LocalDate.of(2026, 6, 2)), privacyBase(LocalDate.of(2026, 6, 1)));
        when(privacyTradePort.findPageForAdmin(any())).thenReturn(rows);

        CursorPage<PrivacyTradeBaseResponse> page = service.listPrivacyBases(null, null, false, PageQuery.of(null, 2));

        assertThat(page.items()).containsExactlyElementsOf(rows.subList(0, 2).stream().map(PrivacyTradeBaseResponse::from).toList());
        assertThat(page.hasMore()).isTrue();

        org.mockito.Mockito.clearInvocations(privacyTradePort);
        service.listPrivacyBases(null, null, false, PageQuery.of(page.nextCursor(), 2));
        PrivacyBasePageQuery next = capturePrivacyQuery();
        assertThat(next.cursorReleaseDate()).isEqualTo(LocalDate.of(2026, 6, 2));
        assertThat(next.cursorId()).isEqualTo(rows.get(1).id());
    }

    @Test
    void listPrivacyBases_깨진_커서는_IAE() {
        assertThatThrownBy(() -> service.listPrivacyBases(null, null, false, PageQuery.of("not-a-cursor", null)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void listPrivacyBaseSeries_최근_5년_전량을_커서_없이_조회한다() {
        when(privacyTradePort.findPageForAdmin(any())).thenReturn(List.of());

        service.listPrivacyBaseSeries();

        assertThat(capturePrivacyQuery()).isEqualTo(new PrivacyBasePageQuery(
                LocalDate.now(clock).minusYears(5).plusDays(1), null, false, null, null, null));
    }

    private static Account account(Instant createdAt) {
        return anAccount().nickname("n").accountNo("1234").brokerAccountCode("code").createdAt(createdAt).build();
    }

    @Test
    void listAccounts_조건_없이_전량_조회하고_자격증명_없는_요약으로_좁힌다() {
        Account a = account(Instant.parse("2026-07-01T00:00:00Z"));
        when(accountPort.findPage(new AccountPageQuery(null, null, null, null, null, null, null, null))).thenReturn(List.of(a));

        List<AccountSummaryResponse> result = service.listAccounts();

        assertThat(result).containsExactly(new AccountSummaryResponse(a.id(), a.userId(), "n", "1234", Broker.TOSS, a.createdAt()));
    }

    @Test
    void listAccountPage_size보다_한건_더_읽어_hasMore와_nextCursor를_만든다() {
        UUID userId = UUID.randomUUID();
        List<Account> fetched = List.of(
                account(Instant.parse("2026-07-03T00:00:00Z")), account(Instant.parse("2026-07-02T00:00:00.123456Z")),
                account(Instant.parse("2026-07-01T00:00:00Z")));
        ArgumentCaptor<AccountPageQuery> captor = ArgumentCaptor.forClass(AccountPageQuery.class);
        when(accountPort.findPage(captor.capture())).thenReturn(fetched);

        CursorPage<AccountSummaryResponse> page = service.listAccountPage(
                userId, Broker.TOSS, StrategyType.INFINITE, null, null, PageQuery.of(null, 2));

        assertThat(captor.getValue()).isEqualTo(new AccountPageQuery(userId, Broker.TOSS, StrategyType.INFINITE, null, null, null, null, 3));
        assertThat(page.items()).hasSize(2);
        assertThat(page.hasMore()).isTrue();
        // 커서는 마지막 노출 행(createdAt|id)이고 마이크로초가 보존된다
        InstantKeyset next = InstantKeyset.decode(page.nextCursor());
        assertThat(next.createdAt()).isEqualTo(Instant.parse("2026-07-02T00:00:00.123456Z"));
        assertThat(next.id()).isEqualTo(page.items().getLast().id());
    }

    @Test
    void listAccountPage_생성일_구간을_KST_반열린_Instant_구간으로_바꿔_전달한다() {
        when(accountPort.findPage(any())).thenReturn(List.of());

        service.listAccountPage(null, null, null, LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 2), PageQuery.of(null, 10));

        // 7/1 00:00 KST = 6/30 15:00Z, 7/2 포함이라 상한은 7/3 00:00 KST = 7/2 15:00Z(미포함)
        verify(accountPort).findPage(new AccountPageQuery(null, null, null,
                Instant.parse("2026-06-30T15:00:00Z"), Instant.parse("2026-07-02T15:00:00Z"), null, null, 11));
    }

    @Test
    void listAccountPage_커서를_풀어_포트에_전달하고_잘못된_커서는_IAE() {
        InstantKeyset after = new InstantKeyset(Instant.parse("2026-07-01T00:00:00Z"), UUID.randomUUID());
        when(accountPort.findPage(any())).thenReturn(List.of());

        service.listAccountPage(null, null, null, null, null,
                PageQuery.of(InstantKeyset.encode(after.createdAt(), after.id()), 10));

        ArgumentCaptor<AccountPageQuery> captor = ArgumentCaptor.forClass(AccountPageQuery.class);
        verify(accountPort).findPage(captor.capture());
        assertThat(captor.getValue().cursorCreatedAt()).isEqualTo(after.createdAt());
        assertThat(captor.getValue().cursorId()).isEqualTo(after.id());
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
        when(accountPort.findPage(new AccountPageQuery(userId, null, null, null, null, null, null, null))).thenReturn(List.of());

        service.listUserAccounts(userId);

        verify(accountPort).findPage(new AccountPageQuery(userId, null, null, null, null, null, null, null));
    }

    @Test
    void listTrades_기간_생략이면_30일_기본값_없이_전체_조회한다() {
        ArgumentCaptor<AdminOrderPageQuery> captor = ArgumentCaptor.forClass(AdminOrderPageQuery.class);
        when(orderPort.findPageForAdmin(captor.capture())).thenReturn(List.of());

        CursorPage<OrderResponse> page = service.listTrades(new AdminOrderFilter(null, null, null, null, null, null, null), PageQuery.of(null, 50));

        assertThat(captor.getValue()).isEqualTo(new AdminOrderPageQuery(new AdminOrderFilter(null, null, null, null, null, null, null), null, null, 51));
        assertThat(page.hasMore()).isFalse();
        assertThat(page.nextCursor()).isNull();
    }

    @Test
    void listTrades_커서는_tradeDate와_id이고_다음_페이지_조회에_그대로_쓰인다() {
        UUID accountId = UUID.randomUUID();
        Order o1 = order(LocalDate.of(2026, 7, 3));
        Order o2 = order(LocalDate.of(2026, 7, 2));
        when(orderPort.findPageForAdmin(any())).thenReturn(List.of(o1, o2));

        CursorPage<OrderResponse> first = service.listTrades(new AdminOrderFilter(null, null, null, accountId, null, null, null), PageQuery.of(null, 1));
        service.listTrades(new AdminOrderFilter(null, null, null, accountId, null, null, null), PageQuery.of(first.nextCursor(), 1));

        ArgumentCaptor<AdminOrderPageQuery> captor = ArgumentCaptor.forClass(AdminOrderPageQuery.class);
        verify(orderPort, org.mockito.Mockito.times(2)).findPageForAdmin(captor.capture());
        assertThat(first.items()).containsExactly(OrderResponse.from(o1));
        assertThat(captor.getAllValues().getLast().cursorTradeDate()).isEqualTo(o1.tradeDate());
        assertThat(captor.getAllValues().getLast().cursorId()).isEqualTo(o1.id());
        assertThat(captor.getAllValues().getLast().filter().accountId()).isEqualTo(accountId);
    }

    @Test
    void listTrades_방향과_상태_필터를_조회_조건으로_넘긴다() {
        ArgumentCaptor<AdminOrderPageQuery> captor = ArgumentCaptor.forClass(AdminOrderPageQuery.class);
        when(orderPort.findPageForAdmin(captor.capture())).thenReturn(List.of());

        service.listTrades(new AdminOrderFilter(null, null, null, null, null, OrderDirection.SELL, OrderStatus.CANCELLED), PageQuery.of(null, 50));

        assertThat(captor.getValue().filter().direction()).isEqualTo(OrderDirection.SELL);
        assertThat(captor.getValue().filter().status()).isEqualTo(OrderStatus.CANCELLED);
    }

    @Test
    void listTrades_from이_to보다_늦으면_IAE() {
        assertThatThrownBy(() -> service.listTrades(new AdminOrderFilter(
                LocalDate.of(2026, 7, 2), LocalDate.of(2026, 7, 1), null, null, null, null, null), PageQuery.of(null, 10)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void listAuditLogs_날짜를_KST_반열린_구간으로_바꿔_포트에_전달한다() {
        when(auditLogStore.findPage(org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of());

        service.listAuditLogs(LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 2), PageQuery.of(null, 10));

        // 7/1 00:00 KST = 6/30 15:00Z, 7/2 포함이라 상한은 7/3 00:00 KST = 7/2 15:00Z(미포함)
        verify(auditLogStore).findPage(
                new KstDateRange(Instant.parse("2026-06-30T15:00:00Z"), Instant.parse("2026-07-02T15:00:00Z")), null, 11);
    }

    private static Order order(LocalDate tradeDate) {
        return anOrder()
                .tradeDate(tradeDate)
                .orderType(OrderType.LIMIT)
                .timing(OrderTiming.AT_OPEN)
                .direction(OrderDirection.SELL)
                .orderLeg("SELL_01")
                .quantity(BigDecimal.ONE)
                .price(BigDecimal.TEN)
                .status(OrderStatus.PLACED)
                .externalOrderId("E1")
                .build();
    }

    @Test
    void getAnomalies_비활성_기준일수가_1보다_작으면_IAE() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.getAnomalies(0))
                .isInstanceOf(IllegalArgumentException.class);
        org.mockito.Mockito.verifyNoInteractions(accountPort, orderPort);
    }

    // 7일이면 오늘을 포함한 7일 — 6일 전부터 오늘까지
    @Test
    void getAnomalies_오늘을_포함한_기준일수만큼_거래를_조회한다() {
        LocalDate today = LocalDate.now(clock);

        service.getAnomalies(7);

        verify(orderPort).findDistinctAccountIdsByTradeDateBetween(today.minusDays(6), today);
    }
}
