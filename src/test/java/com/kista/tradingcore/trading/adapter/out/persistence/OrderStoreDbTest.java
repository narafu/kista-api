package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.trading.domain.model.StrategyOrderView;
import com.kista.tradingcore.trading.domain.model.AdminOrderFilter;
import com.kista.tradingcore.trading.domain.model.AdminOrderPageQuery;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.shared.platform.page.CursorPage;
import com.kista.tradingcore.trading.domain.model.OrderStateConflictException;
import com.kista.tradingcore.trading.domain.model.StrategyOrderFilter;
import com.kista.tradingcore.trading.domain.model.StrategyOrderPageQuery;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.support.DataJpaTestBase;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

// sumFilledBuyAmountByCycleId SQL 필터(direction/status/cycle) 실효성 검증 — 실 DB 왕복 테스트
@Import(OrderStore.class)
@Execution(ExecutionMode.SAME_THREAD)
class OrderStoreDbTest extends DataJpaTestBase {

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired OrderStore adapter;
    @Autowired EntityManager entityManager;

    private UUID userId;
    private UUID accountId;
    private UUID cycleId;    // 합산 대상 사이클
    private UUID otherCycleId; // 제외 대상 타 사이클

    @BeforeEach
    void setUp() {
        userId = UUID.randomUUID();
        accountId = UUID.randomUUID();
        UUID strategyId = UUID.randomUUID();
        UUID strategyVersionId = UUID.randomUUID();
        cycleId = UUID.randomUUID();
        otherCycleId = UUID.randomUUID();

        // FK 선행 행: user → account → strategy → strategy_version → strategy_cycle
        jdbcTemplate.update(
                "INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), now())",
                accountId, userId, "테스트계좌", "TOSS", "74420614", "01", "key", "secret");
        jdbcTemplate.update(
                "INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_auto_start, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, now(), now())",
                strategyId, accountId, "VR", "SOXL", "ACTIVE", false);
        jdbcTemplate.update(
                "INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, ?, now())",
                strategyVersionId, strategyId, 1);
        jdbcTemplate.update(
                "INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) VALUES (?, ?, ?, ?, 0, ?, now())",
                cycleId, strategyId, strategyVersionId, new BigDecimal("1000.00"), LocalDate.now());
        jdbcTemplate.update(
                "INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, end_date, created_at) VALUES (?, ?, ?, ?, 0, ?, ?, now())",
                otherCycleId, strategyId, strategyVersionId, new BigDecimal("2000.00"), LocalDate.now(), LocalDate.now()); // 종료된 사이클 — 전략당 열린 사이클은 하나(uq_strategy_cycle_open)
    }

    @Test
    void saveAll_persistsAndLoadsOrderLeg() {
        PlannedOrder order = PlannedOrder.of(LocalDate.now(), StrategyTicker.SOXL, OrderType.LOC,
                        OrderDirection.BUY, 1, new BigDecimal("22.00"))
                .withLeg("INFINITE_EARLY_AVG_BUY");

        adapter.saveAll(List.of(Order.fromPlanned(order, accountId, cycleId)));

        List<Order> result = adapter.findPlannedByCycleAndDate(cycleId, LocalDate.now());

        assertThat(result).singleElement()
                .satisfies(saved -> {
                    assertThat(saved.orderLeg()).isEqualTo("INFINITE_EARLY_AVG_BUY");
                    // PK는 JPA가 시간순 UUID v7로 생성한다
                    assertThat(saved.id().version()).isEqualTo(7);
                });
    }

    @Test
    void cancelPlanned_thenMarkPlaced_conflictsInsteadOfReviving() {
        // 행 잠금 조회(FOR UPDATE) 경로 — 사용자 취소 뒤 늦은 접수 기록이 CANCELLED를 PLACED로 되돌리지 않는다
        PlannedOrder order = PlannedOrder.of(LocalDate.now(), StrategyTicker.SOXL, OrderType.LOC,
                        OrderDirection.BUY, 1, new BigDecimal("22.00"))
                .withLeg("INFINITE_EARLY_AVG_BUY");
        adapter.saveAll(List.of(Order.fromPlanned(order, accountId, cycleId)));
        UUID orderId = adapter.findPlannedByCycleAndDate(cycleId, LocalDate.now()).getFirst().id();

        adapter.cancelPlanned(orderId);

        assertThatThrownBy(() -> adapter.markPlaced(orderId, "ORD-LATE"))
                .isInstanceOf(OrderStateConflictException.class);
        assertThat(adapter.findById(orderId)).get()
                .satisfies(o -> assertThat(o.status()).isEqualTo(OrderStatus.CANCELLED));
    }

    @Test
    void cancelPlanned_seesCommittedChangeEvenIfEntityAlreadyLoadedInSameTransaction() {
        // 재캡처럼 같은 트랜잭션에서 주문을 먼저 읽어 둔 뒤 다른 경로가 취소한 경우 — 영속성 컨텍스트 스냅샷(PLANNED)이 아니라 DB 상태로 판정
        insertOrder(cycleId, "BUY", "PLANNED", null, null);
        UUID orderId = adapter.findPlannedByCycleAndDate(cycleId, LocalDate.now()).getFirst().id(); // 엔티티가 컨텍스트에 올라감
        jdbcTemplate.update("UPDATE trading.orders SET status = 'CANCELLED' WHERE id = ?", orderId);

        assertThatThrownBy(() -> adapter.cancelPlanned(orderId))
                .isInstanceOf(OrderStateConflictException.class);
    }

