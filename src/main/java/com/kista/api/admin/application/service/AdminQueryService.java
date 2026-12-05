package com.kista.api.admin.application.service;

import com.kista.api.admin.domain.model.AccountSummaryResponse;
import com.kista.api.admin.domain.model.AdminAnomalies;
import com.kista.api.admin.domain.model.AdminStats;
import com.kista.api.admin.domain.model.AppErrorLog;
import com.kista.api.admin.domain.model.AuditLog;
import com.kista.api.admin.domain.model.OrderResponse;
import com.kista.api.admin.domain.model.StrategySummaryResponse;
import com.kista.api.admin.domain.model.StrategyResponse;
import com.kista.api.admin.domain.model.PrivacyTradeBaseResponse;
import com.kista.api.admin.application.port.output.*;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.account.domain.model.AccountPageQuery;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.privacy.domain.model.PrivacyBasePageQuery;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.domain.model.AdminOrderPageQuery;
import com.kista.shared.kernel.Broker;
import com.kista.shared.platform.time.DateRangePreset;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.InstantKeyset;
import com.kista.shared.platform.page.KeysetCursor;
import com.kista.shared.platform.time.KstDateRange;
import com.kista.shared.platform.page.PageQuery;
import com.kista.api.user.application.port.output.UserPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.api.user.domain.model.UserStatus;

// 클래스 레벨 @Transactional은 두지 않는다 — 순수 DB 조회 메서드에만 개별로 @Transactional(readOnly = true)을 붙이고,
// privacyTradePort 조회는 어댑터가 자기 읽기 트랜잭션을 연다.
// 관리자 조회 전용 서비스 — 통계, 계좌·거래·감사·이상 조회 통합
@Service
@RequiredArgsConstructor
public class AdminQueryService {

    private final UserPort userPort;
    private final AccountPort accountPort; // trading-core 계좌 조회 — 응답용 AccountSummaryResponse로 좁혀 반환
    private final AuditLogPort auditLogPort;
    private final OrderPort orderPort; // trading-core 주문 조회
    private final StrategyPort strategyPort; // trading-core 전략 조회
    private final PrivacyTradePort privacyTradePort; // trading-core PRIVACY 기준 매매표 조회
    private final AppErrorLogPort appErrorLogPort;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    public AdminStats getStats() {
        // 상태별 카운트를 단일 GROUP BY 쿼리로 조회 (countAll+countByStatus×3 직렬 호출 대체)
        Map<UserStatus, Long> byStatus = userPort.countGroupByStatus();
        long pendingCount = byStatus.getOrDefault(UserStatus.PENDING, 0L);
        long activeCount = byStatus.getOrDefault(UserStatus.ACTIVE, 0L);
        long rejectedCount = byStatus.getOrDefault(UserStatus.REJECTED, 0L);
        long totalUsers = pendingCount + activeCount + rejectedCount;
        long totalAccounts = accountPort.countAll();
        return new AdminStats(totalUsers, pendingCount, activeCount, rejectedCount, totalAccounts);
    }

    // 전량 — 응답 조립용 id→계좌 매핑 소비
    public List<AccountSummaryResponse> listAccounts() {
        return findAccounts(new AccountPageQuery(null, null, null, null, null, null, null, null));
    }

    // 계좌 keyset 페이지 — created_at DESC, id DESC. 필터는 null이면 미적용, 날짜는 KST 생성일 양끝 포함
    public CursorPage<AccountSummaryResponse> listAccountPage(UUID userId, Broker broker, StrategyType strategyType,
                                                              LocalDate from, LocalDate to, PageQuery page) {
        // 생성일(KST) 구간을 Instant 반열린 구간으로 — 역순이면 IAE(400)
        KstDateRange range = KstDateRange.of(from, to);
        InstantKeyset after = InstantKeyset.decode(page.cursor());
        List<AccountSummaryResponse> fetched = findAccounts(new AccountPageQuery(
                userId, broker, strategyType, range.from(), range.toExclusive(),
                after == null ? null : after.createdAt(), after == null ? null : after.id(), page.fetchSize()));
        return CursorPage.of(fetched, page.size(), a -> InstantKeyset.encode(a.createdAt(), a.id()));
    }

