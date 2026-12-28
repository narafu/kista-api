package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.trading.application.port.output.TradingBatchRunPort;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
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
    // 접수 주문(번호 있음)이 있고 마커가 없는 날은 다시 리포트할 날(reportable)이다. 결과 불명(SUBMITTING) 주문이 남은 날은 마커가 있어도
    // 체결됐는지 몰라 원장을 믿을 수 없으므로 함께 돌려준다 — 정정(PLACED·FAILED)하면 빠지거나 다시 리포트할 날이 된다.
    // 결과 불명 주문은 끝난 사이클의 것도 본다 — 그날 리포트가 사이클을 닫거나 롤오버했으면 새 사이클 시드에 그 체결이 빠져 있을 수 있다
    @Override
    public List<UnreportedDay> findUnreportedBefore(LocalDate tradeDate) {
        return jdbcTemplate.query("""
                SELECT c.strategy_id, o.trade_date, bool_or(o.external_order_id IS NOT NULL AND r.strategy_id IS NULL AND c.end_date IS NULL) AS reportable
                FROM trading.orders o
                JOIN trading.strategy_cycle c ON c.id = o.strategy_cycle_id
                JOIN trading.strategy s ON s.id = c.strategy_id
                LEFT JOIN trading.trading_batch_report r ON r.trade_date = o.trade_date AND r.strategy_id = c.strategy_id
                WHERE o.trade_date >= (SELECT MIN(trade_date) FROM trading.trading_batch_report)
                  AND o.trade_date < ?
                  AND o.order_leg <> ?
                  AND s.deleted_at IS NULL
                  AND ((o.external_order_id IS NOT NULL AND r.strategy_id IS NULL AND c.end_date IS NULL) OR o.status = ?)
                GROUP BY c.strategy_id, o.trade_date
                ORDER BY o.trade_date, c.strategy_id
                """, (rs, _) -> new UnreportedDay(rs.getObject("strategy_id", UUID.class), rs.getObject("trade_date", LocalDate.class),
                        rs.getBoolean("reportable")),
                tradeDate, Order.UNKNOWN_LEG, OrderStatus.SUBMITTING.name());
    }

    @Override
    public boolean hasUnreportedBefore(LocalDate tradeDate, UUID strategyId) {
        return findUnreportedBefore(tradeDate).stream().anyMatch(day -> day.strategyId().equals(strategyId));
    }
}