    @Test
    void deletePlannedByCycleAndDate_deletesOnlyPlannedAndReturnsCount() {
        // 단일 DELETE문 — PLACED(접수 완료) 행은 남고 실제 삭제 건수를 돌려준다
        insertOrder(cycleId, "BUY", "PLANNED", null, null);
        insertOrder(cycleId, "SELL", "PLANNED", null, null);
        insertOrder(cycleId, "BUY", "PLACED", null, null);

        int deleted = adapter.deletePlannedByCycleAndDate(cycleId, LocalDate.now());

        assertThat(deleted).isEqualTo(2);
        assertThat(adapter.findPlannedByCycleAndDate(cycleId, LocalDate.now())).isEmpty();
        assertThat(adapter.findPlacedByCycleAndDate(cycleId, LocalDate.now())).hasSize(1);
    }

    @Test
    void findCancelledByCycleAndDate_returnsOnlyCancelled() {
        insertOrder(cycleId, "BUY", "CANCELLED", null, null);
        insertOrder(cycleId, "BUY", "PLACED", null, null);

        assertThat(adapter.findCancelledByCycleAndDate(cycleId, LocalDate.now())).hasSize(1);
    }

    @Test
    void findCurrentLedgerOrders_excludesEndedCycleExceptVr() {
        insertOrder(cycleId, "SELL", "CANCELLED", null, null);
        insertOrder(otherCycleId, "SELL", "CANCELLED", null, null); // 같은 날 끝난 사이클의 주문
        UUID strategyId = jdbcTemplate.queryForObject("SELECT strategy_id FROM trading.strategy_cycle WHERE id = ?", UUID.class, cycleId);

        // VR(기본 픽스처) — 롤오버가 보유를 이어 주므로 옛 사이클 주문의 체결도 장부에 들어가야 한다
        assertThat(adapter.findCurrentLedgerOrders(strategyId, LocalDate.now())).extracting(Order::strategyCycleId)
                .containsExactlyInAnyOrder(cycleId, otherCycleId);

        jdbcTemplate.update("UPDATE trading.strategy SET type = 'INFINITE' WHERE id = ?", strategyId);
        assertThat(adapter.findCurrentLedgerOrders(strategyId, LocalDate.now())).extracting(Order::strategyCycleId).containsExactly(cycleId);
        assertThat(adapter.findCurrentLedgerOrders(strategyId, LocalDate.now().minusDays(1))).isEmpty();
    }

    @Test
    void recordCancelledFill_neverShrinksOrRevertsRecordedFill() {
        UUID unknown = insertWithId("BUY", "CANCELLED");
        adapter.recordCancelledFill(unknown, new BigDecimal("3"), new BigDecimal("20.00"));
        adapter.recordCancelledFill(unknown, BigDecimal.ZERO, null); // 먼저 보낸 조회가 늦게 도착
        assertThat(adapter.findById(unknown).orElseThrow().filledQuantity()).isEqualByComparingTo("3");

        UUID reported = insertWithId("BUY", "FILLED"); // 마감 리포트가 체결로 확정
        adapter.recordCancelledFill(reported, BigDecimal.ZERO, null);
        assertThat(adapter.findById(reported).orElseThrow().status()).isEqualTo(OrderStatus.FILLED);
        assertThat(adapter.findById(reported).orElseThrow().filledQuantity()).isNull(); // 확정된 행은 그대로 둔다
    }

    // 주문 1건 직접 삽입 헬퍼
    private void insertOrder(UUID cId, String direction, String status,
                             Integer filledQuantity, BigDecimal filledPrice) {
        insertOrderForAccount(accountId, cId, direction, status, filledQuantity, filledPrice);
    }

    private void insertOrderForAccount(UUID accId, UUID cId, String direction, String status,
                             Integer filledQuantity, BigDecimal filledPrice) {
        insertOrderForAccount(accId, cId, LocalDate.now(), "SOXL", direction, status, filledQuantity, filledPrice);
    }

    private void insertOrderForAccount(UUID accId, UUID cId, LocalDate tradeDate, String ticker,
                                       String direction, String status, Integer filledQuantity, BigDecimal filledPrice) {
        jdbcTemplate.update(
                "INSERT INTO trading.orders (account_id, strategy_cycle_id, trade_date, ticker, order_type, timing, direction, order_leg, price, quantity, status, filled_quantity, filled_price, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), now())",
                accId, cId, tradeDate, ticker, "LOC", "AT_CLOSE",
                direction, Order.UNKNOWN_LEG, new BigDecimal("22.00"), 5, status, filledQuantity, filledPrice);
    }

    private void insertAccount(UUID accId, UUID ownerUserId, boolean deleted) {
        String accountNo = accId.toString().replace("-", "").substring(0, 8);
        jdbcTemplate.update(
                "INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key, created_at, updated_at, deleted_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), now(), ?)",
                accId, ownerUserId, "테스트계좌-" + accId, "TOSS", accountNo, "01", "key", "secret",
                deleted ? Timestamp.from(Instant.now()) : null);
    }

