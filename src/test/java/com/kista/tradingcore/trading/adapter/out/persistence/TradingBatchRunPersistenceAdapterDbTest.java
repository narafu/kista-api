package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.trading.domain.model.UnreportedDay;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.shared.support.DataJpaTestBase;
import com.kista.tradingcore.trading.domain.model.TradingBatchJob;
import com.kista.tradingcore.trading.domain.model.TradingBatchPhase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// 체크포인트 upsert·마커 멱등 insert 실 DB 왕복 검증
@Import(TradingBatchRunPersistenceAdapter.class)
@Execution(ExecutionMode.SAME_THREAD)
class TradingBatchRunPersistenceAdapterDbTest extends DataJpaTestBase {

    private static final LocalDate DAY = LocalDate.of(2026, 10, 7);

    @Autowired TradingBatchRunPersistenceAdapter adapter;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired Clock clock;

    @Test
    void findPhase_noRow_empty() {
        assertThat(adapter.findPhase(TradingBatchJob.CLOSE, DAY)).isEmpty();
    }

    @Test
    void recordPhase_upsertsLatestPhasePerJob() {
        adapter.recordPhase(TradingBatchJob.CLOSE, DAY, TradingBatchPhase.PLANNED);
        adapter.recordPhase(TradingBatchJob.CLOSE, DAY, TradingBatchPhase.PLACED);
        adapter.recordPhase(TradingBatchJob.OPEN, DAY, TradingBatchPhase.DONE);

        assertThat(adapter.findPhase(TradingBatchJob.CLOSE, DAY)).contains(TradingBatchPhase.PLACED);
        assertThat(adapter.findPhase(TradingBatchJob.OPEN, DAY)).contains(TradingBatchPhase.DONE);
        assertThat(adapter.findPhase(TradingBatchJob.CLOSE, DAY.plusDays(1))).isEmpty();
    }

    @Test
    void recordPhase_updatedAtFollowsClock() {
        adapter.recordPhase(TradingBatchJob.CLOSE, DAY, TradingBatchPhase.PLANNED);
        adapter.recordPhase(TradingBatchJob.CLOSE, DAY, TradingBatchPhase.PLACED); // upsert 경로도 Clock 기준

        Timestamp updatedAt = jdbcTemplate.queryForObject(
                "SELECT updated_at FROM trading.trading_batch_run WHERE job_name = ? AND trade_date = ?",
                Timestamp.class, TradingBatchJob.CLOSE.lockName(), DAY);
        assertThat(updatedAt.toInstant()).isEqualTo(Instant.now(clock));
    }

    @Test
    void markReported_idempotent_andScopedByDateAndStrategy() {
        UUID strategyId = UUID.randomUUID();

        adapter.markReported(DAY, strategyId);
        adapter.markReported(DAY, strategyId); // 중복 호출 무해

        assertThat(adapter.isReported(DAY, strategyId)).isTrue();
        assertThat(adapter.isReported(DAY.plusDays(1), strategyId)).isFalse();
        assertThat(adapter.isReported(DAY, UUID.randomUUID())).isFalse();
    }

