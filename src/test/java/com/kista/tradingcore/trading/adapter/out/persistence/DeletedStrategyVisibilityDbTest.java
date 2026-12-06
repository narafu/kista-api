package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.shared.support.DataJpaTestBase;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.CycleHistoryQuery;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.CyclePositionHistoryEntry;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCyclePageQuery;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 삭제된 전략의 행이 계좌·사용자·기간을 가로지르는 조회에서 어떻게 보이는지 고정한다 (소프트 삭제 규칙 리팩토링 전 동작 보존 테스트)
// 한 계좌에 살아 있는 전략 L, 실제 삭제 경로로 지운 D1, 전략 행만 지운 D2를 두고 같은 조회로 비교한다
// 주문은 사이클이 아니라 계좌 기준 조회라 삭제 전략의 행도 그대로 나온다 — 현재 동작을 그대로 고정한다(아래 pin 테스트)
@Import({
        StrategyPersistenceAdapter.class,
        StrategyCyclePersistenceAdapter.class,
        CyclePositionPersistenceAdapter.class,
        CycleCapitalEventPersistenceAdapter.class,
        OrderPersistenceAdapter.class
})
@Execution(ExecutionMode.SAME_THREAD)
class DeletedStrategyVisibilityDbTest extends DataJpaTestBase {

    private static final Instant BASE = Instant.parse("2026-03-10T00:00:00Z"); // 포지션 생성 기준 시각
    private static final LocalDate TRADE_DATE = LocalDate.of(2026, 3, 10);

    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;
    @Autowired StrategyPersistenceAdapter strategyAdapter;
    @Autowired StrategyCyclePersistenceAdapter cycleAdapter;
    @Autowired CyclePositionPersistenceAdapter positionAdapter;
    @Autowired CycleCapitalEventPersistenceAdapter capitalEventAdapter;
    @Autowired OrderPersistenceAdapter orderAdapter;

    private UUID userId;
    private UUID accountId;
    private Chain live;     // 살아 있는 전략 (SOXL)
    private Chain deleted1; // 실제 삭제 경로로 지운 전략 (TQQQ)
    private Chain deleted2; // strategy.deleted_at만 찍은 전략 (USD)