    // 한 사용자의 계좌 전량 — 구조적으로 작다(사용자당 계좌 수 제한)
    public List<AccountSummaryResponse> listUserAccounts(UUID userId) {
        return findAccounts(new AccountPageQuery(userId, null, null, null, null, null, null, null));
    }

    // 계좌 조회 → 응답 요약(자격증명 제외)
    private List<AccountSummaryResponse> findAccounts(AccountPageQuery query) {
        return accountPort.findPage(query).stream().map(AccountSummaryResponse::from).toList();
    }

    // 거래 keyset 페이지 — trade_date DESC, id DESC. 필터·기간은 null이면 미적용(기간 생략 = 전체)
    public CursorPage<OrderResponse> listTrades(UUID userId, UUID accountId, UUID strategyId,
                                                LocalDate from, LocalDate to, PageQuery page) {
        requireOrdered(from, to);
        // 커서(tradeDate|id) 해석 — 첫 페이지는 null, 형식 오류는 IAE(400)
        TradeCursor cursor = page.cursor() == null ? null : KeysetCursor.decode(page.cursor(), 2,
                p -> new TradeCursor(LocalDate.parse(p.getFirst()), UUID.fromString(p.getLast())));
        List<OrderResponse> fetched = orderPort.findPageForAdmin(new AdminOrderPageQuery(
                from, to, userId, accountId, strategyId,
                cursor == null ? null : cursor.tradeDate(), cursor == null ? null : cursor.id(), page.fetchSize()))
                .stream().map(OrderResponse::from).toList();
        return CursorPage.of(fetched, page.size(), o -> KeysetCursor.encode(o.tradeDate().toString(), o.id().toString()));
    }

    // 거래 커서 값 — tradeDate|id
    private record TradeCursor(LocalDate tradeDate, UUID id) {}

    // 감사 로그 keyset 페이지 — created_at DESC, id DESC
    @Transactional(readOnly = true)
    public CursorPage<AuditLog> listAuditLogs(LocalDate from, LocalDate to, PageQuery page) {
        List<AuditLog> fetched = auditLogPort.findPage(KstDateRange.of(from, to), InstantKeyset.decode(page.cursor()), page.fetchSize());
        return CursorPage.of(fetched, page.size(), l -> InstantKeyset.encode(l.createdAt(), l.id()));
    }

    // 날짜 구간 검증 — 시작일이 종료일보다 늦으면 IAE(400)
    private static void requireOrdered(LocalDate from, LocalDate to) {
        KstDateRange.of(from, to);
    }

    // from/to null = inactiveDays 기준
    public AdminAnomalies getAnomalies(int inactiveDays, LocalDate from, LocalDate to) {
        LocalDate today = LocalDate.now(clock);
        LocalDate rangeFrom = from != null ? from : today.minusDays(inactiveDays);
        LocalDate rangeTo   = to   != null ? to   : today;
        List<AccountSummaryResponse> allAccounts = listAccounts();

        // 배치 조회: 모든 계좌의 전략을 한 번에 조회 (N+1 방지)
        Map<UUID, List<StrategyResponse>> strategiesByAccountId = listStrategiesByAccountIds(
                allAccounts.stream().map(AccountSummaryResponse::id).collect(Collectors.toSet()));

        // PAUSED 전략이 있는 계좌
        List<AccountSummaryResponse> pausedAccounts = allAccounts.stream()
                .filter(a -> strategiesByAccountId.getOrDefault(a.id(), List.of()).stream()
                        .anyMatch(st -> st.status() == StrategyStatus.PAUSED))
                .toList();

        // 범위 내 거래 있는 accountId 집합 (distinct만 필요 → 별도 쿼리로 최소 데이터 로드)
        Set<UUID> activeAccountIds = new HashSet<>(
                orderPort.findDistinctAccountIdsByTradeDateBetween(rangeFrom, rangeTo));

        // ACTIVE 전략이 있지만 범위 내 거래 없는 계좌
        List<AccountSummaryResponse> inactiveAccounts = allAccounts.stream()
                .filter(a -> strategiesByAccountId.getOrDefault(a.id(), List.of()).stream()
                        .anyMatch(st -> st.status() == StrategyStatus.ACTIVE))
                .filter(a -> !activeAccountIds.contains(a.id()))
                .toList();

        return new AdminAnomalies(pausedAccounts, inactiveAccounts);
    }

