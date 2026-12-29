package com.kista.api.user.adapter.out.persistence.user;

import com.kista.shared.support.DataJpaTestBase;
import com.kista.api.user.domain.model.User;
import com.kista.shared.kernel.NotificationChannel;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import jakarta.persistence.EntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// telegramBotToken·email은 AesStringConverter가 암호화 — 컬럼 원문은 평문이 아니고 어댑터로 읽으면 평문이 복원된다
@Import({UserPersistenceAdapter.class})
@Execution(ExecutionMode.SAME_THREAD)
class UserPersistenceAdapterTest extends DataJpaTestBase {

    @Autowired UserPersistenceAdapter adapter;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;

    private User user(String email, String token) {
        return new User(UUID.randomUUID(), "kakao-" + UUID.randomUUID(), "닉네임", email, UserStatus.ACTIVE, UserRole.USER,
                token, "chat-1", "bot-username", null, NotificationChannel.TELEGRAM);
    }

    @Test
    void emailAndTokenEncryptedAtRestAndDecryptedOnRead() {
        User saved = adapter.save(user("user@example.com", "plain-bot-token"));
        em.flush();
        em.clear();

        var raw = jdbc.queryForMap("SELECT email, telegram_bot_token FROM users WHERE id = ?", saved.id());
        assertThat(raw.get("email").toString()).isNotEqualTo("user@example.com");
        assertThat(raw.get("telegram_bot_token").toString()).isNotEqualTo("plain-bot-token");

        User found = adapter.findById(saved.id()).orElseThrow();
        assertThat(found.email()).isEqualTo("user@example.com");
        assertThat(found.telegramBotToken()).isEqualTo("plain-bot-token");
    }

    @Test
    void nullEmailAndTokenRoundTripAsNull() {
        User saved = adapter.save(user(null, null));
        em.flush();
        em.clear();

        assertThat(adapter.findById(saved.id()).orElseThrow().email()).isNull();
        assertThat(jdbc.queryForObject("SELECT email FROM users WHERE id = ?", String.class, saved.id())).isNull();
    }

    // 접속 기록은 그 열만 바꾸고, 이후 프로필 저장은 접속 시각을 지우지 않는다
    @Test
    void recordAccessChangesOnlyThatColumnAndSurvivesSave() {
        User saved = adapter.save(user("user@example.com", "plain-bot-token"));
        em.flush();
        jdbc.update("UPDATE users SET updated_at = '2020-01-01T00:00:00Z' WHERE id = ?", saved.id()); // 갱신되면 드러나게 과거로
        var before = jdbc.queryForMap("SELECT * FROM users WHERE id = ?", saved.id());
        assertThat(before.get("last_accessed_at")).isNull();
        Instant at = Instant.parse("2026-12-30T01:02:03Z");

        adapter.recordAccess(saved.id(), at);

        var after = jdbc.queryForMap("SELECT * FROM users WHERE id = ?", saved.id());
        assertThat(after.remove("last_accessed_at")).isEqualTo(Timestamp.from(at));
        before.remove("last_accessed_at");
        assertThat(after).isEqualTo(before);

        em.clear();
        adapter.save(saved.withNickname("새 닉네임"));
        em.flush();
        var row = jdbc.queryForMap("SELECT nickname, last_accessed_at FROM users WHERE id = ?", saved.id());
        assertThat(row).containsEntry("nickname", "새 닉네임").containsEntry("last_accessed_at", Timestamp.from(at));
    }

    // 갱신과 탈퇴가 겹쳐 탈퇴 뒤에 기록이 와도 남기지 않는다
    @Test
    void recordAccessIgnoresWithdrawnUser() {
        User saved = adapter.save(user(null, null));
        em.flush();
        adapter.delete(saved.id());

        adapter.recordAccess(saved.id(), Instant.parse("2026-12-30T01:02:03Z"));

        assertThat(jdbc.queryForObject("SELECT last_accessed_at FROM users WHERE id = ?", Timestamp.class, saved.id())).isNull();
    }

    // 탈퇴한 사용자의 이메일·텔레그램 연결 정보·접속 시각은 남길 이유가 없다. 삭제 행은 @SQLRestriction에 가려져 SQL로 읽는다
    @Test
    void deleteClearsEmailTelegramAndLastAccess() {
        User saved = adapter.save(user("user@example.com", "plain-bot-token"));
        em.flush();
        adapter.recordAccess(saved.id(), Instant.parse("2026-12-30T01:02:03Z"));

        adapter.delete(saved.id());

        var raw = jdbc.queryForMap("SELECT email, telegram_bot_token, telegram_chat_id, telegram_bot_username, last_accessed_at FROM users WHERE id = ?", saved.id());
        assertThat(raw.values()).containsOnlyNulls();
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM users WHERE id = ?", Boolean.class, saved.id())).isTrue();
    }
}
