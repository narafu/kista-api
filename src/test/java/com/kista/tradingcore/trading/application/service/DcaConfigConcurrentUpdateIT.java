package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.platform.crypto.AesCryptoService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.matching.domain.model.DcaStrategyConfig;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;
import jakarta.persistence.EntityManager;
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
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionOperations;

import java.time.LocalDate;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.dcaConfig;
import static com.kista.tradingcore.support.TradingFixtures.stockDcaRule;
import static org.assertj.core.api.Assertions.assertThat;

// 겹친 DCA 설정 변경의 실 DB 검증 — 같은 버전 번호를 잡아 한 요청이 실패하지 않아야 한다
@Tag("integration")
@SpringBootTest(properties = "spring.data.redis.url=redis://localhost:6379")
@Import(com.kista.tradingcore.support.MockErrorReportConfig.class) // 관리자 텔레그램 대체
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB 커밋
class DcaConfigConcurrentUpdateIT {

    private static final String KEY = "11111111-1111-1111-1111-111111111111"; // 유지되는 규칙 키

    @Autowired DcaConfigService service;
    @Autowired StrategyStore strategyStore;
    @Autowired TransactionOperations transactions;
    @Autowired EntityManager entityManager;
    @Autowired JdbcTemplate jdbc;
    @Autowired AesCryptoService crypto;
    @MockitoBean TradingUserProfilePort userProfilePort; // api.user 사용자 조회 대체

    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final UUID strategyId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        jdbc.update("INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key) VALUES (?, ?, 'DCA설정IT', 'MOCK', ?, '01', ?, ?)",
                accountId, userId, crypto.encrypt("12345678-01"), crypto.encrypt("key"), crypto.encrypt("secret"));
        jdbc.update("INSERT INTO trading.strategy (id, account_id, type, ticker, status, created_at) VALUES (?, ?, 'DCA', 'UPRO', 'PAUSED', now())", strategyId, accountId);
        UUID versionId = transactions.execute(_ -> {
            StrategyVersion version = strategyStore.saveVersion(new StrategyVersion(null, strategyId, 1, null));
            strategyStore.saveDcaConfig(version.id(), config("300"));
            return version.id();
        });
        jdbc.update("INSERT INTO trading.strategy_cycle (id, strategy_id, strategy_version_id, start_amount, open_amount, start_date, created_at) VALUES (?, ?, ?, 1000.00, 1000.00, ?, now())",
                UUID.randomUUID(), strategyId, versionId, LocalDate.now(TimeZones.KST));
    }

    @AfterEach
    void tearDown() {
        jdbc.update("DELETE FROM trading.strategy WHERE id = ?", strategyId); // 버전·규칙·사이클은 ON DELETE CASCADE
        jdbc.update("DELETE FROM trading.accounts WHERE id = ?", accountId);
    }

    @Test
    void 겹친_설정_변경은_둘_다_성공하고_나중_요청이_활성_버전이_된다() throws Exception {
        new OverlappedRequests(transactions, entityManager, jdbc).runSecondWhileFirstUncommitted(
                () -> service.updateConfig(strategyId, userId, config("400.00")),
                () -> service.updateConfig(strategyId, userId, config("500.00")));

        assertThat(jdbc.queryForList("SELECT version_no FROM trading.strategy_version WHERE strategy_id = ? ORDER BY version_no", Integer.class, strategyId)).containsExactly(1, 2, 3);
        assertThat(strategyStore.findActiveDcaConfig(strategyId)).contains(config("500.00"));
    }

    private static DcaStrategyConfig config(String amount) {
        return dcaConfig(stockDcaRule(KEY, OrderDirection.BUY, amount, OrderType.MOC));
    }
}
