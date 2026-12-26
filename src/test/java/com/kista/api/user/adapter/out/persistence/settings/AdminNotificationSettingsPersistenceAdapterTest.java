package com.kista.api.user.adapter.out.persistence.settings;

import com.kista.api.user.domain.model.AdminNotificationSettings;
import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.NotificationChannel;
import com.kista.shared.support.DataJpaTestBase;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Import(AdminNotificationSettingsPersistenceAdapter.class)
@Execution(ExecutionMode.SAME_THREAD)
class AdminNotificationSettingsPersistenceAdapterTest extends DataJpaTestBase {

    @Autowired AdminNotificationSettingsPersistenceAdapter adapter;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;

    @Test
    void 저장한_값을_그대로_읽고_DB에는_암호문이_있다() {
        UUID admin = insertUser("ADMIN", "ACTIVE", false);
        AdminNotificationSettings settings = linked(admin).withType(AdminNotificationType.SYSTEM, false);
        save(settings);

        assertThat(adapter.findOrDefault(admin)).isEqualTo(settings);
        assertThat(jdbc.queryForObject("SELECT telegram_bot_token FROM public.admin_notification_settings WHERE user_id = ?",
                String.class, admin)).isNotBlank().doesNotContain("plain-token");
    }

    // 다시 저장해도 행은 하나이고 만든 시각은 그대로다
    @Test
    void 이미_있는_설정은_고친다() {
        UUID admin = insertUser("ADMIN", "ACTIVE", false);
        save(linked(admin));
        var created = createdAt(admin);

        save(linked(admin).withChannel(NotificationChannel.NONE));

        assertThat(adapter.findOrDefault(admin).channel()).isEqualTo(NotificationChannel.NONE);
        assertThat(createdAt(admin)).isEqualTo(created);
    }

    @Test
    void 활성_관리자만_돌려주고_행이_없으면_기본값이다() {
        UUID withRow = insertUser("ADMIN", "ACTIVE", false);
        UUID withoutRow = insertUser("ADMIN", "ACTIVE", false);
        UUID pending = insertUser("ADMIN", "PENDING", false);
        UUID normal = insertUser("USER", "ACTIVE", false);
        UUID withdrawn = insertUser("ADMIN", "ACTIVE", true);
        List.of(withRow, pending, normal, withdrawn).forEach(id -> save(linked(id)));

        assertThat(adapter.findActiveAdmins())
                .filteredOn(s -> List.of(withRow, withoutRow, pending, normal, withdrawn).contains(s.userId()))
                .containsExactlyInAnyOrder(linked(withRow), AdminNotificationSettings.defaultFor(withoutRow));
    }

    @Test
    void 삭제하면_기본값으로_돌아가고_없는_행_삭제는_무시한다() {
        UUID admin = insertUser("ADMIN", "ACTIVE", false);
        save(linked(admin));

        adapter.deleteByUserId(admin);
        adapter.deleteByUserId(admin);
        em.flush();
        em.clear();

        assertThat(adapter.findOrDefault(admin)).isEqualTo(AdminNotificationSettings.defaultFor(admin));
    }

    private static AdminNotificationSettings linked(UUID userId) {
        return AdminNotificationSettings.defaultFor(userId).withTelegram("plain-token", "chat-1", "admin_bot");
    }

    private void save(AdminNotificationSettings settings) {
        adapter.save(settings);
        em.flush();
        em.clear();
    }

    private java.sql.Timestamp createdAt(UUID userId) {
        return jdbc.queryForObject("SELECT created_at FROM public.admin_notification_settings WHERE user_id = ?",
                java.sql.Timestamp.class, userId);
    }

    private UUID insertUser(String role, String status, boolean withdrawn) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO public.users (id, kakao_id, nickname, status, role, notification_channel, created_at, updated_at, deleted_at) "
                + "VALUES (?, ?, '관리자', ?, ?, 'FCM', now(), now(), " + (withdrawn ? "now()" : "NULL") + ")", id, "kakao-" + id, status, role);
        return id;
    }
}