    // strategy_cycle.id → strategyId + strategy.type 배치 조회 (관리자 거래내역 전략 식별용)
    public Map<UUID, StrategySummaryResponse> getStrategySummariesByCycleIds(Set<UUID> cycleIds) {
        return strategyPort.findSummariesByCycleIds(cycleIds).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> StrategySummaryResponse.from(e.getValue())));
    }

    // PRIVACY 기준 매매표 keyset 페이지 — release_date DESC, id DESC. range·from/to·sinceYearlyReset은 동시에 하나만(전부 null이면 전체)
    public CursorPage<PrivacyTradeBaseResponse> listPrivacyBases(DateRangePreset range, LocalDate from, LocalDate to,
                                                                 boolean sinceYearlyReset, PageQuery page) {
        requireOrdered(from, to);
        int filters = (range != null ? 1 : 0) + (from != null || to != null ? 1 : 0) + (sinceYearlyReset ? 1 : 0);
        if (filters > 1) {
            throw new IllegalArgumentException("range, from·to, sinceYearlyReset는 동시에 지정할 수 없습니다.");
        }
        // range는 KST 오늘 기준 시작일로 환산(ALL은 하한 없음)
        LocalDate rangeFrom = range == null ? from : range.startDate(LocalDate.now(clock));
        // 커서(releaseDate|id) 해석 — 첫 페이지는 null, 형식 오류는 IAE(400)
        BaseCursor cursor = page.cursor() == null ? null : KeysetCursor.decode(page.cursor(), 2,
                p -> new BaseCursor(LocalDate.parse(p.getFirst()), UUID.fromString(p.getLast())));
        List<PrivacyTradeBaseResponse> fetched = findBases(new PrivacyBasePageQuery(
                rangeFrom, to, sinceYearlyReset,
                cursor == null ? null : cursor.releaseDate(), cursor == null ? null : cursor.id(), page.fetchSize()));
        return CursorPage.of(fetched, page.size(), b -> KeysetCursor.encode(b.releaseDate().toString(), b.id().toString()));
    }

    // 기준 매매표 커서 값 — releaseDate|id
    private record BaseCursor(LocalDate releaseDate, UUID id) {}

    // PRIVACY 기준 매매표 차트 시계열 — 최근 5년 전량(candles 최대 범위와 동일), release_date DESC, id DESC
    public List<PrivacyTradeBaseResponse> listPrivacyBaseSeries() {
        // ponytail: 5년 이전 이력은 잘린다 — 필요해지면 상한을 늘리거나 페이지형으로 전환
        LocalDate from = LocalDate.now(clock).minusYears(5).plusDays(1);
        return findBases(new PrivacyBasePageQuery(from, null, false, null, null, null));
    }

    // 기준 매매표 조회 view → admin 응답 입력
    private List<PrivacyTradeBaseResponse> findBases(PrivacyBasePageQuery query) {
        return privacyTradePort.findPageForAdmin(query).stream().map(PrivacyTradeBaseResponse::from).toList();
    }

    // 계좌 선택 이후 전략 선택 UI용 목록
    public List<StrategyResponse> listStrategies(UUID accountId) {
        return strategyPort.findByAccountId(accountId).stream().map(StrategyResponse::from).toList();
    }

    // 여러 계좌 ID → 전략 목록 배치 조회 (관리자 계좌 목록 전략 표시용)
    public Map<UUID, List<StrategyResponse>> listStrategiesByAccountIds(Set<UUID> accountIds) {
        return strategyPort.findByAccountIds(accountIds).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().stream().map(StrategyResponse::from).toList()));
    }

    // 앱 에러 로그(미처리) keyset 페이지 — created_at DESC, id DESC / 소프트 삭제
    @Transactional(readOnly = true)
    public CursorPage<AppErrorLog> listErrorLogs(LocalDate from, LocalDate to, PageQuery page) {
        List<AppErrorLog> fetched = appErrorLogPort.findPage(KstDateRange.of(from, to), InstantKeyset.decode(page.cursor()), page.fetchSize());
        return CursorPage.of(fetched, page.size(), l -> InstantKeyset.encode(l.createdAt(), l.id()));
    }

    @Transactional
    public void deleteErrorLog(UUID id) {
        appErrorLogPort.resolve(id);
    }
}