    // 접수 주문이 있는 지난 거래일 중 마커 없는 날만 — 주문 상태(FILLED)·배치 단계(DONE)와 무관하고, 끝난 사이클·미접수·수동 보정 행은 뺀다
    @Test
    void findUnreportedBefore_onlySubmittedOrdersWithoutMarkerInOpenCycle() {
        UUID accountId = UUID.randomUUID(), strategyId = UUID.randomUUID(), versionId = UUID.randomUUID();
        UUID open = UUID.randomUUID(), ended = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key, created_at, updated_at) VALUES (?, ?, 'n', 'MOCK', '1', '1', 'a', 's', now(), now())", accountId, UUID.randomUUID());
        jdbcTemplate.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, created_at, updated_at) VALUES (?, ?, 'INFINITE', 'SOXL', 'ACTIVE', now(), now())", strategyId, accountId);
        jdbcTemplate.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, 1, now())", versionId, strategyId);
        jdbcTemplate.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, end_date, created_at) VALUES (?, ?, ?, 1, 0, ?, ?, now()), (?, ?, ?, 1, 0, ?, NULL, now())",
                ended, strategyId, versionId, DAY.minusDays(9), DAY.minusDays(8), open, strategyId, versionId, DAY.minusDays(8));
        adapter.markReported(DAY.minusDays(5), strategyId); // 마커 도입일
        insertOrder(accountId, open, DAY.minusDays(6), "E0", "LOC_BUY", "FILLED");  // 마커 도입 전
        insertOrder(accountId, open, DAY.minusDays(5), "E1", "LOC_BUY", "FILLED");  // 리포트 완료
        insertOrder(accountId, ended, DAY.minusDays(4), "E2", "LOC_BUY", "PLACED"); // 끝난 사이클
        insertOrder(accountId, open, DAY.minusDays(3), null, "LOC_BUY", "FAILED");  // 미접수
        insertOrder(accountId, open, DAY.minusDays(3), "E3", Order.UNKNOWN_LEG, "FILLED"); // 수동 보정
        insertOrder(accountId, open, DAY.minusDays(2), "E4", "LOC_BUY", "FILLED");
        insertOrder(accountId, open, DAY.minusDays(1), "E5", "LOC_BUY", "PLACED");
        insertOrder(accountId, open, DAY, "E6", "LOC_BUY", "PLACED");               // 기준일 당일

        assertThat(adapter.findUnreportedBefore(DAY)).filteredOn(d -> d.strategyId().equals(strategyId))
                .extracting(UnreportedDay::tradeDate).containsExactly(DAY.minusDays(2), DAY.minusDays(1));
        assertThat(adapter.hasUnreportedBefore(DAY, strategyId)).isTrue();
        assertThat(adapter.hasUnreportedBefore(DAY.minusDays(2), strategyId)).isFalse();
    }

    // 결과 불명(SUBMITTING) 주문이 남은 날은 마커가 있어도 미리포트다 — 체결됐는지 몰라 그날 원장을 믿을 수 없다.
    // 다시 리포트할 접수 주문(번호 있음·마커 없음)이 없으면 reportable=false로 정정을 기다리고, 정정하면 빠진다
    @Test
    void findUnreportedBefore_submittingOrderHoldsDayUntilCorrected() {
        UUID accountId = UUID.randomUUID(), strategyId = UUID.randomUUID(), cycleId = UUID.randomUUID();
        insertOpenCycle(accountId, strategyId, cycleId);
        adapter.markReported(DAY.minusDays(6), strategyId); // 마커 도입일
        insertOrder(accountId, cycleId, DAY.minusDays(5), null, "LOC_BUY", "SUBMITTING"); // 접수를 못 끝낸 날 — 마커 없음
        insertOrder(accountId, cycleId, DAY.minusDays(4), null, "LOC_BUY", "SUBMITTING"); // 접수가 끝난 날 — 결과 불명 주문을 빼고 리포트됨
        adapter.markReported(DAY.minusDays(4), strategyId);
        insertOrder(accountId, cycleId, DAY.minusDays(3), "E1", "LOC_BUY", "PLACED");      // 접수 주문과 결과 불명 주문, 마커 없음
        insertOrder(accountId, cycleId, DAY.minusDays(3), null, "LOC_SELL", "SUBMITTING");
        insertOrder(accountId, cycleId, DAY.minusDays(2), null, "LOC_BUY", "FAILED");      // 미접수로 정정됨
        insertOrder(accountId, cycleId, DAY.minusDays(2), null, "MOC_SELL", "PLANNED");    // 접수 전 잔류 — 증권사에 가지 않았다
        insertOrder(accountId, cycleId, DAY.minusDays(7), null, "LOC_BUY", "SUBMITTING");  // 마커 도입 전
        insertOrder(accountId, cycleId, DAY, null, "LOC_BUY", "SUBMITTING");               // 기준일 당일

        assertThat(adapter.findUnreportedBefore(DAY)).filteredOn(d -> d.strategyId().equals(strategyId)).containsExactly(
                new UnreportedDay(strategyId, DAY.minusDays(5), false),
                new UnreportedDay(strategyId, DAY.minusDays(4), false),
                new UnreportedDay(strategyId, DAY.minusDays(3), true));
        assertThat(adapter.hasUnreportedBefore(DAY, strategyId)).isTrue();

        jdbcTemplate.update("UPDATE trading.orders SET status = 'FAILED' WHERE strategy_cycle_id = ? AND status = 'SUBMITTING' AND trade_date < ?", cycleId, DAY);
        assertThat(adapter.findUnreportedBefore(DAY)).filteredOn(d -> d.strategyId().equals(strategyId))
                .containsExactly(new UnreportedDay(strategyId, DAY.minusDays(3), true));
    }

    // 그날 리포트가 사이클을 닫거나 롤오버했어도 결과 불명 주문은 그 전략을 막는다 — 새 사이클 시드에 그 체결이 빠져 있을 수 있다.
    // 끝난 사이클의 접수 주문(번호 있음)은 다시 리포트하지 않는다
    @Test
    void findUnreportedBefore_submittingInEndedCycleStillHoldsStrategy() {
        UUID accountId = UUID.randomUUID(), strategyId = UUID.randomUUID(), ended = UUID.randomUUID();
        insertOpenCycle(accountId, strategyId, ended);
        jdbcTemplate.update("UPDATE trading.strategy_cycle SET end_date = ? WHERE id = ?", DAY.minusDays(2), ended);
        adapter.markReported(DAY.minusDays(6), strategyId);
        insertOrder(accountId, ended, DAY.minusDays(3), "E1", "LOC_BUY", "PLACED");      // 끝난 사이클, 마커 없음
        insertOrder(accountId, ended, DAY.minusDays(2), null, "LOC_SELL", "SUBMITTING"); // 청산한 날 결과 불명
        adapter.markReported(DAY.minusDays(2), strategyId);

        assertThat(adapter.findUnreportedBefore(DAY)).filteredOn(d -> d.strategyId().equals(strategyId))
                .containsExactly(new UnreportedDay(strategyId, DAY.minusDays(2), false));
    }

    // 기준일 전 거래일만 지우고 기준일부터는 남긴다
    @Test
    void deleteBefore_removesOnlyOlderTradeDates() {
        UUID strategyId = UUID.randomUUID();
        for (LocalDate day : new LocalDate[]{DAY.minusDays(181), DAY.minusDays(180), DAY.minusDays(179)}) {
            adapter.recordPhase(TradingBatchJob.CLOSE, day, TradingBatchPhase.DONE);
            adapter.markReported(day, strategyId);
        }

        adapter.deleteBefore(DAY.minusDays(180));

        assertThat(adapter.findPhase(TradingBatchJob.CLOSE, DAY.minusDays(181))).isEmpty();
        assertThat(adapter.findPhase(TradingBatchJob.CLOSE, DAY.minusDays(180))).isPresent();
        assertThat(adapter.findPhase(TradingBatchJob.CLOSE, DAY.minusDays(179))).isPresent();
        assertThat(adapter.isReported(DAY.minusDays(181), strategyId)).isFalse();
        assertThat(adapter.isReported(DAY.minusDays(180), strategyId)).isTrue();
        assertThat(adapter.isReported(DAY.minusDays(179), strategyId)).isTrue();
    }

    // 기준일 전 미리포트가 남아 있으면 마커를 지우지 않는다 — 지우면 하한(첫 마커 날짜)이 올라가 그날이 판정에서 사라진다
    @Test
    void deleteBefore_keepsMarkersWhileOldUnreportedDayRemains() {
        LocalDate today = LocalDate.now(clock); // 미리포트 검사는 어댑터의 오늘까지 본다
        UUID accountId = UUID.randomUUID(), strategyId = UUID.randomUUID(), cycleId = UUID.randomUUID();
        insertOpenCycle(accountId, strategyId, cycleId);
        adapter.markReported(today.minusDays(5), strategyId);
        adapter.markReported(today.minusDays(1), strategyId);
        insertOrder(accountId, cycleId, today.minusDays(4), "E1", "LOC_BUY", "FILLED"); // 미리포트

        adapter.deleteBefore(today.minusDays(4)); // 미리포트가 기준일 당일이어도 막는다

        assertThat(adapter.isReported(today.minusDays(5), strategyId)).isTrue();
        assertThat(adapter.hasUnreportedBefore(today, strategyId)).isTrue();
    }

    private void insertOpenCycle(UUID accountId, UUID strategyId, UUID cycleId) {
        UUID versionId = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key, created_at, updated_at) VALUES (?, ?, 'n', 'MOCK', '1', '1', 'a', 's', now(), now())", accountId, UUID.randomUUID());
        jdbcTemplate.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, created_at, updated_at) VALUES (?, ?, 'INFINITE', 'SOXL', 'ACTIVE', now(), now())", strategyId, accountId);
        jdbcTemplate.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, 1, now())", versionId, strategyId);
        jdbcTemplate.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, end_date, created_at) VALUES (?, ?, ?, 1, 0, ?, NULL, now())",
                cycleId, strategyId, versionId, DAY.minusDays(8));
    }

    private void insertOrder(UUID accountId, UUID cycleId, LocalDate tradeDate, String externalOrderId, String leg, String status) {
        jdbcTemplate.update("INSERT INTO trading.orders (id, account_id, strategy_cycle_id, trade_date, ticker, order_type, timing, direction, quantity, price, status, external_order_id, order_leg, created_at, updated_at) "
                + "VALUES (?, ?, ?, ?, 'SOXL', 'LOC', 'AT_CLOSE', 'BUY', 1, 10, ?, ?, ?, now(), now())", UUID.randomUUID(), accountId, cycleId, tradeDate, status, externalOrderId, leg);
    }
}
