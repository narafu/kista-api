package com.kista.shared.platform.page;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KeysetCursorTest {

    @Test
    void roundTrip() {
        String cursor = KeysetCursor.encode("2026-08-01", "abc");
        assertThat(KeysetCursor.<List<String>>decode(cursor, 2, p -> p)).isEqualTo(List.of("2026-08-01", "abc"));
    }

    @Test
    void roundTrip_lastPartWithPipe() {
        String cursor = KeysetCursor.encode("k", "a|b|c");
        assertThat(KeysetCursor.<List<String>>decode(cursor, 2, p -> p)).isEqualTo(List.of("k", "a|b|c"));
    }

    @Test
    void decode_badBase64_throws() {
        assertInvalid("!!!", 2, p -> p.size());
    }

    @Test
    void decode_wrongPartCount_throws() {
        assertInvalid(KeysetCursor.encode("only-one"), 2, p -> p.size());
        assertInvalid("", 2, p -> p.size());
    }

    @Test
    void decode_parserThrows_throws() {
        assertInvalid(KeysetCursor.encode("x", "y"), 2, p -> Integer.parseInt(p.getFirst()));
    }

    private static <T> void assertInvalid(String raw, int parts, java.util.function.Function<List<String>, T> parser) {
        assertThatThrownBy(() -> KeysetCursor.decode(raw, parts, parser))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("커서가 올바르지 않습니다.");
    }
}
