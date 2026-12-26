package com.kista.tradingcore.account.adapter.out.persistence;

import com.kista.shared.platform.crypto.AccountNoHasher;
import com.kista.shared.platform.crypto.AesCryptoService;
import com.kista.shared.support.DataJpaTestBase;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.Base64;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.anAccount;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 저장된 암호문을 하나도 풀지 못하는 키면 기동을 막는다
@Import({AccountPersistenceAdapter.class, AccountNoHasher.class, AesKeyStartupCheck.class})
@Execution(ExecutionMode.SAME_THREAD)
class AesKeyStartupCheckTest extends DataJpaTestBase {

    @Autowired AccountPersistenceAdapter adapter;
    @Autowired AesKeyStartupCheck check;
    @Autowired EntityManager em;
    @Autowired JdbcTemplate jdbc;

    private final AesCryptoService otherKey = new AesCryptoService(Base64.getEncoder().encodeToString(new byte[32]));

    @BeforeEach
    void setUp() {
        jdbc.update("UPDATE trading.accounts SET deleted_at = now() WHERE deleted_at IS NULL"); // 남은 행의 영향을 없앤다(롤백됨)
    }

    private UUID saveAccount(String accountNo) {
        UUID id = adapter.save(anAccount().id(null).accountNo(accountNo).build()).id();
        em.flush();
        return id;
    }

    @Test
    void passesWithoutAccounts() {
        assertThatCode(check::afterSingletonsInstantiated).doesNotThrowAnyException();
    }

    @Test
    void failsWhenNoStoredValueCanBeDecrypted() {
        saveAccount("111-01");

        assertThatCode(check::afterSingletonsInstantiated).doesNotThrowAnyException();
        assertThatThrownBy(() -> new AesKeyStartupCheck(jdbc, otherKey).afterSingletonsInstantiated())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("AES_ENCRYPTION_KEY");
    }

    // 손상된 행 하나 때문에 서비스 전체가 뜨지 못하면 안 된다
    @Test
    void passesWhenOnlySomeRowsAreBroken() {
        UUID broken = saveAccount("111-01");
        saveAccount("222-01");
        jdbc.update("UPDATE trading.accounts SET app_key = ? WHERE id = ?", otherKey.encrypt("x"), broken);

        assertThatCode(check::afterSingletonsInstantiated).doesNotThrowAnyException();
    }
}