    // 전략 하나의 행 묶음 — 포지션 id 2개, 사이클 id, 전략 id
    private record Chain(UUID strategyId, UUID cycleId, List<UUID> positionIds) {}

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        accountId = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), now())",
                accountId, userId, "테스트계좌", "TOSS", "74420614", "01", "key", "secret");

        live = seed("SOXL");
        deleted1 = seed("TQQQ");
        deleted2 = seed("USD");

        // D1은 전략 삭제 서비스(StrategyStateWriter.delete)와 같은 경로로 지운다 — 루트 전략 한 행만 지운다
        em.flush();
        strategyAdapter.delete(deleted1.strategyId());
        // D2는 루트 행만 지운다 — 자식에 삭제 표시가 없어도 가로지르는 조회가 가려야 한다
        jdbc.update("UPDATE trading.strategy SET deleted_at = now() WHERE id = ?", deleted2.strategyId());
        em.clear();
    }

    // 전략 + 버전 + 열린 사이클 + 포지션 2개 + 원장 이벤트 + 주문 3건(체결 BUY·PLANNED BUY·PLACED SELL)을 JDBC로 넣는다
    private Chain seed(String ticker) {
        UUID strategyId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_seed_type, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, now(), now())",
                strategyId, accountId, "INFINITE", ticker, "ACTIVE", "NONE");
        jdbc.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, 1, now())", versionId, strategyId);
        jdbc.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) VALUES (?, ?, ?, 1000.00, 0, ?, ?)",
                cycleId, strategyId, versionId, TRADE_DATE, Timestamp.from(BASE));
        UUID p1 = insertPosition(cycleId, BASE.plusSeconds(3600));
        UUID p2 = insertPosition(cycleId, BASE.plusSeconds(7200));
        jdbc.update("INSERT INTO trading.cycle_capital_event (strategy_cycle_id, cycle_position_id, kind, deposit_delta, holdings_delta, principal_delta, occurred_at) VALUES (?, ?, 'INJECT', 100.00, 0, 100.00, ?)",
                cycleId, p1, Timestamp.from(BASE.plusSeconds(3600)));
        insertOrder(cycleId, ticker, "BUY", "FILLED", "L_FILLED", 5, "10.00", 5, "EXT-" + ticker);
        insertOrder(cycleId, ticker, "BUY", "PLANNED", "L_PLANNED", 2, "10.00", null, null);
        insertOrder(cycleId, ticker, "SELL", "PLACED", "L_SELL", 3, "12.00", null, "EXT-S-" + ticker);
        return new Chain(strategyId, cycleId, List.of(p1, p2));
    }

    private UUID insertPosition(UUID cycleId, Instant createdAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, closing_price, avg_price, holdings, created_at) VALUES (?, ?, 100.00, 10.00, 10.00, 5, ?)",
                id, cycleId, Timestamp.from(createdAt));
        return id;
    }

    private void insertOrder(UUID cycleId, String ticker, String direction, String status, String leg,
                             int quantity, String price, Integer filledQuantity, String externalOrderId) {
        jdbc.update("INSERT INTO trading.orders (account_id, strategy_cycle_id, trade_date, ticker, order_type, timing, direction, order_leg, price, quantity, status, external_order_id, filled_quantity, filled_price, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, 'LOC', 'AT_CLOSE', ?, ?, ?, ?, ?, ?, ?, ?, now(), now())",
                accountId, cycleId, TRADE_DATE, ticker, direction, leg, new BigDecimal(price), quantity, status,
                externalOrderId, filledQuantity, filledQuantity == null ? null : new BigDecimal(price));
    }

    private static CycleHistoryQuery window() {
        return new CycleHistoryQuery(BASE.minusSeconds(86400), BASE.plusSeconds(86400), null, null, 50);
    }

    // ===== 사이클·포지션: 삭제된 전략은 보이지 않는다 =====

    @Test
    void userStatsLoad_findByUserAndRange_returnsOnlyLiveStrategyPositions() {
        List<CyclePosition> result = positionAdapter.findByUserAndRange(userId, BASE.minusSeconds(86400), BASE.plusSeconds(86400));

        assertThat(result).extracting(CyclePosition::id).containsExactlyInAnyOrderElementsOf(live.positionIds());
    }

    @Test
    void accountHistory_findByAccountIdWithCursor_returnsOnlyLiveStrategyPositions() {
        List<CyclePositionHistoryEntry> result = positionAdapter.findByAccountIdWithCursor(accountId, window());

        assertThat(result).extracting(CyclePositionHistoryEntry::id).containsExactlyInAnyOrderElementsOf(live.positionIds());
    }

    @Test
    void findLatestPerStrategyByUser_returnsOnlyLiveStrategyLatestPosition() {
        List<CyclePositionHistoryEntry> result = positionAdapter.findLatestPerStrategyByUser(userId);

        assertThat(result).extracting(CyclePositionHistoryEntry::id).containsExactly(live.positionIds().get(1)); // 가장 늦은 포지션
    }

    @Test
    void findPageByUser_returnsOnlyLiveStrategyCycle() {
        List<StrategyCycle> result = cycleAdapter.findPageByUser(
                new StrategyCyclePageQuery(userId, null, null, null, null, null, null, 50));

        assertThat(result).extracting(StrategyCycle::id).containsExactly(live.cycleId());
    }

    // ===== 전략 목록 =====

    @Test
    void findAllActive_returnsOnlyLiveStrategy() {
        List<Strategy> result = strategyAdapter.findAllActive(List.of(userId));

        assertThat(result).extracting(Strategy::id).containsExactly(live.strategyId());
    }

    @Test
    void findNotActiveWithReportableOrders_returnsOnlyLiveStrategy() {
        // 세 전략 모두 PAUSED로 — 삭제 여부만 결과를 가른다 (당일 접수번호 있는 주문은 각 전략에 있다)
        jdbc.update("UPDATE trading.strategy SET status = 'PAUSED' WHERE account_id = ?", accountId);
        em.clear();

        List<Strategy> result = strategyAdapter.findNotActiveWithReportableOrders(TRADE_DATE, List.of(userId));

        assertThat(result).extracting(Strategy::id).containsExactly(live.strategyId());
    }

    @Test
    void findSummariesByCycleIds_returnsOnlyLiveStrategy() {
        var result = strategyAdapter.findSummariesByCycleIds(
                Set.of(live.cycleId(), deleted1.cycleId(), deleted2.cycleId()));

        assertThat(result).containsOnlyKeys(live.cycleId());
    }

    // ===== 갱신 경로: 삭제된 전략의 사이클·포지션은 없는 것으로 본다 =====

    @Test
    void writes_onDeletedStrategyCycleOrPosition_failAsNotFound() {
        for (Chain d : List.of(deleted1, deleted2)) {
            assertThatThrownBy(() -> cycleAdapter.updateStartAmount(d.cycleId(), new BigDecimal("1.00")))
                    .isInstanceOf(IllegalStateException.class);
            assertThatThrownBy(() -> positionAdapter.updateBalance(d.positionIds().getFirst(),
                    new AccountBalance(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE)))
                    .isInstanceOf(NoSuchElementException.class);
        }
        // 살아 있는 전략은 그대로 갱신된다
        cycleAdapter.updateStartAmount(live.cycleId(), new BigDecimal("1.00"));
        positionAdapter.updateBalance(live.positionIds().getFirst(), new AccountBalance(BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE));
    }

    // ===== 자본 이벤트: 어댑터는 사이클 id만 보고, 가시성은 사이클 선택 단계가 정한다 =====

    @Test
    void capitalEvents_forCyclesSelectedByUser_areOnlyLiveStrategyEvents() {
        Set<UUID> cycleIds = Set.copyOf(cycleAdapter.findPageByUser(
                new StrategyCyclePageQuery(userId, null, null, null, null, null, null, 50))
                .stream().map(StrategyCycle::id).toList());

        List<CycleCapitalEvent> result = capitalEventAdapter.findByCycleIds(cycleIds);

        assertThat(result).extracting(CycleCapitalEvent::strategyCycleId).containsExactly(live.cycleId());
    }

    @Test
    void capitalEvents_findByCycleIds_hasNoDeletionFilterOfItsOwn() {
        // pin: 이 테이블은 삭제 컬럼이 없고 쿼리도 사이클 id만 본다 — 삭제된 전략의 사이클 id를 주면 이벤트가 그대로 나온다
        List<CycleCapitalEvent> result = capitalEventAdapter.findByCycleIds(
                Set.of(live.cycleId(), deleted1.cycleId(), deleted2.cycleId()));

        assertThat(result).extracting(CycleCapitalEvent::strategyCycleId)
                .containsExactlyInAnyOrder(live.cycleId(), deleted1.cycleId(), deleted2.cycleId());
    }

    // ===== 주문: 계좌 기준 조회는 삭제된 전략의 행도 포함한다 (현재 동작 고정) =====
    // 리팩토링 지침서는 이 조회들이 삭제된 전략 행을 가린다고 가정했지만 실제 쿼리는 계좌 삭제만 거른다.
    // PLACED SELL은 증권사에 남은 실주문이라 판매가능수량 합계에서 빠지면 안 된다 — 가리도록 바꾸려면 먼저 결정한다.

    @Test
    void pin_findFilledByUser_includesOrdersOfDeletedStrategies() {
        List<Order> result = orderAdapter.findFilledByUser(userId, TRADE_DATE, TRADE_DATE);

        assertThat(result).extracting(Order::strategyCycleId)
                .containsExactlyInAnyOrder(live.cycleId(), deleted1.cycleId(), deleted2.cycleId());
    }

    @Test
    void pin_findByUser_includesOrdersOfDeletedStrategies() {
        List<Order> result = orderAdapter.findByUser(userId, TRADE_DATE, TRADE_DATE);

        assertThat(result).hasSize(9); // 전략 3개 x 주문 3건
    }

    @Test
    void pin_sumPlannedBuyByAccountAndDate_includesDeletedStrategyPlannedBuys() {
        // PLANNED BUY 2주 x 10.00 = 20.00 이 전략마다 1건
        assertThat(orderAdapter.sumPlannedBuyByAccountAndDate(accountId, TRADE_DATE)).isEqualByComparingTo("60.00");
    }

    @Test
    void pin_sumPlannedOrPlacedSellQuantity_includesDeletedStrategyPlacedSell() {
        assertThat(orderAdapter.sumPlannedOrPlacedSellQuantityByAccountAndDateAndTicker(accountId, TRADE_DATE, StrategyTicker.TQQQ))
                .isEqualTo(3); // D1 전용 종목 — 삭제된 전략의 PLACED SELL 3주
    }
}
