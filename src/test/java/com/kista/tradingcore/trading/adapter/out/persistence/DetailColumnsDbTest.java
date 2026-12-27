package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.shared.kernel.StrategyType;
import com.kista.shared.support.DataJpaTestBase;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.CyclePositionInfiniteDetail;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.trading.domain.model.StrategyInfiniteDetail;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;
import com.kista.tradingcore.matching.domain.model.VrRolloverHoldReason;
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
import java.time.LocalDate;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 부모 행의 컬럼에 담긴 종류별 상세(strategy_version·strategy_cycle·cycle_position) — 값이 그대로 저장·조회되고, 부모 행의 다른 저장이 상세를 지우지 않는다
@Import({StrategyStore.class, StrategyCycleStore.class, CyclePositionStore.class})
@Execution(ExecutionMode.SAME_THREAD)
class DetailColumnsDbTest extends DataJpaTestBase {

    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;
    @Autowired StrategyStore strategyStore;
    @Autowired StrategyCycleStore strategyCycleStore;
    @Autowired CyclePositionStore cyclePositionStore;

    private UUID versionId;
    private StrategyCycle cycle;
    private CyclePosition position;

    @BeforeEach
    void setUp() {
        UUID accountId = UUID.randomUUID();
        UUID strategyId = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.accounts (id, user_id, broker, nickname, app_key, secret_key) VALUES (?, ?, 'TOSS', 'test', 'k', 's')",
                accountId, UUID.randomUUID());
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker) VALUES (?, ?, ?, 'TQQQ')", strategyId, accountId, StrategyType.VR.name());
        versionId = strategyStore.saveVersion(new StrategyVersion(null, strategyId, 1, null)).id();
        cycle = strategyCycleStore.save(aStrategyCycle().id(null).strategyId(strategyId).strategyVersionId(versionId)
                .startAmount(new BigDecimal("1000.00")).startDate(LocalDate.of(2026, 12, 1)).build());
        position = cyclePositionStore.save(aCyclePosition().id(null).strategyCycleId(cycle.id()).deposit(new BigDecimal("1000.00")).holdings(BigDecimal.ZERO).build());
        reload();
    }

    @Test
    void 상세는_부모_행에_저장되고_그대로_읽힌다() {
        saveAllDetails();
        reload();

        assertThat(strategyStore.findInfiniteDetail(versionId)).contains(new StrategyInfiniteDetail(versionId, 30));
        assertThat(strategyStore.findVrDetail(versionId)).contains(vrDetail());
        assertThat(strategyCycleStore.findVrDetail(cycle.id())).contains(cycleVrDetail());
        assertThat(cyclePositionStore.findLatestInfiniteDetails(cycle.id(), 1)).containsExactly(new CyclePositionInfiniteDetail(position.id(), true));
    }

    @Test
    void 상세를_저장하지_않은_행은_상세가_없다() {
        assertThat(strategyStore.findInfiniteDetail(versionId)).isEmpty();
        assertThat(strategyStore.findVrDetail(versionId)).isEmpty();
        assertThat(strategyCycleStore.findVrDetail(cycle.id())).isEmpty();
        assertThat(cyclePositionStore.findLatestInfiniteDetails(cycle.id(), 1)).isEmpty();
    }

    @Test
    void 부모_행의_다른_저장은_상세를_지우지_않는다() {
        saveAllDetails();
        reload();

        strategyCycleStore.save(cycle); // 같은 id로 다시 저장
        strategyCycleStore.updateStartAmount(cycle.id(), new BigDecimal("2000.00"));
        strategyCycleStore.markEnded(cycle.id(), new BigDecimal("2100.00"), LocalDate.of(2026, 12, 15));
        cyclePositionStore.save(position);
        cyclePositionStore.updateBalance(position.id(), new AccountBalance(3, new BigDecimal("50.00"), new BigDecimal("700.00")));
        reload();

        assertThat(strategyCycleStore.findVrDetail(cycle.id())).contains(cycleVrDetail());
        assertThat(cyclePositionStore.findLatestInfiniteDetails(cycle.id(), 1)).containsExactly(new CyclePositionInfiniteDetail(position.id(), true));
    }

    @Test
    void 상세_저장은_같은_행을_다른_트랜잭션이_바꾼_값을_덮지_않는다() {
        strategyCycleStore.findVrDetail(cycle.id()); // 사이클을 먼저 읽어 둔다
        // 다른 트랜잭션이 바꾼 것처럼 영속성 컨텍스트를 거치지 않고 갱신한다
        jdbc.update("UPDATE trading.strategy_cycle SET start_amount = 5000.00 WHERE id = ?", cycle.id());

        strategyCycleStore.saveVrDetail(cycleVrDetail());
        reload();

        assertThat(strategyCycleStore.requireLatestByStrategyId(cycle.strategyId()).startAmount()).isEqualByComparingTo("5000.00");
    }

    @Test
    void 잠금_전에_읽은_사이클이라도_잠금_뒤에는_다른_트랜잭션이_바꾼_값을_읽는다() {
        strategyCycleStore.saveVrDetail(cycleVrDetail());
        reload();
        strategyCycleStore.requireLatestByStrategyId(cycle.strategyId()); // 투자금 추가·인출처럼 잠금 전에 읽는다
        // 잠금을 기다리는 동안 다른 트랜잭션이 커밋한 것처럼 영속성 컨텍스트를 거치지 않고 갱신한다
        jdbc.update("UPDATE trading.strategy_cycle SET vr_value = 9000.00, start_amount = 5000.00, end_date = DATE '2026-12-20' WHERE id = ?", cycle.id());

        strategyCycleStore.lockForUpdate(cycle.id());

        assertThat(strategyCycleStore.findVrDetail(cycle.id()).orElseThrow().value()).isEqualByComparingTo("9000.00");
        StrategyCycle current = strategyCycleStore.requireLatestByStrategyId(cycle.strategyId());
        assertThat(current.startAmount()).isEqualByComparingTo("5000.00");
        assertThat(current.isEnded()).isTrue();
    }

    @Test
    void 롤오버_보류_사유는_상세_값을_바꾸지_않고_사이클_행에_남는다() {
        strategyCycleStore.saveVrDetail(cycleVrDetail());
        reload();

        assertThat(strategyCycleStore.markRolloverHold(cycle.id(), VrRolloverHoldReason.NEGATIVE_DEPOSIT)).isTrue();
        reload();

        assertThat(strategyCycleStore.findVrDetail(cycle.id())).contains(cycleVrDetail());
        assertThat(jdbc.queryForObject("SELECT vr_rollover_hold_reason FROM trading.strategy_cycle WHERE id = ?", String.class, cycle.id()))
                .isEqualTo("NEGATIVE_DEPOSIT");
    }

    @Test
    void 상세_컬럼에_값_범위_제약이_있다() {
        assertThat(jdbc.queryForList("""
                SELECT c.conname FROM pg_constraint c JOIN pg_class t ON t.oid = c.conrelid JOIN pg_namespace n ON n.oid = t.relnamespace
                WHERE n.nspname = 'trading' AND t.relname IN ('strategy_version', 'strategy_cycle') AND c.contype = 'c'
                """, String.class)).contains(
                "strategy_version_interval_weeks_check", "strategy_version_initial_gradient_check", "strategy_version_g_step_weeks_check",
                "strategy_version_g_max_check", "strategy_version_initial_pool_limit_rate_check", "strategy_version_p_step_weeks_check",
                "strategy_version_pool_limit_floor_check", "strategy_cycle_vr_gradient_check", "strategy_cycle_vr_pool_limit_rate_check",
                "strategy_cycle_vr_ramp_weeks_check");
        assertThatThrownBy(() -> jdbc.update("UPDATE trading.strategy_cycle SET vr_pool_limit_rate = 1.01 WHERE id = ?", cycle.id()))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private void saveAllDetails() {
        // 한 버전이 INFINITE·VR 상세를 함께 갖는 일은 없지만 컬럼이 서로 독립이라 한 행으로 확인한다
        strategyStore.saveInfiniteDetail(new StrategyInfiniteDetail(versionId, 30));
        strategyStore.saveVrDetail(vrDetail());
        strategyCycleStore.saveVrDetail(cycleVrDetail());
        cyclePositionStore.saveInfiniteDetail(new CyclePositionInfiniteDetail(position.id(), true));
    }

    // 값이 모두 달라야 컬럼이 서로 바뀐 매핑을 잡는다
    private StrategyVrDetail vrDetail() {
        return new StrategyVrDetail(versionId, 2, new BigDecimal("15.50"), 250, 10, 52, 27, 20,
                new BigDecimal("0.75"), 53, 28, new BigDecimal("0.50"));
    }

    private StrategyCycleVrDetail cycleVrDetail() {
        return new StrategyCycleVrDetail(cycle.id(), new BigDecimal("4321.12"), 11, new BigDecimal("0.65"), 6L);
    }

    private void reload() {
        em.flush();
        em.clear();
    }
}
