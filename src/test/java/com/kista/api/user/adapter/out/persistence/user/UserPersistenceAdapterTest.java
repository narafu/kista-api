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
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// telegramBotToken은 AesStringConverter가 암호화 — 컬럼 원문은 평문이 아니고 어댑터로 읽으면 평문이 복원된다
@Import({UserPersistenceAdapter.class})
@Execution(ExecutionMode.SAME_THREAD)
class UserPersistenceAdapterTest extends DataJpaTestBase {

    @Autowired UserPersistenceAdapter adapter;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;

    private User user(String token) {
        return new User(UUID.randomUUID(), "kakao-" + UUID.randomUUID(), "닉네임", UserStatus.ACTIVE, UserRole.USER,
                token, "chat-1", "bot-username", null, NotificationChannel.TELEGRAM, null);
    }

    @Test
    void tokenEncryptedAtRestAndDecryptedOnRead() {
        User saved = adapter.save(user("plain-bot-token"));
        em.flush();
        em.clear();

        var raw = jdbc.queryForMap("SELECT telegram_bot_token FROM users WHERE id = ?", saved.id());
        assertThat(raw.get("telegram_bot_token").toString()).isNotEqualTo("plain-bot-token");

        User found = adapter.findById(saved.id()).orElseThrow();
        assertThat(found.telegramBotToken()).isEqualTo("plain-bot-token");
    }

    @Test
    void nullTokenRoundTripAsNull() {
        User saved = adapter.save(user(null));
        em.flush();
        em.clear();

        assertThat(adapter.findById(saved.id()).orElseThrow().telegramBotToken()).isNull();
        assertThat(jdbc.queryForObject("SELECT telegram_bot_token FROM users WHERE id = ?", String.class, saved.id())).isNull();
    }

    // DB 오류 메시지는 로그로 나간다 — 어느 제약인지는 알 수 있어야 하고 카카오 ID는 없어야 한다(application.yml logServerErrorDetail)
    @Test
    void duplicateKakaoId_errorMessageHasConstraintNameButNotValue() {
        insertUser("kakao-secret-dup", null);

        assertThatThrownBy(() -> insertUser("kakao-secret-dup", null))
                .rootCause()
                .hasMessageContaining("uq_users_kakao_id_active")
                .hasMessageNotContaining("kakao-secret-dup");
    }

    // 탈퇴한 지 기준일이 지났고 아직 비식별화하지 않은 사용자만 고른다
    @Test
    void findWithdrawnBefore_onlyExpiredAndNotYetAnonymized() {
        Instant now = Instant.now();
        UUID expired = insertUser("k-31", now.minus(31, ChronoUnit.DAYS));
        UUID recent = insertUser("k-29", now.minus(29, ChronoUnit.DAYS));
        UUID active = insertUser("k-active", null);
        UUID anonymized = insertUser("k-done", now.minus(40, ChronoUnit.DAYS));
        adapter.anonymizeWithdrawn(anonymized);

        assertThat(adapter.findWithdrawnBefore(now.minus(30, ChronoUnit.DAYS)))
                .contains(expired).doesNotContain(recent, active, anonymized);
    }

    // 개인정보 컬럼이 모두 비고, 같은 카카오 계정은 다시 가입할 수 있다. 활성 사용자는 id를 넘겨도 바뀌지 않는다
    @Test
    void anonymizeWithdrawn_clearsPersonalDataAndAllowsRejoin() {
        User saved = adapter.save(user("token"));
        em.flush();
        adapter.anonymizeWithdrawn(saved.id());
        assertThat(jdbc.queryForObject("SELECT kakao_id FROM users WHERE id = ?", String.class, saved.id())).isEqualTo(saved.kakaoId());

        adapter.delete(saved.id());
        adapter.anonymizeWithdrawn(saved.id());
        em.clear();

        var raw = jdbc.queryForMap("SELECT kakao_id, nickname, telegram_bot_token, telegram_chat_id, telegram_bot_username FROM users WHERE id = ?", saved.id());
        assertThat(raw.remove("kakao_id")).isEqualTo("deleted:" + saved.id());
        assertThat(raw.values()).containsOnlyNulls();

        insertUser(saved.kakaoId(), null);
        assertThat(adapter.findByKakaoId(saved.kakaoId())).isPresent();
    }

    private UUID insertUser(String kakaoId, Instant deletedAt) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO users (id, kakao_id, status, role, created_at, updated_at, deleted_at) VALUES (?, ?, 'ACTIVE', 'USER', now(), now(), ?)",
                id, kakaoId, deletedAt == null ? null : Timestamp.from(deletedAt));
        return id;
    }

    // 탈퇴한 사용자의 이메일·텔레그램 연결 정보는 남길 이유가 없다. 삭제 행은 @SQLRestriction에 가려져 SQL로 읽는다
    @Test
    void deleteClearsEmailAndTelegram() {
        User saved = adapter.save(user("user@example.com", "plain-bot-token"));
        em.flush();

        adapter.delete(saved.id());

        var raw = jdbc.queryForMap("SELECT email, telegram_bot_token, telegram_chat_id, telegram_bot_username FROM users WHERE id = ?", saved.id());
        assertThat(raw.values()).containsOnlyNulls();
        assertThat(jdbc.queryForObject("SELECT deleted_at IS NOT NULL FROM users WHERE id = ?", Boolean.class, saved.id())).isTrue();
    }
}