    @Test
    void sumFilledBuyAmountByCycleId_sumsFilledBuyIncludingCancelledPartialFill() {
        // 대상 사이클: FILLED BUY 2건 + PARTIALLY_FILLED BUY 1건 + FILLED SELL 1건 + PLANNED BUY 1건
        insertOrder(cycleId, "BUY",  "FILLED",           5, new BigDecimal("10.00")); // 50.00
        insertOrder(cycleId, "BUY",  "FILLED",           3, new BigDecimal("20.00")); // 60.00
        insertOrder(cycleId, "BUY",  "PARTIALLY_FILLED", 2, new BigDecimal("15.00")); // 30.00
        insertOrder(cycleId, "SELL", "FILLED",           4, new BigDecimal("25.00")); // 제외 (SELL)
        insertOrder(cycleId, "BUY",  "PLANNED",          null, null);                 // 제외 (미체결)
        insertOrder(cycleId, "BUY",  "CANCELLED",        1, new BigDecimal("10.00")); // 10.00 (취소 전 부분 체결)
        insertOrder(cycleId, "BUY",  "CANCELLED",        null, null);                 // 제외 (무체결 취소)

        // 타 사이클: FILLED BUY 1건 — cycle_id 필터로 제외
        insertOrder(otherCycleId, "BUY", "FILLED", 10, new BigDecimal("30.00")); // 제외 (다른 사이클)

        // 기대값: 50.00 + 60.00 + 30.00 + 10.00 = 150.00
        BigDecimal result = adapter.sumFilledBuyAmountByCycleId(cycleId);

        assertThat(result).isEqualByComparingTo(new BigDecimal("150.00"));
    }

    @Test
    void sumPlannedOrPlacedSellQuantityByAccountAndDateAndTicker_sumsOnlyMatchingReservations() {
        LocalDate databaseTradeDate = LocalDate.of(2026, 7, 14);
        LocalDate domainTradeDate = databaseTradeDate; // DB와 도메인이 같은 KST 일자
        UUID otherAccountId = UUID.randomUUID();
        insertAccount(otherAccountId, userId, false);

        // 대상 계좌·거래일·종목의 PLANNED/PLACED SELL 수량만 예약분으로 합산한다.
        insertOrderForAccount(accountId, cycleId, databaseTradeDate, "SOXL", "SELL", "PLANNED", null, null); // 5
        insertOrderForAccount(accountId, cycleId, databaseTradeDate, "SOXL", "SELL", "PLACED", null, null);  // 5

        // 각 필터를 실제 행으로 교차 검증한다.
        insertOrderForAccount(otherAccountId, cycleId, databaseTradeDate, "SOXL", "SELL", "PLANNED", null, null); // 다른 계좌
        insertOrderForAccount(accountId, cycleId, databaseTradeDate.plusDays(1), "SOXL", "SELL", "PLACED", null, null); // 다른 날짜
        insertOrderForAccount(accountId, cycleId, databaseTradeDate, "TQQQ", "SELL", "PLANNED", null, null); // 다른 종목
        insertOrderForAccount(accountId, cycleId, databaseTradeDate, "SOXL", "SELL", "FILLED", null, null); // 체결 완료
        insertOrderForAccount(accountId, cycleId, databaseTradeDate, "SOXL", "SELL", "CANCELLED", null, null); // 취소됨
        insertOrderForAccount(accountId, cycleId, databaseTradeDate, "SOXL", "BUY", "PLANNED", null, null); // 다른 방향

        int result = adapter.sumPlannedOrPlacedSellQuantityByAccountAndDateAndTicker(
                accountId, domainTradeDate, StrategyTicker.SOXL);

        assertThat(result).isEqualTo(10);
    }

    @Test
    void sumPlannedOrPlacedSellQuantityByAccountAndDateAndTicker_returnsZeroWhenNoReservationMatches() {
        // SQL COALESCE로 매칭 주문이 없어도 0을 반환한다
        int result = adapter.sumPlannedOrPlacedSellQuantityByAccountAndDateAndTicker(
                accountId, LocalDate.now().plusDays(1), StrategyTicker.TQQQ);

        assertThat(result).isZero();
    }

    @Test
    void findFilledByUser_aggregatesOwnedAccountsExcludingOtherUsersAndDeleted() {
        UUID secondAccountId = UUID.randomUUID();
        UUID otherUserId = UUID.randomUUID();
        UUID otherUserAccountId = UUID.randomUUID();
        UUID deletedAccountId = UUID.randomUUID();

        insertAccount(secondAccountId, userId, false);       // 동일 유저 2번째 계좌 — 포함
        insertAccount(otherUserAccountId, otherUserId, false); // 타 유저 계좌 — 제외
        insertAccount(deletedAccountId, userId, true);        // 소프트 삭제 계좌 — 제외

        insertOrderForAccount(accountId, cycleId, "BUY", "FILLED", 5, new BigDecimal("10.00"));           // 포함 (50.00)
        insertOrderForAccount(secondAccountId, cycleId, "SELL", "PARTIALLY_FILLED", 2, new BigDecimal("15.00")); // 포함 (30.00)
        insertOrderForAccount(accountId, cycleId, "BUY", "PLANNED", null, null);                          // 제외 (미체결)
        insertOrderForAccount(accountId, cycleId, "BUY", "CANCELLED", 1, new BigDecimal("10.00"));        // 포함 (취소 전 부분 체결)
        insertOrderForAccount(accountId, cycleId, "BUY", "CANCELLED", null, null);                        // 제외 (무체결 취소)
        insertOrderForAccount(otherUserAccountId, cycleId, "BUY", "FILLED", 10, new BigDecimal("30.00")); // 제외 (다른 유저)
        insertOrderForAccount(deletedAccountId, cycleId, "BUY", "FILLED", 1, new BigDecimal("5.00"));     // 제외 (삭제된 계좌)

        var result = adapter.findFilledByUser(userId, LocalDate.now().minusDays(1), LocalDate.now().plusDays(1));

        assertThat(result).hasSize(3);
        assertThat(result).extracting(o -> o.accountId()).containsExactlyInAnyOrder(accountId, accountId, secondAccountId);
    }

