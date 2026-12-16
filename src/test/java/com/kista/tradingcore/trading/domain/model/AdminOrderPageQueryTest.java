package com.kista.tradingcore.trading.domain.model;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AdminOrderPageQueryTest {

    @Test
    void 커서_값은_둘_다_있거나_둘_다_없어야_한다() {
        assertThatCode(() -> new AdminOrderPageQuery(new AdminOrderFilter(null, null, null, null, null, null, null), null, null, 10)).doesNotThrowAnyException();
        assertThatCode(() -> new AdminOrderPageQuery(new AdminOrderFilter(null, null, null, null, null, null, null), LocalDate.of(2026, 1, 1), UUID.randomUUID(), 10))
                .doesNotThrowAnyException();
        // 반쪽 커서는 SQL null 바인딩 대신 400(IAE)
        assertThatThrownBy(() -> new AdminOrderPageQuery(new AdminOrderFilter(null, null, null, null, null, null, null), LocalDate.of(2026, 1, 1), null, 10))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new AdminOrderPageQuery(new AdminOrderFilter(null, null, null, null, null, null, null), null, UUID.randomUUID(), 10))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
