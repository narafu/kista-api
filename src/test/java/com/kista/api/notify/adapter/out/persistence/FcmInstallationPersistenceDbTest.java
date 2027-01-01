package com.kista.api.notify.adapter.out.persistence;

import com.kista.shared.support.DataJpaTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Import(FcmDeviceTokenPersistenceAdapter.class)
@Execution(ExecutionMode.SAME_THREAD) // 실 DB
class FcmInstallationPersistenceDbTest extends DataJpaTestBase {

    @Autowired FcmDeviceTokenPersistenceAdapter adapter;
    @Autowired JdbcTemplate jdbcTemplate;

    private final UUID userA = UUID.randomUUID();
    private final UUID userB = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        for (UUID id : new UUID[]{userA, userB}) {
            jdbcTemplate.update("INSERT INTO public.users (id, kakao_id, status, role, notification_channel, created_at, updated_at) VALUES (?, ?, 'ACTIVE', 'USER', 'FCM', now(), now())",
                    id, "kakao_" + id);
        }
    }

    @Test
    void 같은_FID를_다시_등록하면_행이_늘지_않고_소유자가_바뀐다() {
        adapter.saveInstallation(userA, "fid-1", "web");
        adapter.saveInstallation(userA, "fid-1", "WEB");
        assertThat(adapter.findFidsByUserId(userA)).containsExactly("fid-1");

        adapter.saveInstallation(userB, "fid-1", "WEB");

        assertThat(adapter.findFidsByUserId(userA)).isEmpty();
        assertThat(adapter.findFidsByUserId(userB)).containsExactly("fid-1");
    }

    @Test
    void 탈퇴_삭제는_그_사용자의_FID만_지운다() {
        adapter.saveInstallation(userA, "fid-1", "WEB");
        adapter.saveInstallation(userB, "fid-2", "WEB");

        adapter.deleteAllByUserId(userA);

        assertThat(adapter.findFidsByUserId(userA)).isEmpty();
        assertThat(adapter.findFidsByUserId(userB)).containsExactly("fid-2");
    }
}
