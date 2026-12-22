package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.trading.application.port.output.TradingBatchRunPort;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.TradingBatchJob;
import com.kista.tradingcore.trading.domain.model.TradingBatchPhase;
import com.kista.tradingcore.trading.domain.model.UnreportedDay;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

// 매매 배치 체크포인트 — 단순 upsert/exists라 JPA 엔티티 대신 JdbcTemplate (search_path=trading)
@Component
@RequiredArgsConstructor
class TradingBatchRunPersistenceAdapter implements TradingBatchRunPort {

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 고정 Clock 주입

    @Override
    public Optional<TradingBatchPhase> findPhase(TradingBatchJob job, LocalDate tradeDate) {
        return jdbcTemplate.queryForList(
                        "SELECT phase FROM trading.trading_batch_run WHERE job_name = ? AND trade_date = ?",
                        String.class, job.lockName(), tradeDate)
                .stream().findFirst().map(TradingBatchPhase::valueOf);
    }

    @Override
    public void recordPhase(TradingBatchJob job, LocalDate tradeDate, TradingBatchPhase phase) {
        jdbcTemplate.update("""
                INSERT INTO trading.trading_batch_run (job_name, trade_date, phase, updated_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (job_name, trade_date) DO UPDATE
                   SET phase = EXCLUDED.phase,
                       updated_at = EXCLUDED.updated_at
                """, job.lockName(), tradeDate, phase.name(), Timestamp.from(Instant.now(clock))); // 갱신 시각은 Clock 기준
    }

    @Override
    public boolean isReported(LocalDate tradeDate, UUID strategyId) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM trading.trading_batch_report WHERE trade_date = ? AND strategy_id = ?)",
                Boolean.class, tradeDate, strategyId));
    }

    @Override
    public void markReported(LocalDate tradeDate, UUID strategyId) {
        jdbcTemplate.update("""
                INSERT INTO trading.trading_batch_report (trade_date, strategy_id)
                VALUES (?, ?)
                ON CONFLICT (trade_date, strategy_id) DO NOTHING
                """, tradeDate, strategyId);
    }

    // 하한은 첫 리포트 마커 날짜 — 마커 도입 전 거래일은 마커가 없어도 리포트된 날이라 제외한다
    @Override
    public List<UnreportedDay> findUnreportedBefore(LocalDate tradeDate) {
        return jdbcTemplate.query("""
                SELECT DISTINCT c.strategy_id, o.trade_date
                FROM trading.orders o
                JOIN trading.strategy_cycle c ON c.id = o.strategy_cycle_id
                JOIN trading.strategy s ON s.id = c.strategy_id
                WHERE o.trade_date >= (SELECT MIN(trade_date) FROM trading.trading_batch_report)
                  AND o.trade_date < ?
                  AND o.external_order_id IS NOT NULL AND o.order_leg <> ?
                  AND c.end_date IS NULL AND s.deleted_at IS NULL
                  AND NOT EXISTS (SELECT 1 FROM trading.trading_batch_report r
                                  WHERE r.trade_date = o.trade_date AND r.strategy_id = c.strategy_id)
                ORDER BY o.trade_date, c.strategy_id
                """, (rs, _) -> new UnreportedDay(rs.getObject("strategy_id", UUID.class), rs.getObject("trade_date", LocalDate.class)),
                tradeDate, Order.UNKNOWN_LEG);
    }

    @Override
    public boolean hasUnreportedBefore(LocalDate tradeDate, UUID strategyId) {
        return findUnreportedBefore(tradeDate).stream().anyMatch(day -> day.strategyId().equals(strategyId));
    }
}
