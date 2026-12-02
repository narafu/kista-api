package com.kista.tradingcore.trading.adapter.out.persistence;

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
}
