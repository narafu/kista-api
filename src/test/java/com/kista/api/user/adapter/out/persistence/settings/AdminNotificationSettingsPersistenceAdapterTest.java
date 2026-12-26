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

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import(AdminNotificationSettingsPersistenceAdapter.class)
@Execution(ExecutionMode.SAME_THREAD)
class AdminNotificationSettingsPersistenceAdapterTest extends DataJpaTestBase {

    @Autowired AdminNotificationSettingsPersistenceAdapter adapter;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager em;

    @Test
    void 저장한_값을_그대로_읽고_DB에는_암호문이_있다() {
        UUID admin = insertAdmin();
        AdminNotificationSettings settings = linked(admin).withType(AdminNotificationType.SYSTEM, false);
        save(settings);

        assertThat(adapter.findOrDefault(admin)).isEqualTo(settings);
        assertThat(jdbc.queryForObject("SELECT telegram_bot_token FROM public.admin_notification_settings WHERE user_id = ?",
                String.class, admin)).isNotBlank().doesNotContain("plain-token");
    }

    // 다시 저장해도 행은 하나이고 만든 시각은 그대로다
    @Test
    void 이미_있는_설정은_고친다() {
        UUID admin = insertAdmin();
        save(linked(admin));
        var created = createdAt(admin);

        save(linked(admin).withChannel(NotificationChannel.NONE));

        assertThat(adapter.findOrDefault(admin).channel()).isEqualTo(NotificationChannel.NONE);
        assertThat(createdAt(admin)).isEqualTo(created);
    }

    @Test
    void 활성_관리자만_돌려주고_행이_없으면_기본값이다() {
        UUID withRow = insertAdmin();
        UUID withoutRow = insertAdmin();
        // 설정을 저장한 뒤 관리자 알림 대상이 아니게 된 사람들
        Map<UUID, String> excluded = Map.of(
                insertAdmin(), "status = 'PENDING'",
                insertAdmin(), "role = 'USER'",
                insertAdmin(), "deleted_at = now()",
                insertAdmin(), "signup_pending_at = now()");
        save(linked(withRow));
        excluded.forEach((id, change) -> {
            save(linked(id));
            jdbc.update("UPDATE public.users SET " + change + " WHERE id = ?", id);
        });

        assertThat(adapter.findActiveAdmins())
                .filteredOn(s -> s.userId().equals(withRow) || s.userId().equals(withoutRow) || excluded.containsKey(s.userId()))
                .containsExactlyInAnyOrder(linked(withRow), AdminNotificationSettings.defaultFor(withoutRow));
    }

    // 강등·탈퇴와 겹친 저장이 지운 행을 되살리면 다시 관리자가 됐을 때 옛 봇으로 간다
    @Test
    void 관리자가_아니면_저장하지_않는다() {
        UUID demoted = insertAdmin();
        jdbc.update("UPDATE public.users SET role = 'USER' WHERE id = ?", demoted);

        assertThatThrownBy(() -> save(linked(demoted))).isInstanceOf(IllegalStateException.class);
        assertThat(adapter.findOrDefault(demoted)).isEqualTo(AdminNotificationSettings.defaultFor(demoted));
    }

    @Test
    void 바꾸는_함수는_저장된_값을_받는다() {
        UUID admin = insertAdmin();
        save(linked(admin));

        adapter.update(admin, s -> s.withType(AdminNotificationType.SIGNUP, false));
        em.flush();
        em.clear();

        assertThat(adapter.findOrDefault(admin)).isEqualTo(linked(admin).withType(AdminNotificationType.SIGNUP, false));
    }

    @Test
    void 삭제하면_기본값으로_돌아가고_없는_행_삭제는_무시한다() {
        UUID admin = insertAdmin();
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
        adapter.update(settings.userId(), _ -> settings);
        em.flush();
        em.clear();
    }

    private java.sql.Timestamp createdAt(UUID userId) {
        return jdbc.queryForObject("SELECT created_at FROM public.admin_notification_settings WHERE user_id = ?",
                java.sql.Timestamp.class, userId);
    }

    private UUID insertAdmin() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO public.users (id, kakao_id, nickname, status, role, notification_channel, created_at, updated_at) "
                + "VALUES (?, ?, '관리자', 'ACTIVE', 'ADMIN', 'FCM', now(), now())", id, "kakao-" + id);
        return id;
    }
}
