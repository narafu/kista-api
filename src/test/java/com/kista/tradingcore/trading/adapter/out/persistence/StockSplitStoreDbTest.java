package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.support.DataJpaTestBase;
import com.kista.tradingcore.trading.domain.model.SplitApplication;
import com.kista.tradingcore.trading.domain.model.SplitApplicationStatus;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import com.kista.tradingcore.trading.domain.model.SplitValues;
import com.kista.tradingcore.trading.domain.model.StockSplit;
import com.kista.tradingcore.trading.domain.model.StockSplitSource;
import com.kista.tradingcore.trading.domain.model.StockSplitStatus;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 주식분할·전략별 적용 기록 실 DB 왕복
@Import(StockSplitStore.class)
@Execution(ExecutionMode.SAME_THREAD)
class StockSplitStoreDbTest extends DataJpaTestBase {

    private static final Instant CREATED_BEFORE = Instant.parse("2026-03-10T00:00:00Z"); // 분할일 경계
    private static final LocalDate EX_DATE = LocalDate.of(2026, 3, 10);

    @Autowired JdbcTemplate jdbc;
    @Autowired StockSplitStore store;
    @Autowired EntityManager em;

    private StockSplit split;

    @BeforeEach
    void setUp() {
        split = store.save(newSplit(EX_DATE));
        em.flush(); // JdbcTemplate은 자동 flush를 타지 않는다
    }

    private static StockSplit newSplit(LocalDate exDate) {
        return new StockSplit(null, StrategyTicker.SOXL, exDate, new SplitRatio(BigDecimal.ONE, new BigDecimal("15")),
                StockSplitSource.ADMIN, null, StockSplitStatus.DETECTED);
    }

    // FK 선행 행: account → strategy → strategy_version → strategy_cycle → cycle_position
    private record Chain(UUID strategyId, UUID cycleId, UUID positionId) {}

