package com.kista.tradingcore.broker;

import com.kista.shared.support.DataJpaTestBase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.assertj.core.api.Assertions.assertThat;

// 증권사 토큰은 메모리 캐시(MeritzTokenCache·TossTokenCache)에만 둔다 — 옛 저장 테이블은 trading V36에서 지웠다
@DisplayName("trading.broker_tokens는 없다")
class BrokerTokensSchemaTest extends DataJpaTestBase {

    @Autowired
    JdbcTemplate jdbcTemplate;

    @Test
    void brokerTokensTable_isDropped() {
        assertThat(jdbcTemplate.queryForList("""
                SELECT table_name FROM information_schema.tables
                WHERE table_schema = 'trading' AND table_name = 'broker_tokens'
                """, String.class)).isEmpty();
    }
}
