package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.TradingBatchJob;
import com.kista.tradingcore.trading.domain.model.TradingBatchPhase;
import com.kista.tradingcore.trading.domain.model.UnreportedDay;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
@Slf4j
@Component
@RequiredArgsConstructor
public class TradingBatchRunStore {

    private final JdbcTemplate jdbcTemplate;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 고정 Clock 주입

    // (job, 거래일) 마지막 기록 단계 — 실행 이력 없으면 empty
    public Optional<TradingBatchPhase> findPhase(TradingBatchJob job, LocalDate tradeDate) {
        return jdbcTemplate.queryForList(
                        "SELECT phase FROM trading.trading_batch_run WHERE job_name = ? AND trade_date = ?",
                        String.class, job.lockName(), tradeDate)
                .stream().findFirst().map(TradingBatchPhase::valueOf);
    }

    // 단계 upsert
    public void recordPhase(TradingBatchJob job, LocalDate tradeDate, TradingBatchPhase phase) {
        jdbcTemplate.update("""
                INSERT INTO trading.trading_batch_run (job_name, trade_date, phase, updated_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (job_name, trade_date) DO UPDATE
                   SET phase = EXCLUDED.phase,
                       updated_at = EXCLUDED.updated_at
                """, job.lockName(), tradeDate, phase.name(), Timestamp.from(Instant.now(clock))); // 갱신 시각은 Clock 기준
    }

    // 전략의 당일 리포트(cycle_position 저장) 완료 여부
    public boolean isReported(LocalDate tradeDate, UUID strategyId) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM trading.trading_batch_report WHERE trade_date = ? AND strategy_id = ?)",
                Boolean.class, tradeDate, strategyId));
    }

    // 리포트 완료 마커 기록 — 중복 호출 무해
    public void markReported(LocalDate tradeDate, UUID strategyId) {
        jdbcTemplate.update("""
                INSERT INTO trading.trading_batch_report (trade_date, strategy_id)
                VALUES (?, ?)
                ON CONFLICT (trade_date, strategy_id) DO NOTHING
                """, tradeDate, strategyId);
    }

    // 리포트하지 않고 닫는 마커 — 주식분할을 환산한 원장에 분할 전 체결을 더하지 않게 한다. 기록 시각을 환산 시각으로 남겨 되돌리기 절차가 이 마커만 찾아 지운다
    // 첫 마커보다 앞선 날짜는 넣지 않는다 — findUnreportedBefore의 하한이 당겨져 다른 전략의 옛 거래일이 미리포트로 보인다(그날은 재리포트 대상도 아니다)
    public void markClosedBySplit(LocalDate tradeDate, UUID strategyId, Instant appliedAt) {
        jdbcTemplate.update("""
                INSERT INTO trading.trading_batch_report (trade_date, strategy_id, created_at)
                SELECT d.trade_date, ?, ? FROM (SELECT CAST(? AS date) AS trade_date) d
                WHERE d.trade_date >= COALESCE((SELECT MIN(trade_date) FROM trading.trading_batch_report), d.trade_date)
                ON CONFLICT (trade_date, strategy_id) DO NOTHING
                """, strategyId, Timestamp.from(appliedAt), tradeDate);
    }

    // 하한은 첫 리포트 마커 날짜 — 마커 도입 전 거래일은 마커가 없어도 리포트된 날이라 제외한다
    // tradeDate보다 앞선 미리포트 거래일(오래된 순) — "지난 거래일 체결이 원장에 있는가" 판정의 단일 출처.
    // 진행 중 사이클의 증권사 접수 주문만 보고, 주문 상태(PLACED·FILLED)와 배치 단계(CLOSE DONE)는 보지 않는다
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

    // 그 전략에 tradeDate보다 앞선 미리포트 거래일이 있는지
    public boolean hasUnreportedBefore(LocalDate tradeDate, UUID strategyId) {
        return findUnreportedBefore(tradeDate).stream().anyMatch(day -> day.strategyId().equals(strategyId));
    }

    // 마커는 나눠 지우지 않고 한 문장으로 지운다 — findUnreportedBefore의 하한이 MIN(trade_date)라, 일부만 지워진 순간을
    // 배치가 읽으면 리포트가 끝난 날이 미리포트로 보여 그 전략의 주문이 막힌다
    // before보다 앞선 거래일의 단계 기록과 리포트 마커를 지운다 — 반환: 지운 행 수.
    // 오늘보다 앞선 미리포트 거래일이 남아 있으면 마커는 지우지 않는다(지우면 findUnreportedBefore가 그날을 놓친다)
    public int deleteBefore(LocalDate before) {
        int deleted = jdbcTemplate.update("DELETE FROM trading.trading_batch_run WHERE trade_date < ?", before);
        // before 이후의 미리포트도 본다 — 그날 마커가 하나도 없으면 앞 마커를 지웠을 때 하한이 그날을 넘어간다
        List<UnreportedDay> unreported = findUnreportedBefore(LocalDate.now(clock));
        if (!unreported.isEmpty()) {
            log.warn("[strategyId={}] {} 미리포트가 남아 리포트 마커를 지우지 않음", unreported.getFirst().strategyId(), unreported.getFirst().tradeDate());
            return deleted;
        }
        return deleted + jdbcTemplate.update("DELETE FROM trading.trading_batch_report WHERE trade_date < ?", before);
    }
}
