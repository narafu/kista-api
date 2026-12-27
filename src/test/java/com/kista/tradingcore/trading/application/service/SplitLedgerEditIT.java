package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.crypto.AesCryptoService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.model.CancelResult;
import com.kista.tradingcore.trading.domain.model.InjectCapitalCommand;
import com.kista.tradingcore.trading.domain.model.StrategyValidation;
import com.kista.tradingcore.trading.domain.model.UpdateStrategyCommand;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;

// 분할 반영 전 원장 편집 거절을 실 DB로 — 대기 기록 생성이 편집 트랜잭션 안에서 돌고, 읽기 전용 검증에서는 쓰지 않는지 본다
@Tag("integration")
@SpringBootTest(properties = "spring.data.redis.url=redis://localhost:6379")
@Import(com.kista.tradingcore.support.MockErrorReportConfig.class) // 관리자 텔레그램 대체
@DirtiesContext // spy 컨텍스트 — 다른 테스트에 재사용되지 않게 폐기
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB 커밋
class SplitLedgerEditIT {

    private static final String PENDING_REJECT = "주식분할 반영이 끝나지 않아 처리할 수 없습니다.";

    @Autowired StrategyService strategyService;
    @Autowired CapitalLedgerService capitalLedgerService;
    @Autowired OrderCancelService orderCancelService;
    @Autowired SplitGuard splitGuard;
    @Autowired JdbcTemplate jdbc;
    @Autowired AesCryptoService crypto;
    @MockitoBean TradingUserProfilePort userProfilePort;   // api.user 사용자 조회 대체
    @MockitoBean CancelledOrderFillRecorder fillRecorder;  // 취소 뒤 체결 확인이 실제 시세를 조회하지 않게
    @MockitoSpyBean MarketCalendarPort marketCalendarPort; // 새 DB에는 시장 세션이 없다 — 휴장으로 답한다

    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final UUID strategyId = UUID.randomUUID();
    private final UUID splitId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        doReturn(Optional.empty()).when(marketCalendarPort).findSession(any());
        // 60일 전에 만든 정지 전략(보유 0, 진행 중 사이클)과 30일 전 분할 — 대기 기록은 아직 없다
        UUID versionId = UUID.randomUUID();
        UUID cycleId = UUID.randomUUID();
        LocalDate today = LocalDate.now(TimeZones.KST);
        jdbc.update("INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key) VALUES (?, ?, '분할편집IT', 'MOCK', ?, '01', ?, ?)",
                accountId, userId, crypto.encrypt("12345678-01"), crypto.encrypt("key"), crypto.encrypt("secret"));
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, cycle_auto_start, created_at) VALUES (?, ?, 'PRIVACY', 'SOXL', 'PAUSED', false, now() - interval '60 days')",
                strategyId, accountId);
        jdbc.update("INSERT INTO trading.strategy_version (id, strategy_id, version_no, created_at) VALUES (?, ?, 1, now())", versionId, strategyId);
        jdbc.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) VALUES (?, ?, ?, 1000.00, 1000.00, ?, now() - interval '60 days')",
                cycleId, strategyId, versionId, today.minusDays(60));
        jdbc.update("INSERT INTO trading.cycle_position (id, strategy_cycle_id, deposit, closing_price, avg_price, holdings, created_at) VALUES (?, ?, 1000.00, 20.00, NULL, 0, now() - interval '60 days')",
                UUID.randomUUID(), cycleId);
        jdbc.update("INSERT INTO trading_ref.stock_split (id, ticker, ex_date, from_quantity, to_quantity, source, status) VALUES (?, 'SOXL', ?, 1, 2, 'ADMIN', 'DETECTED')",
                splitId, today.minusDays(30));
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM trading.strategy_split_application WHERE stock_split_id = ?", splitId);
        jdbc.update("DELETE FROM trading_ref.stock_split WHERE id = ?", splitId);
        jdbc.update("DELETE FROM trading.strategy WHERE id = ?", strategyId); // 버전·사이클·포지션은 ON DELETE CASCADE
        jdbc.update("DELETE FROM trading.accounts WHERE id = ?", accountId);
        jdbc.update("DELETE FROM public.event_publication WHERE serialized_event LIKE ?", "%" + userId + "%");
    }

    private void inject() {
        capitalLedgerService.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("100.00"), null, null), null);
    }

    private BigDecimal deposit() {
        return jdbc.queryForObject("SELECT p.deposit FROM trading.cycle_position p JOIN trading.strategy_cycle c ON c.id = p.strategy_cycle_id WHERE c.strategy_id = ?",
                BigDecimal.class, strategyId);
    }

    private int applications() {
        return jdbc.queryForObject("SELECT count(*) FROM trading.strategy_split_application WHERE strategy_id = ?", Integer.class, strategyId);
    }

    @Test
    void 대기_기록이_없던_분할도_편집할_때_잡아_거절하고_환산_뒤에는_받는다() {
        assertThatThrownBy(() -> strategyService.resume(strategyId, userId)).isInstanceOf(IllegalStateException.class).hasMessage(PENDING_REJECT);
        assertThatThrownBy(this::inject).isInstanceOf(IllegalStateException.class).hasMessage(PENDING_REJECT);
        assertThat(deposit()).isEqualByComparingTo("1000.00");

        splitGuard.pendingIds(StrategyTicker.SOXL, List.of(strategyId)); // 거절된 트랜잭션은 기록도 되돌린다 — 배치가 만든다
        jdbc.update("UPDATE trading.strategy_split_application SET status = 'APPLIED' WHERE strategy_id = ?", strategyId);
        inject();
        assertThat(deposit()).isEqualByComparingTo("1100.00");
        assertThatCode(() -> strategyService.resume(strategyId, userId)).doesNotThrowAnyException();
    }

    @Test
    void 읽기_전용_검증은_대기_기록을_만들지_않고_있는_기록만_본다() {
        UpdateStrategyCommand command = new UpdateStrategyCommand(null, new BigDecimal("3000.00"));

        assertThat(strategyService.validateUpdate(strategyId, userId, command).fieldErrors()).isEmpty();
        assertThat(applications()).isZero();

        splitGuard.pendingIds(StrategyTicker.SOXL, List.of(strategyId));
        assertThat(strategyService.validateUpdate(strategyId, userId, command).fieldErrors())
                .extracting(StrategyValidation.FieldError::detail).containsExactly(PENDING_REJECT);
    }

    // 보관은 한 방향이라 복원 기능이 없다 — 생기더라도 다음 검사가 지난 분할까지 모두 훑어 대기 기록을 만든다
    @Test
    void 분할을_보관_중에_지나친_전략이_되살아나도_다음_검사가_막는다() {
        jdbc.update("UPDATE trading.strategy SET status = 'ARCHIVED' WHERE id = ?", strategyId);
        assertThat(splitGuard.pendingIds(StrategyTicker.SOXL, List.of(strategyId))).isEmpty();
        assertThatThrownBy(() -> strategyService.resume(strategyId, userId)).hasMessage("종료된 전략은 변경할 수 없습니다.");

        jdbc.update("UPDATE trading.strategy SET status = 'PAUSED' WHERE id = ?", strategyId);
        assertThatThrownBy(() -> strategyService.resume(strategyId, userId)).hasMessage(PENDING_REJECT);
        assertThat(splitGuard.pendingIds(StrategyTicker.SOXL, List.of(strategyId))).containsExactly(strategyId);
    }

    // 주문 취소는 원장을 바꾸지 않는다 — 분할 전 가격으로 나간 주문을 거둘 수 있어야 한다
    @Test
    void 분할_반영_전이어도_주문은_취소된다() {
        splitGuard.pendingIds(StrategyTicker.SOXL, List.of(strategyId));
        assertThat(applications()).isOne();
        UUID single = placedOrder("MOCK-1");
        UUID rest = placedOrder("MOCK-2");

        orderCancelService.cancelOrder(single, userId);
        assertThat(orderCancelService.cancelByCycle(strategyId, userId)).isEqualTo(new CancelResult(1, 0));

        assertThat(jdbc.queryForList("SELECT DISTINCT status FROM trading.orders WHERE id IN (?, ?)", String.class, single, rest)).containsExactly("CANCELLED");
    }

    private UUID placedOrder(String externalOrderId) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO trading.orders (id, account_id, strategy_cycle_id, trade_date, ticker, order_type, timing, direction, order_leg, price, quantity, status, external_order_id, created_at, updated_at) "
                        + "SELECT ?, ?, c.id, ?, 'SOXL', 'LIMIT', 'AT_OPEN', 'BUY', ?, 10.00, 1, 'PLACED', ?, now(), now() FROM trading.strategy_cycle c WHERE c.strategy_id = ?",
                id, accountId, LocalDate.now(TimeZones.KST), externalOrderId, externalOrderId, strategyId);
        return id;
    }
}
