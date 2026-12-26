package com.kista.api.notify.adapter.out.gateway;

import com.kista.api.notify.adapter.out.persistence.FcmDeviceTokenStore;
import com.kista.shared.support.DataJpaTestBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@Import({PushDeviceAdapter.class, FcmDeviceTokenStore.class})
@Execution(ExecutionMode.SAME_THREAD) // 실 DB
class PushDeviceAdapterTest extends DataJpaTestBase {

    @Autowired PushDeviceAdapter adapter;
    @Autowired FcmDeviceTokenStore store;
    @Autowired JdbcTemplate jdbc;

    @Test
    void 토큰이나_FID가_있는_회원만_돌려준다() {
        UUID byToken = insertUser(), byFid = insertUser(), none = insertUser(), notAsked = insertUser();
        store.save(byToken, "token-" + byToken, "WEB");
        store.saveInstallation(byFid, "fid-1", "WEB", null);
        store.save(notAsked, "token-" + notAsked, "WEB");

        assertThat(adapter.findUserIdsWithDevice(List.of(byToken, byFid, none))).containsExactlyInAnyOrder(byToken, byFid);
        assertThat(adapter.findUserIdsWithDevice(List.of())).isEmpty();
    }

    private UUID insertUser() {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO public.users (id, kakao_id, status, role, notification_channel, created_at, updated_at) "
                + "VALUES (?, ?, 'ACTIVE', 'USER', 'FCM', now(), now())", id, "kakao_" + id);
        return id;
    }
}