    @Test
    void findFilledByUser_excludesMockAccounts() {
        UUID mockAccountId = UUID.randomUUID();
        insertAccount(mockAccountId, userId, false);
        jdbcTemplate.update("UPDATE trading.accounts SET broker = 'MOCK' WHERE id = ?", mockAccountId);
        insertOrderForAccount(accountId, cycleId, "BUY", "FILLED", 5, new BigDecimal("10.00"));
        insertOrderForAccount(mockAccountId, cycleId, "BUY", "FILLED", 7, new BigDecimal("10.00")); // 모의 체결 — 실제 거래 합계에 넣지 않는다

        var result = adapter.findFilledByUser(userId, LocalDate.now(), LocalDate.now());

        assertThat(result).extracting(o -> o.accountId()).containsExactly(accountId);
    }

    // ── 접수 선점(SUBMITTING) — spec 2026-10-16 §3.1·§3.4 ──

    // 지정 상태 주문 1건을 id와 함께 삽입
    private UUID insertWithId(String direction, String status) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO trading.orders (id, account_id, strategy_cycle_id, trade_date, ticker, order_type, timing, direction, order_leg, price, quantity, status, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), now())",
                id, accountId, cycleId, LocalDate.now(), "SOXL", "LOC", "AT_CLOSE",
                direction, Order.UNKNOWN_LEG, new BigDecimal("22.00"), 5, status);
        return id;
    }

    private OrderStatus statusOf(UUID id) {
        return adapter.findById(id).orElseThrow().status();
    }

    @Test
    void markSubmitting_plannedToSubmitting() {
        UUID id = insertWithId("BUY", "PLANNED");

        adapter.markSubmitting(id);

        assertThat(statusOf(id)).isEqualTo(OrderStatus.SUBMITTING);
    }

    @Test
    void markSubmitting_nonPlanned_conflicts() {
        UUID placed = insertWithId("BUY", "PLACED");

        assertThatThrownBy(() -> adapter.markSubmitting(placed)).isInstanceOf(OrderStateConflictException.class);
        assertThatThrownBy(() -> adapter.markSubmitting(UUID.randomUUID())).isInstanceOf(OrderStateConflictException.class);
    }

    @Test
    void markPlaced_requiresSubmitting() {
        UUID planned = insertWithId("BUY", "PLANNED");
        assertThatThrownBy(() -> adapter.markPlaced(planned, "ORD-1")).isInstanceOf(OrderStateConflictException.class);

        UUID submitting = insertWithId("BUY", "SUBMITTING");
        adapter.markPlaced(submitting, "ORD-2");
        adapter.markPlaced(submitting, "ORD-2"); // 같은 접수번호 재기록은 멱등 성공

        assertThat(adapter.findById(submitting)).get().satisfies(o -> {
            assertThat(o.status()).isEqualTo(OrderStatus.PLACED);
            assertThat(o.externalOrderId()).isEqualTo("ORD-2");
        });
    }

    @Test
    void markCancelled_placed_becomesCancelled() {
        UUID placed = insertWithId("BUY", "PLACED");

        adapter.markCancelled(placed);

        assertThat(statusOf(placed)).isEqualTo(OrderStatus.CANCELLED);
    }

    @Test
    void markCancelled_filledOrPartiallyFilled_keepsStatus() {
        UUID filled = insertWithId("BUY", "FILLED");
        UUID partial = insertWithId("BUY", "PARTIALLY_FILLED");

        adapter.markCancelled(filled);
        adapter.markCancelled(partial);

        // 체결 기록을 늦게 도착한 취소 판정이 덮지 못한다
        assertThat(statusOf(filled)).isEqualTo(OrderStatus.FILLED);
        assertThat(statusOf(partial)).isEqualTo(OrderStatus.PARTIALLY_FILLED);
    }

    @Test
    void markFailed_requiresSubmitting() {
        UUID planned = insertWithId("BUY", "PLANNED");
        assertThatThrownBy(() -> adapter.markFailed(planned)).isInstanceOf(OrderStateConflictException.class);

        UUID submitting = insertWithId("BUY", "SUBMITTING");
        adapter.markFailed(submitting);

        assertThat(statusOf(submitting)).isEqualTo(OrderStatus.FAILED);
    }

    @Test
    void findSubmitting_returnsTimeOfSubmittingTransition() {
        UUID submitting = insertWithId("BUY", "PLANNED");
        insertWithId("BUY", "PLANNED");
        // 계획 시각은 선점보다 한참 앞선다 — 생성 시각을 선점 시각으로 돌려주면 잔류 판정이 접수 중인 주문을 바로 정리한다
        Timestamp plannedAt = Timestamp.from(Instant.now().minusSeconds(3600));
        jdbcTemplate.update("UPDATE trading.orders SET created_at = ?, updated_at = ? WHERE id = ?", plannedAt, plannedAt, submitting);

        Instant before = Instant.now().truncatedTo(ChronoUnit.MICROS); // DB 저장 정밀도
        adapter.markSubmitting(submitting);
        entityManager.flush();
        entityManager.clear(); // DB에 저장된 값으로 확인
        Instant after = Instant.now();

        assertThat(adapter.findSubmittingByCycleAndDate(cycleId, LocalDate.now())).singleElement().satisfies(s -> {
            assertThat(s.order().id()).isEqualTo(submitting);
            assertThat(s.submittedAt()).isBetween(before, after);
        });
    }

    @Test
    void findPlannedOrPlaced_includesSubmitting() {
        insertWithId("BUY", "PLANNED");
        insertWithId("BUY", "SUBMITTING");
        insertWithId("BUY", "PLACED");
        insertWithId("BUY", "FAILED");

        assertThat(adapter.findPlannedOrPlacedByCycleAndDate(cycleId, LocalDate.now())).hasSize(3);
        assertThat(adapter.findPlannedOrPlacedByCycleIdsAndDate(List.of(cycleId), LocalDate.now()).get(cycleId)).hasSize(3);
    }

    @Test
    void sumPlannedBuy_includesSubmitting() {
        insertWithId("BUY", "PLANNED");    // 110.00
        insertWithId("BUY", "SUBMITTING"); // 110.00 — 증권사가 이미 차감했을 수 있어도 보수적으로 포함
        insertWithId("BUY", "PLACED");     // 제외 — 증권사 주문가능금액에서 이미 차감됨

        assertThat(adapter.sumPlannedBuyByAccountAndDate(accountId, LocalDate.now()))
                .isEqualByComparingTo(new BigDecimal("220.00"));
    }

    @Test
    void sumSell_includesSubmitting() {
        insertWithId("SELL", "PLANNED");
        insertWithId("SELL", "SUBMITTING");
        insertWithId("SELL", "PLACED");
        insertWithId("SELL", "FAILED");

        assertThat(adapter.sumPlannedOrPlacedSellQuantityByAccountAndDateAndTicker(
                accountId, LocalDate.now(), StrategyTicker.SOXL)).isEqualTo(15);
    }

    @Test
    void deletePlanned_keepsSubmitting() {
        insertWithId("BUY", "PLANNED");
        UUID submitting = insertWithId("BUY", "SUBMITTING");

        assertThat(adapter.deletePlannedByCycleAndDate(cycleId, LocalDate.now())).isEqualTo(1);
        assertThat(statusOf(submitting)).isEqualTo(OrderStatus.SUBMITTING);
    }

    @Test
    void save_returnsId() {
        PlannedOrder planned = PlannedOrder.of(LocalDate.now(), StrategyTicker.SOXL, OrderType.LIMIT,
                OrderDirection.BUY, 1, new BigDecimal("22.00"));

        Order saved = adapter.save(Order.fromPlanned(planned, accountId, cycleId));

        assertThat(saved.id()).isNotNull();
        assertThat(saved.status()).isEqualTo(OrderStatus.PLANNED);
    }

    @Test
    void quantityRoundTripsAsPlainInteger() {
        PlannedOrder planned = PlannedOrder.of(LocalDate.now(), StrategyTicker.SOXL, OrderType.LOC,
                OrderDirection.BUY, 10, new BigDecimal("22.00"));
        adapter.saveAll(List.of(Order.fromPlanned(planned, accountId, cycleId)));

        Order saved = adapter.findPlannedByCycleAndDate(cycleId, LocalDate.now()).getFirst();

        // DB는 numeric(20,8) — 읽은 뒤에도 scale 0 정수여야 한다
        assertThat(saved.quantity()).isEqualTo(BigDecimal.TEN);
        assertThat(jdbcTemplate.queryForObject("""
                SELECT numeric_precision || ',' || numeric_scale FROM information_schema.columns
                WHERE table_schema = 'trading' AND table_name = 'orders' AND column_name = 'quantity'
                """, String.class)).isEqualTo("20,8");
    }

    @Test
    void fractionalCryptoQuantityIsStored() {
        Order fractional = anOrder()
                .id(null)
                .accountId(accountId)
                .strategyCycleId(cycleId)
                .tradeDate(LocalDate.now())
                .orderType(OrderType.LIMIT)
                .quantity(new BigDecimal("0.00012345"))
                .price(new BigDecimal("22.00"))
                .build();
        adapter.saveAll(List.of(fractional));

        assertThat(adapter.findPlannedByCycleAndDate(cycleId, LocalDate.now()).getFirst().quantity())
                .isEqualByComparingTo("0.00012345");
    }

    @Test
    void sellReservationSumReadsNumericColumn() {
        PlannedOrder sell = PlannedOrder.of(LocalDate.now(), StrategyTicker.SOXL, OrderType.LOC,
                OrderDirection.SELL, 7, new BigDecimal("22.00"));
        adapter.saveAll(List.of(Order.fromPlanned(sell, accountId, cycleId)));

        // SUM(numeric)은 BigDecimal — Long 수신이면 런타임 변환 실패
        assertThat(adapter.sumPlannedOrPlacedSellQuantityByAccountAndDateAndTicker(accountId, LocalDate.now(), StrategyTicker.SOXL))
                .isEqualTo(7);
    }

    // 지정 id·거래일·방향·유형·상태로 주문 1건 삽입
    private UUID insertOrderRow(UUID cId, LocalDate tradeDate, String orderType, String direction, String status) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO trading.orders (id, account_id, strategy_cycle_id, trade_date, ticker, order_type, timing, direction, order_leg, price, quantity, status, created_at, updated_at) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, now(), now())",
                id, accountId, cId, tradeDate, "SOXL", orderType, "AT_CLOSE",
                direction, Order.UNKNOWN_LEG, new BigDecimal("22.00"), 5, status);
        return id;
    }

    private UUID strategyIdOf(UUID cId) {
        return jdbcTemplate.queryForObject("SELECT strategy_id FROM trading.strategy_cycle WHERE id = ?", UUID.class, cId);
    }

    // keyset 페이지를 끝까지 따라가며 id를 모은다
    private List<UUID> pageAllOrders(StrategyOrderFilter filter, int size) {
        List<UUID> ids = new java.util.ArrayList<>();
        String cursor = null;
        CursorPage<StrategyOrderView> page;
        do {
            page = CursorPage.of(adapter.findPageByStrategy(
                    StrategyOrderPageQuery.of(strategyIdOf(cycleId), filter, cursor, size + 1)), size, StrategyOrderPageQuery::cursorOf);
            page.items().forEach(o -> ids.add(o.id()));
            cursor = page.nextCursor();
        } while (page.hasMore());
        return ids;
    }

    private static final StrategyOrderFilter NO_FILTER = new StrategyOrderFilter(null, null, null, null, null, false);

    @Test
    void findPageByStrategy_keyset은_같은_거래일이어도_중복_누락_없이_돈다() {
        LocalDate day = LocalDate.of(2026, 11, 20);
        List<UUID> expected = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) expected.add(insertOrderRow(cycleId, day, "LOC", "BUY", "FILLED")); // 같은 날
        expected.add(insertOrderRow(cycleId, day.minusDays(1), "LOC", "SELL", "FILLED"));
        expected.add(insertOrderRow(otherCycleId, day.plusDays(1), "LOC", "BUY", "FILLED")); // 같은 전략의 종료 사이클도 포함
        // trade_date DESC 다음 id DESC — UUID는 문자열(바이트 순)로 비교해 Postgres 순서와 맞춘다
        java.util.Map<UUID, LocalDate> dates = new java.util.HashMap<>();
        jdbcTemplate.query("SELECT id, trade_date FROM trading.orders", rs -> {
            dates.put(rs.getObject("id", UUID.class), rs.getObject("trade_date", LocalDate.class));
        });
        expected.sort(java.util.Comparator.comparing((UUID id) -> dates.get(id)).reversed()
                .thenComparing(java.util.Comparator.comparing(UUID::toString).reversed()));

        for (int size : new int[]{1, 2, 3, 20}) {
            assertThat(pageAllOrders(NO_FILTER, size)).as("size=%d", size).containsExactlyElementsOf(expected);
        }
    }

    @Test
    void findPageByStrategy_필터와_기간_경계() {
        LocalDate day = LocalDate.of(2026, 11, 20);
        UUID buyLocFilled = insertOrderRow(cycleId, day, "LOC", "BUY", "FILLED");
        UUID sellLocFilled = insertOrderRow(cycleId, day, "LOC", "SELL", "FILLED");
        UUID buyMocPlaced = insertOrderRow(cycleId, day, "MOC", "BUY", "PLACED");
        UUID early = insertOrderRow(cycleId, day.minusDays(5), "LOC", "BUY", "FILLED");
        UUID late = insertOrderRow(cycleId, day.plusDays(5), "LOC", "BUY", "FILLED");

        assertThat(pageAllOrders(new StrategyOrderFilter(null, null, OrderDirection.SELL, null, null, false), 1))
                .containsExactly(sellLocFilled);
        assertThat(pageAllOrders(new StrategyOrderFilter(null, null, null, OrderType.MOC, null, false), 1))
                .containsExactly(buyMocPlaced);
        assertThat(pageAllOrders(new StrategyOrderFilter(null, null, null, null, OrderStatus.PLACED, false), 1))
                .containsExactly(buyMocPlaced);
        assertThat(pageAllOrders(new StrategyOrderFilter(null, null, OrderDirection.BUY, OrderType.LOC, OrderStatus.FILLED, false), 1))
                .containsExactlyInAnyOrder(buyLocFilled, early, late);
        // from·to 모두 포함 경계
        assertThat(pageAllOrders(new StrategyOrderFilter(day.minusDays(5), day, null, null, null, false), 2))
                .containsExactlyInAnyOrder(buyLocFilled, sellLocFilled, buyMocPlaced, early);
        assertThat(pageAllOrders(new StrategyOrderFilter(day, null, null, null, null, false), 2))
                .containsExactlyInAnyOrder(buyLocFilled, sellLocFilled, buyMocPlaced, late);
    }

    // 응답으로 그대로 나가는 값 — 수량은 DB scale 8의 뒤 0을 떼고, 미체결은 null로 둔다
    @Test
    void findPageByStrategy_수량은_정규화하고_미체결은_null이다() {
        insertOrder(cycleId, "BUY", "FILLED", 3, new BigDecimal("21.50"));
        insertOrder(cycleId, "SELL", "PLACED", null, null);

        List<StrategyOrderView> orders = adapter.findPageByStrategy(
                StrategyOrderPageQuery.of(strategyIdOf(cycleId), NO_FILTER, null, 10));

        assertThat(orders).hasSize(2).allSatisfy(o -> assertThat(o.quantity()).isEqualTo(new BigDecimal("5")));
        assertThat(orders).filteredOn(o -> o.filledQuantity() != null).singleElement().satisfies(o -> {
            assertThat(o.filledQuantity()).isEqualTo(new BigDecimal("3"));
            assertThat(o.filledPrice()).isEqualByComparingTo("21.50");
        });
        assertThat(orders).filteredOn(o -> o.filledQuantity() == null).singleElement()
                .satisfies(o -> assertThat(o.filledPrice()).isNull());
    }

    @Test
    void findPageByStrategy_hasFill은_체결_수량이_있는_주문만_준다() {
        LocalDate day = LocalDate.of(2026, 11, 20);
        UUID filled = insertFilledRow(day, "FILLED", "5");
        UUID partial = insertFilledRow(day, "PARTIALLY_FILLED", "2");
        UUID cancelledAfterFill = insertFilledRow(day, "CANCELLED", "0.5"); // 체결 뒤 취소, 소수 수량
        UUID cancelledNoFill = insertFilledRow(day, "CANCELLED", "0");
        UUID unknown = insertFilledRow(day, "PLACED", null);

        assertThat(pageAllOrders(new StrategyOrderFilter(null, null, null, null, null, true), 1)) // 커서를 넘겨도 조건이 유지된다
                .containsExactlyInAnyOrder(filled, partial, cancelledAfterFill);
        assertThat(pageAllOrders(new StrategyOrderFilter(null, null, null, null, OrderStatus.CANCELLED, true), 1))
                .containsExactly(cancelledAfterFill);
        assertThat(pageAllOrders(NO_FILTER, 2))
                .containsExactlyInAnyOrder(filled, partial, cancelledAfterFill, cancelledNoFill, unknown);
    }

    private UUID insertFilledRow(LocalDate day, String status, String filledQuantity) {
        UUID id = insertOrderRow(cycleId, day, "LOC", "BUY", status);
        jdbcTemplate.update("UPDATE trading.orders SET filled_quantity = ?::numeric WHERE id = ?", filledQuantity, id);
        return id;
    }

    @Test
    void findPageByStrategy_다른_전략은_제외() {
        LocalDate day = LocalDate.of(2026, 11, 20);
        UUID mine = insertOrderRow(cycleId, day, "LOC", "BUY", "FILLED");
        // 다른 전략의 주문
        UUID otherStrategy = UUID.randomUUID();
        UUID otherVersion = UUID.randomUUID();
        UUID foreignCycle = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_auto_start, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, now(), now())",
                otherStrategy, accountId, "INFINITE", "TQQQ", "ACTIVE", false);
        jdbcTemplate.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, ?, now())", otherVersion, otherStrategy, 1);
        jdbcTemplate.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) VALUES (?, ?, ?, ?, 0, ?, now())",
                foreignCycle, otherStrategy, otherVersion, new BigDecimal("1000.00"), LocalDate.now());
        insertOrderRow(foreignCycle, day, "LOC", "BUY", "FILLED");

        assertThat(pageAllOrders(NO_FILTER, 1)).containsExactly(mine);
    }

    // 관리자 주문 목록 — 필터·keyset 검증 (기간 생략 = 전체)
    @Test
    void findPageForAdmin_필터와_keyset_두번째_페이지() {
        LocalDate d = LocalDate.of(2026, 5, 10);
        insertOrderForAccount(accountId, cycleId, d, "SOXL", "BUY", "PLACED", null, null);
        insertOrderForAccount(accountId, cycleId, d, "SOXL", "SELL", "PLACED", null, null);   // 같은 날 — id tie-breaker
        insertOrderForAccount(accountId, cycleId, d.minusDays(1), "SOXL", "BUY", "PLACED", null, null);
        UUID otherAccount = UUID.randomUUID();
        insertAccount(otherAccount, UUID.randomUUID(), false);
        insertOrderForAccount(otherAccount, cycleId, d, "SOXL", "BUY", "PLACED", null, null);  // 다른 계좌 — accountId 필터로 제외

        var first = adapter.findPageForAdmin(new AdminOrderPageQuery(new AdminOrderFilter(null, null, null, accountId, null, null, null), null, null, 2));
        Order last = first.getLast();
        var second = adapter.findPageForAdmin(new AdminOrderPageQuery(new AdminOrderFilter(null, null, null, accountId, null, null, null), last.tradeDate(), last.id(), 2));

        assertThat(first).hasSize(2).allMatch(o -> o.tradeDate().equals(d));
        assertThat(first.get(0).id().toString().compareTo(first.get(1).id().toString())).isPositive(); // 같은 날은 id 내림차순
        assertThat(second).hasSize(1);
        assertThat(second.getFirst().tradeDate()).isEqualTo(d.minusDays(1));
    }

    @Test
    void findPageForAdmin_userId_strategyId_기간_필터() {
        LocalDate d = LocalDate.of(2026, 5, 10);
        insertOrderForAccount(accountId, cycleId, d, "SOXL", "BUY", "PLACED", null, null);
        insertOrderForAccount(accountId, cycleId, d.plusDays(5), "SOXL", "BUY", "PLACED", null, null); // 기간 밖
        UUID strategyId = jdbcTemplate.queryForObject("SELECT strategy_id FROM trading.strategy_cycle WHERE id = ?", UUID.class, cycleId);
        UUID otherUserAccount = UUID.randomUUID();
        insertAccount(otherUserAccount, UUID.randomUUID(), false);
        insertOrderForAccount(otherUserAccount, otherCycleId, d, "SOXL", "BUY", "PLACED", null, null); // 다른 소유자 (같은 전략 사이클이어도 userId로 제외)

        var byUser = adapter.findPageForAdmin(new AdminOrderPageQuery(new AdminOrderFilter(d, d.plusDays(1), userId, null, null, null, null), null, null, null));
        var byStrategy = adapter.findPageForAdmin(new AdminOrderPageQuery(new AdminOrderFilter(d, d, null, null, strategyId, null, null), null, null, null));
        var byRandomStrategy = adapter.findPageForAdmin(new AdminOrderPageQuery(new AdminOrderFilter(null, null, null, null, UUID.randomUUID(), null, null), null, null, null));

        assertThat(byUser).hasSize(1);
        assertThat(byStrategy).hasSize(2); // 같은 전략의 두 사이클 주문 모두
        assertThat(byRandomStrategy).isEmpty();
    }

    @Test
    void findPageForAdmin_방향_상태_필터() {
        LocalDate d = LocalDate.of(2026, 5, 10);
        insertOrderForAccount(accountId, cycleId, d, "SOXL", "BUY", "FILLED", null, null);
        insertOrderForAccount(accountId, cycleId, d, "SOXL", "SELL", "FILLED", null, null);
        insertOrderForAccount(accountId, cycleId, d, "SOXL", "SELL", "CANCELLED", null, null);

        var sells = adapter.findPageForAdmin(new AdminOrderPageQuery(new AdminOrderFilter(null, null, null, accountId, null, OrderDirection.SELL, null), null, null, null));
        var filled = adapter.findPageForAdmin(new AdminOrderPageQuery(new AdminOrderFilter(null, null, null, accountId, null, null, OrderStatus.FILLED), null, null, null));
        var filledSells = adapter.findPageForAdmin(new AdminOrderPageQuery(new AdminOrderFilter(null, null, null, accountId, null, OrderDirection.SELL, OrderStatus.FILLED), null, null, null));

        assertThat(sells).hasSize(2).allMatch(o -> o.direction() == OrderDirection.SELL);
        assertThat(filled).hasSize(2).allMatch(o -> o.status() == OrderStatus.FILLED);
        assertThat(filledSells).hasSize(1);
    }

    @Test
    void failUnsubmittedBefore_failsOnlyPastPlanned() {
        LocalDate today = LocalDate.now();
        UUID pastPlanned = insertOrderRow(cycleId, today.minusDays(1), "LOC", "BUY", "PLANNED");
        UUID pastSubmitting = insertOrderRow(cycleId, today.minusDays(1), "LOC", "SELL", "SUBMITTING");
        UUID pastPlaced = insertOrderRow(otherCycleId, today.minusDays(1), "LOC", "BUY", "PLACED");
        UUID todayPlanned = insertOrderRow(cycleId, today, "LOC", "BUY", "PLANNED");

        int changed = adapter.failUnsubmittedBefore(today);

        assertThat(changed).isGreaterThanOrEqualTo(1); // 공용 테스트 DB에 남은 행이 있을 수 있다
        assertThat(statusOf(pastPlanned)).isEqualTo(OrderStatus.FAILED);
        assertThat(statusOf(pastSubmitting)).isEqualTo(OrderStatus.SUBMITTING);
        assertThat(statusOf(pastPlaced)).isEqualTo(OrderStatus.PLACED);
        assertThat(statusOf(todayPlanned)).isEqualTo(OrderStatus.PLANNED);
    }

    @Test
    void findDistinctAccountIdsByTradeDateBetween_countsOnlyOrdersTheBrokerAccepted() {
        LocalDate day = LocalDate.of(2026, 8, 3);
        // 증권사에 접수되지 않은 주문만 있으면 활동으로 세지 않는다
        insertOrder(day, "PLANNED", null);
        insertOrder(day, "SUBMITTING", null);
        insertOrder(day, "FAILED", null);
        insertOrder(day, "CANCELLED", null); // 접수 전 취소
        assertThat(adapter.findDistinctAccountIdsByTradeDateBetween(day, day)).doesNotContain(accountId);

        // 접수·체결된 주문은 하나만 있어도 활동이다 — 접수 뒤 미체결로 취소된 주문도 포함
        List.of("PLACED", "PARTIALLY_FILLED", "FILLED", "CANCELLED").forEach(status -> {
            insertOrder(day, status, "ext-1");
            assertThat(adapter.findDistinctAccountIdsByTradeDateBetween(day, day)).as(status).contains(accountId);
            assertThat(adapter.findDistinctAccountIdsByTradeDateBetween(day.plusDays(1), day.plusDays(1))).as(status).doesNotContain(accountId);
            jdbcTemplate.update("DELETE FROM trading.orders WHERE external_order_id = 'ext-1' AND account_id = ?", accountId);
        });
    }

    private void insertOrder(LocalDate tradeDate, String status, String externalOrderId) {
        jdbcTemplate.update("INSERT INTO trading.orders (id, account_id, strategy_cycle_id, trade_date, ticker, order_type, direction, price, quantity, status, external_order_id) "
                        + "VALUES (?, ?, ?, ?, 'SOXL', 'LOC', 'BUY', 10, 1, ?, ?)",
                UUID.randomUUID(), accountId, cycleId, tradeDate, status, externalOrderId);
    }
}