    private Chain seed(String ticker, String status, LocalDate startDate, Instant createdAt, boolean deleted, boolean accountDeleted) {
        Chain c = new Chain(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        UUID accountId = UUID.randomUUID();
        UUID versionId = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key, created_at, updated_at, deleted_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), now(), CASE WHEN ? THEN now() END)",
                accountId, UUID.randomUUID(), "테스트계좌", "TOSS", "74420614", "01", "key", "secret", accountDeleted);
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_auto_start, created_at, updated_at, deleted_at) VALUES (?, ?, 'INFINITE', ?, ?, false, ?, now(), CASE WHEN ? THEN now() END)",
                c.strategyId(), accountId, ticker, status, Timestamp.from(createdAt), deleted);
        jdbc.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, 1, now())",
                versionId, c.strategyId());
        jdbc.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) VALUES (?, ?, ?, 1000, 1000, ?, now())",
                c.cycleId(), c.strategyId(), versionId, startDate);
        jdbc.update("INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, holdings, created_at) VALUES (?, ?, 1000, 10, now())",
                c.positionId(), c.cycleId());
        return c;
    }

    private Chain seed() {
        return seed("SOXL", "ACTIVE", EX_DATE.minusDays(30), CREATED_BEFORE.minusSeconds(60), false, false);
    }

    private SplitApplication applied(Chain c) {
        SplitApplication pending = store.findApplication(split.id(), c.strategyId()).orElseThrow();
        return new SplitApplication(pending.id(), c.strategyId(), split.id(), c.cycleId(), c.positionId(), null,
                SplitApplicationStatus.APPLIED,
                new SplitValues(new BigDecimal("10"), new BigDecimal("30.00"), null),
                new SplitValues(new BigDecimal("150"), new BigDecimal("2.00"), new BigDecimal("2.10")),
                UUID.randomUUID(), Instant.parse("2026-03-11T00:00:00Z"));
    }

    @Test
    void 저장하고_다시_읽으면_같은_값이다() {
        assertThat(store.findById(split.id())).contains(split);
        StockSplit dismissed = store.save(new StockSplit(split.id(), split.ticker(), split.exDate(), null,
                split.source(), "ext-1", StockSplitStatus.DISMISSED), UUID.randomUUID());
        assertThat(store.findById(split.id())).contains(dismissed);
        assertThat(store.findAll()).containsExactly(dismissed);
    }

    @Test
    void insertIfAbsent는_같은_종목_분할일이면_false다() {
        assertThat(store.insertIfAbsent(newSplit(EX_DATE))).isFalse();
        assertThat(store.insertIfAbsent(newSplit(EX_DATE.plusDays(1)))).isTrue();
        assertThat(store.findAll()).extracting(StockSplit::exDate).containsExactly(EX_DATE.plusDays(1), EX_DATE);
        assertThat(store.findByTickersSince(Set.of(StrategyTicker.SOXL), EX_DATE.plusDays(1))).hasSize(1);
        assertThat(store.findByTickersSince(Set.of(StrategyTicker.TQQQ), EX_DATE)).isEmpty();
    }

    @Test
    void ensurePending은_정지_시작전_전략을_포함하고_보관_삭제_분할일이후_전략을_뺀다() {
        Chain active = seed();
        Chain paused = seed("SOXL", "PAUSED", EX_DATE.minusDays(30), CREATED_BEFORE.minusSeconds(60), false, false);
        Chain notStarted = seed("SOXL", "ACTIVE", EX_DATE.plusDays(30), CREATED_BEFORE.minusSeconds(60), false, false);
        Chain archived = seed("SOXL", "ARCHIVED", EX_DATE.minusDays(30), CREATED_BEFORE.minusSeconds(60), false, false);
        Chain deleted = seed("SOXL", "ACTIVE", EX_DATE.minusDays(30), CREATED_BEFORE.minusSeconds(60), true, false);
        Chain accountDeleted = seed("SOXL", "ACTIVE", EX_DATE.minusDays(30), CREATED_BEFORE.minusSeconds(60), false, true);
        Chain late = seed("SOXL", "ACTIVE", EX_DATE.minusDays(30), CREATED_BEFORE, false, false);
        Chain ended = seed();
        jdbc.update("UPDATE trading.strategy_cycle SET end_date = ? WHERE id = ?", EX_DATE.minusDays(1), ended.cycleId());
        Chain otherTicker = seed("TQQQ", "ACTIVE", EX_DATE.minusDays(30), CREATED_BEFORE.minusSeconds(60), false, false);

        assertThat(store.ensurePending(split, CREATED_BEFORE)).isEqualTo(4);
        assertThat(store.ensurePending(split, CREATED_BEFORE)).isZero();

        assertThat(store.findApplications(split.id())).extracting(SplitApplication::strategyId)
                .containsExactlyInAnyOrder(active.strategyId(), paused.strategyId(), notStarted.strategyId(), ended.strategyId());
        SplitApplication pending = store.findApplication(split.id(), active.strategyId()).orElseThrow();
        assertThat(pending.status()).isEqualTo(SplitApplicationStatus.PENDING);
        assertThat(pending.strategyCycleId()).isEqualTo(active.cycleId());
        assertThat(pending.id().version()).isEqualTo(7);
        assertThat(pending.before()).isNull();
        assertThat(store.findPendingStrategyIds(List.of(active.strategyId(), archived.strategyId(), deleted.strategyId(),
                accountDeleted.strategyId(), late.strategyId(), otherTicker.strategyId())))
                .containsExactly(active.strategyId());
        assertThat(store.findPendingStrategyIds(List.of())).isEmpty();
    }

    @Test
    void countUnapplied는_대기_기록이_없어도_대상을_세고_반영한_전략과_대상이_아닌_전략을_뺀다() {
        Chain c = seed();
        seed("SOXL", "PAUSED", EX_DATE.minusDays(30), CREATED_BEFORE.minusSeconds(60), false, false);
        seed("SOXL", "ARCHIVED", EX_DATE.minusDays(30), CREATED_BEFORE.minusSeconds(60), false, false);
        seed("SOXL", "ACTIVE", EX_DATE.minusDays(30), CREATED_BEFORE.minusSeconds(60), true, false);
        seed("SOXL", "ACTIVE", EX_DATE.minusDays(30), CREATED_BEFORE.minusSeconds(60), false, true);
        seed("SOXL", "ACTIVE", EX_DATE.minusDays(30), CREATED_BEFORE, false, false);
        seed("TQQQ", "ACTIVE", EX_DATE.minusDays(30), CREATED_BEFORE.minusSeconds(60), false, false);
        assertThat(store.countUnapplied(split, CREATED_BEFORE)).isEqualTo(2);

        store.ensurePending(split, CREATED_BEFORE);
        assertThat(store.countUnapplied(split, CREATED_BEFORE)).isEqualTo(2);
        store.markApplied(applied(c));
        assertThat(store.countUnapplied(split, CREATED_BEFORE)).isEqualTo(1);
    }

    @Test
    void 분할일이_기준일_뒤인_대기는_기준일을_주면_빠진다() {
        Chain c = seed();
        store.ensurePending(split, CREATED_BEFORE);

        assertThat(store.findPendingStrategyIds(List.of(c.strategyId()), EX_DATE.minusDays(1))).isEmpty();
        assertThat(store.findPendingStrategyIds(List.of(c.strategyId()), EX_DATE)).containsExactly(c.strategyId());
        assertThat(store.findPendingStrategyIds(List.of(c.strategyId()), null)).containsExactly(c.strategyId());
    }

    @Test
    void 기준일보다_뒤인_분할이_반영된_전략만_찾는다() {
        Chain c = seed();
        store.ensurePending(split, CREATED_BEFORE);
        assertThat(store.findStrategyIdsAppliedAfter(List.of(c.strategyId()), EX_DATE.minusDays(1))).isEmpty(); // 아직 PENDING
        store.markApplied(applied(c));

        assertThat(store.findStrategyIdsAppliedAfter(List.of(c.strategyId()), EX_DATE.minusDays(1))).containsExactly(c.strategyId());
        assertThat(store.findStrategyIdsAppliedAfter(List.of(c.strategyId()), EX_DATE)).isEmpty();
        assertThat(store.findStrategyIdsAppliedAfter(List.of(), EX_DATE)).isEmpty();
    }

    @Test
    void 해제한_분할의_PENDING은_차단하지_않는다() {
        Chain c = seed();
        store.ensurePending(split, CREATED_BEFORE);
        store.save(new StockSplit(split.id(), split.ticker(), split.exDate(), split.ratio(), split.source(), null,
                StockSplitStatus.DISMISSED));

        assertThat(store.findPendingStrategyIds(List.of(c.strategyId()))).isEmpty();
        assertThat(store.findByTickersSince(Set.of(StrategyTicker.SOXL), EX_DATE)).hasSize(1);
    }

    @Test
    void markApplied는_한_번만_true다() {
        Chain c = seed();
        store.ensurePending(split, CREATED_BEFORE);
        SplitApplication applied = applied(c);

        assertThat(store.markApplied(applied)).isTrue();
        assertThat(store.markApplied(applied)).isFalse();

        assertThat(store.findApplication(split.id(), c.strategyId())).contains(applied);
        assertThat(store.findAppliedByStrategyId(c.strategyId())).containsExactly(java.util.Map.entry(split, applied));
        assertThat(store.findConversionPositionIds(List.of(c.cycleId()))).containsExactly(c.positionId());
        assertThat(store.findConversionPositionIds(List.of(UUID.randomUUID()))).isEmpty();
        assertThat(store.findPendingStrategyIds(List.of(c.strategyId()))).isEmpty();
        // 반영 완료는 PENDING 삭제 대상이 아니다
        store.deletePending(split.id());
        assertThat(store.findApplications(split.id())).hasSize(1);
    }

    @Test
    void markApplied는_포지션_행과_반영자가_없어도_기록한다() {
        Chain c = seed();
        store.ensurePending(split, CREATED_BEFORE);
        SplitApplication base = applied(c);
        SplitApplication empty = new SplitApplication(base.id(), c.strategyId(), split.id(), c.cycleId(), null, null,
                SplitApplicationStatus.APPLIED, new SplitValues(BigDecimal.ZERO, null, null),
                new SplitValues(BigDecimal.ZERO, null, null), null, base.appliedAt());

        assertThat(store.markApplied(empty)).isTrue();

        assertThat(store.findApplication(split.id(), c.strategyId())).contains(empty);
    }

    @Test
    void lockForUpdate는_이미_읽은_분할도_DB의_현재_값을_돌려준다() {
        store.findById(split.id()); // 영속성 컨텍스트에 올린다
        jdbc.update("UPDATE trading_ref.stock_split SET status = 'DISMISSED' WHERE id = ?", split.id());

        assertThat(store.lockForUpdate(split.id())).map(StockSplit::status).contains(StockSplitStatus.DISMISSED);
        assertThat(store.lockForUpdate(UUID.randomUUID())).isEmpty();
    }

    @Test
    void 비율이_같은_행은_DB가_거절한다() {
        assertThatThrownBy(() -> jdbc.update("UPDATE trading_ref.stock_split SET to_quantity = from_quantity WHERE id = ?", split.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void deletePending은_PENDING을_지운다() {
        seed();
        store.ensurePending(split, CREATED_BEFORE);

        store.deletePending(split.id());

        assertThat(store.findApplications(split.id())).isEmpty();
    }

    @Test
    void recordCashInLieu는_한_번만_true다() {
        Chain c = seed();
        store.ensurePending(split, CREATED_BEFORE);
        SplitApplication applied = applied(c);
        // PENDING에는 기록하지 않는다
        assertThat(store.recordCashInLieu(applied.id(), new BigDecimal("1.23"))).isFalse();
        store.markApplied(applied);

        assertThat(store.recordCashInLieu(applied.id(), new BigDecimal("1.23"))).isTrue();
        assertThat(store.recordCashInLieu(applied.id(), new BigDecimal("4.56"))).isFalse();
        assertThat(store.findApplication(split.id(), c.strategyId()).orElseThrow().cashInLieu()).isEqualByComparingTo("1.23");
    }

    @Test
    void 전략을_물리삭제하면_적용기록도_지워진다() {
        Chain c = seed();
        store.ensurePending(split, CREATED_BEFORE);
        store.markApplied(applied(c));

        jdbc.update("DELETE FROM trading.strategy WHERE id = ?", c.strategyId());

        assertThat(jdbc.queryForObject("SELECT count(*) FROM trading.strategy_split_application WHERE strategy_id = ?",
                Integer.class, c.strategyId())).isZero();
    }
}
