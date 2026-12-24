package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.support.TradingFixtures;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.page.CursorPage;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCyclePageQuery;
import com.kista.shared.support.DataJpaTestBase;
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
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// findByStrategyIds — 통계용 여러 전략 사이클 배치 조회 검증 (raw JDBC로 created_at 직접 통제)
@Import({StrategyCycleStore.class})
@Execution(ExecutionMode.SAME_THREAD) // @DataJpaTest + parallel execution — 트랜잭션 경합 방지
class StrategyCycleStoreTest extends DataJpaTestBase {

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired StrategyCycleStore strategyCycleStore;

    private UUID accountId;

    @BeforeEach
    void setUp() {
        UUID userId = UUID.randomUUID();
        accountId = UUID.randomUUID();

        jdbcTemplate.update(
                "INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), now())",
                accountId, userId, "테스트계좌", "TOSS", "74420614", "01", "key", "secret");
    }

    // 계좌당 활성 종목 유니크 인덱스 때문에 전략마다 다른 종목을 쓴다
    private final TradingFixtures.TickerSequence tickers = new TradingFixtures.TickerSequence();

    // strategy → strategy_version 체인 삽입, strategyId 반환 (버전은 1개만 필요)
    private UUID insertStrategy() {
        UUID strategyId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_auto_start, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, now(), now())",
                strategyId, accountId, "INFINITE", tickers.next().name(), "ACTIVE", false);
        jdbcTemplate.update(
                "INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, ?, now())",
                versionId, strategyId, 1);
        return strategyId;
    }

    private void insertCycle(UUID cycleId, UUID strategyId, Instant createdAt) {
        insertCycle(cycleId, strategyId, createdAt, false);
    }

    // 전략당 열린 사이클은 하나(uq_strategy_cycle_open) — 같은 전략의 옛 사이클은 종료로 넣는다
    private void insertEndedCycle(UUID cycleId, UUID strategyId, Instant createdAt) {
        insertCycle(cycleId, strategyId, createdAt, true);
    }

    private void insertCycle(UUID cycleId, UUID strategyId, Instant createdAt, boolean ended) {
        jdbcTemplate.update(
                "INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, end_date, created_at) "
                        + "VALUES (?, ?, (SELECT id FROM trading.strategy_version WHERE strategy_id = ?), ?, 0, ?, ?, ?)",
                cycleId, strategyId, strategyId, new BigDecimal("1000.00"), LocalDate.now(), ended ? LocalDate.now() : null,
                Timestamp.from(createdAt));
    }

    @Test
    void findByStrategyIds_returnsCyclesAcrossStrategiesOrderedByCreatedAt() {
        Instant base = Instant.now().truncatedTo(ChronoUnit.MILLIS).minus(1, ChronoUnit.HOURS);
        UUID strategyA = insertStrategy();
        UUID strategyB = insertStrategy();
        UUID otherStrategy = insertStrategy(); // 조회 대상에 포함되지 않는 전략

        UUID cycleA1 = UUID.randomUUID();
        UUID cycleA2 = UUID.randomUUID();
        UUID cycleB1 = UUID.randomUUID();
        UUID otherCycle = UUID.randomUUID();

        // 등록 순서를 뒤섞어 createdAt ASC 정렬이 insert 순서가 아님을 검증
        insertCycle(cycleA2, strategyA, base.plus(2, ChronoUnit.HOURS));
        insertEndedCycle(cycleA1, strategyA, base);
        insertCycle(cycleB1, strategyB, base.plus(1, ChronoUnit.HOURS));
        insertCycle(otherCycle, otherStrategy, base); // 조회 대상 전략 아님 — 제외

        List<StrategyCycle> result = strategyCycleStore.findByStrategyIds(List.of(strategyA, strategyB));

        assertThat(result).extracting(StrategyCycle::id)
                .containsExactly(cycleA1, cycleB1, cycleA2);
    }

    @Test
    void save_roundTripsOpenAmountSeparatelyFromStartAmount_andResetSetsBoth() {
        UUID strategyId = insertStrategy();
        UUID versionId = jdbcTemplate.queryForObject(
                "SELECT id FROM trading.strategy_version WHERE strategy_id = ?", UUID.class, strategyId);

        // 시작 금액(FIDA 환산)과 개장 평가가 다른 사이클
        StrategyCycle saved = strategyCycleStore.save(StrategyCycle.start(strategyId, versionId,
                new BigDecimal("2100.07"), new BigDecimal("2200.00"), LocalDate.now()));
        StrategyCycle loaded = strategyCycleStore.findLatestByStrategyId(strategyId).orElseThrow();
        assertThat(loaded.id()).isEqualTo(saved.id());
        assertThat(loaded.startAmount()).isEqualByComparingTo("2100.07");
        assertThat(loaded.openAmount()).isEqualByComparingTo("2200.00");

        // 투자금 증감은 start_amount만 바꾼다
        strategyCycleStore.updateStartAmount(saved.id(), new BigDecimal("2300.07"));
        StrategyCycle injected = strategyCycleStore.findLatestByStrategyId(strategyId).orElseThrow();
        assertThat(injected.startAmount()).isEqualByComparingTo("2300.07");
        assertThat(injected.openAmount()).isEqualByComparingTo("2200.00");
    }

    @Test
    void findByStrategyIds_emptyCollection_returnsEmptyList() {
        assertThat(strategyCycleStore.findByStrategyIds(List.of())).isEmpty();
    }

    @Test
    void findLatestByStrategyIds_returnsOneLatestCyclePerStrategy() {
        Instant base = Instant.now().truncatedTo(ChronoUnit.MILLIS).minus(1, ChronoUnit.HOURS);
        UUID strategyA = insertStrategy();
        UUID strategyB = insertStrategy();
        UUID otherStrategy = insertStrategy(); // 조회 대상에 포함되지 않는 전략

        UUID cycleA1 = UUID.randomUUID();
        UUID cycleA2 = UUID.randomUUID(); // strategyA의 최신 사이클
        UUID cycleB1 = UUID.randomUUID();
        UUID otherCycle = UUID.randomUUID();

        insertEndedCycle(cycleA1, strategyA, base);
        insertCycle(cycleA2, strategyA, base.plus(2, ChronoUnit.HOURS));
        insertCycle(cycleB1, strategyB, base.plus(1, ChronoUnit.HOURS));
        insertCycle(otherCycle, otherStrategy, base);

        Map<UUID, StrategyCycle> result = strategyCycleStore.findLatestByStrategyIds(List.of(strategyA, strategyB));

        assertThat(result).hasSize(2);
        assertThat(result.get(strategyA).id()).isEqualTo(cycleA2);
        assertThat(result.get(strategyB).id()).isEqualTo(cycleB1);
        assertThat(result).doesNotContainKey(otherStrategy);
    }

    @Test
    void findFirstByStrategyIds_returnsOneFirstCyclePerStrategy() {
        Instant base = Instant.now().truncatedTo(ChronoUnit.MILLIS).minus(1, ChronoUnit.HOURS);
        UUID strategyA = insertStrategy();
        UUID strategyB = insertStrategy();
        UUID otherStrategy = insertStrategy(); // 조회 대상에 포함되지 않는 전략

        UUID cycleA1 = UUID.randomUUID(); // strategyA의 최초 사이클
        UUID cycleA2 = UUID.randomUUID();
        UUID cycleB1 = UUID.randomUUID();
        UUID otherCycle = UUID.randomUUID();

        insertEndedCycle(cycleA1, strategyA, base);
        insertCycle(cycleA2, strategyA, base.plus(2, ChronoUnit.HOURS));
        insertCycle(cycleB1, strategyB, base.plus(1, ChronoUnit.HOURS));
        insertCycle(otherCycle, otherStrategy, base);

        Map<UUID, StrategyCycle> result = strategyCycleStore.findFirstByStrategyIds(List.of(strategyA, strategyB));

        assertThat(result).hasSize(2);
        assertThat(result.get(strategyA).id()).isEqualTo(cycleA1);
        assertThat(result.get(strategyB).id()).isEqualTo(cycleB1);
        assertThat(result).doesNotContainKey(otherStrategy);
        assertThat(strategyCycleStore.findFirstByStrategyIds(List.of())).isEmpty();
    }

    @Test
    void findLatestByStrategyIds_emptyCollection_returnsEmptyMap() {
        assertThat(strategyCycleStore.findLatestByStrategyIds(List.of())).isEmpty();
    }

    @Test
    void updateStrategyVersion_replacesVersionOfCycle() {
        UUID strategyId = insertStrategy();
        UUID cycleId = UUID.randomUUID();
        insertCycle(cycleId, strategyId, Instant.now().truncatedTo(ChronoUnit.MILLIS));
        UUID newVersionId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, ?, now())",
                newVersionId, strategyId, 2);

        strategyCycleStore.updateStrategyVersion(cycleId, newVersionId);

        assertThat(strategyCycleStore.findByStrategyIds(List.of(strategyId)))
                .singleElement().extracting(StrategyCycle::strategyVersionId).isEqualTo(newVersionId);
    }

    // ── findPageByUser keyset ────────────────────────────────────────────────

    private UUID insertAccount(UUID userId, boolean deleted) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key, created_at, updated_at, deleted_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), now(), ?)",
                id, userId, "계좌", "TOSS", UUID.randomUUID().toString().substring(0, 8), "01", "key", "secret", deleted ? Timestamp.from(Instant.now()) : null);
        return id;
    }

    // 지정 계좌에 전략·버전을 만든다 — 종목은 계좌마다 다르게 순환
    private UUID insertStrategyOn(UUID account, String type, String ticker, boolean deleted) {
        UUID strategyId = UUID.randomUUID();
        jdbcTemplate.update(
                "INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_auto_start, created_at, updated_at, deleted_at) VALUES (?, ?, ?, ?, ?, ?, now(), now(), ?)",
                strategyId, account, type, ticker, "ACTIVE", false, deleted ? Timestamp.from(Instant.now()) : null);
        jdbcTemplate.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, 1, now())",
                UUID.randomUUID(), strategyId);
        return strategyId;
    }

    // 커서를 따라 size씩 끝까지 읽은 사이클 id — 각 페이지가 size 이하임도 확인
    private List<UUID> pageThrough(UUID userId, StrategyType type, UUID account, StrategyTicker ticker, Boolean closed, int size) {
        List<UUID> result = new java.util.ArrayList<>();
        String cursor = null;
        for (int guard = 0; guard < 100; guard++) {
            var fetched = strategyCycleStore.findPageByUser(StrategyCyclePageQuery.of(userId, type, account, ticker, closed, cursor, size + 1));
            var page = CursorPage.of(fetched, size, StrategyCyclePageQuery::cursorOf);
            assertThat(page.items()).hasSizeLessThanOrEqualTo(size);
            page.items().forEach(c -> result.add(c.id()));
            if (!page.hasMore()) return result;
            cursor = page.nextCursor();
        }
        throw new AssertionError("페이지가 끝나지 않는다");
    }

    @Test
    void findPageByUser_pagesEqualCreatedAtRowsByIdDescWithoutDuplicateOrMiss() {
        UUID userId = UUID.randomUUID();
        UUID acc = insertAccount(userId, false);
        Instant same = Instant.parse("2026-03-01T00:00:00Z");
        List<UUID> expected = new java.util.ArrayList<>();
        // 같은 created_at 5건(서로 다른 전략: 열린 사이클 유니크 때문) + 더 오래된 1건
        for (TradingFixtures.TickerSequence seq = new TradingFixtures.TickerSequence(); expected.size() < 5; ) {
            UUID strategy = insertStrategyOn(acc, "INFINITE", seq.next().name(), false);
            UUID cycle = UUID.randomUUID();
            insertCycle(cycle, strategy, same);
            expected.add(cycle);
        }
        UUID older = UUID.randomUUID();
        insertCycle(older, insertStrategyOn(insertAccount(userId, false), "VR", "TQQQ", false), same.minusSeconds(60));
        expected.sort(java.util.Comparator.comparing(UUID::toString).reversed()); // 동률은 id DESC (PG uuid는 바이트 순이라 문자열 순과 같다)
        expected.add(older);

        for (int size : List.of(1, 2, 3)) {
            assertThat(pageThrough(userId, null, null, null, null, size)).containsExactlyElementsOf(expected);
        }
    }

    @Test
    void findPageByUser_appliesFiltersAndExcludesDeletedAndOtherUsers() {
        UUID userId = UUID.randomUUID();
        UUID acc = insertAccount(userId, false);
        UUID acc2 = insertAccount(userId, false);
        UUID deletedAcc = insertAccount(userId, true);
        UUID other = insertAccount(UUID.randomUUID(), false);
        Instant t = Instant.parse("2026-03-01T00:00:00Z");

        UUID infSoxl = insertStrategyOn(acc, "INFINITE", "SOXL", false);
        UUID vrTqqq = insertStrategyOn(acc2, "VR", "TQQQ", false);
        UUID delStrategy = insertStrategyOn(acc, "INFINITE", "TQQQ", true);
        UUID inDeletedAcc = insertStrategyOn(deletedAcc, "INFINITE", "SOXL", false);
        UUID otherUser = insertStrategyOn(other, "INFINITE", "SOXL", false);
        UUID closedOld = UUID.randomUUID(), openNew = UUID.randomUUID(), vr = UUID.randomUUID();
        insertEndedCycle(closedOld, infSoxl, t.minusSeconds(10));
        insertCycle(openNew, infSoxl, t);
        insertCycle(vr, vrTqqq, t.plusSeconds(5));
        insertCycle(UUID.randomUUID(), delStrategy, t);
        insertCycle(UUID.randomUUID(), inDeletedAcc, t);
        insertCycle(UUID.randomUUID(), otherUser, t);

        // 전체: 삭제 전략·삭제 계좌·타 사용자 제외, created_at DESC
        assertThat(pageThrough(userId, null, null, null, null, 2)).containsExactly(vr, openNew, closedOld);
        assertThat(pageThrough(userId, StrategyType.VR, null, null, null, 1)).containsExactly(vr);
        assertThat(pageThrough(userId, null, acc, null, null, 1)).containsExactly(openNew, closedOld);
        assertThat(pageThrough(userId, null, null, StrategyTicker.TQQQ, null, 1)).containsExactly(vr);
        // 종료 = end_amount·end_date 둘 다 기록 — 테스트 헬퍼는 end_date만 넣으므로 end_amount를 채워 종료로 만든다
        jdbcTemplate.update("UPDATE trading.strategy_cycle SET end_amount = 1100 WHERE id = ?", closedOld);
        assertThat(pageThrough(userId, null, null, null, true, 1)).containsExactly(closedOld);
        assertThat(pageThrough(userId, null, null, null, false, 1)).containsExactly(vr, openNew);
        // AND 조합 불일치는 빈 결과, 타 사용자 계좌 id도 빈 결과
        assertThat(pageThrough(userId, StrategyType.VR, acc, null, null, 1)).isEmpty();
        assertThat(pageThrough(userId, null, other, null, null, 1)).isEmpty();
    }
}
