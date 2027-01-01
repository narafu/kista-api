package com.kista.api.notify.adapter.out.persistence;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class FcmDeviceTokenPersistenceAdapterTest {

    @Mock FcmInstallationJpaRepository installationRepository;

    FcmDeviceTokenPersistenceAdapter adapter;

    @BeforeEach
    void setUp() {
        adapter = new FcmDeviceTokenPersistenceAdapter(installationRepository);
    }

    @Test
    void saveInstallation_normalizesPlatformAndDelegatesToUpsert() {
        UUID userId = UUID.randomUUID();

        adapter.saveInstallation(userId, "fid-1", " web ");

        // 신규 행 PK는 어댑터가 UUID v7로 만들어 넘긴다 (native upsert라 JPA 생성기를 못 탄다)
        verify(installationRepository).upsert(argThat(id -> id.version() == 7), eq(userId), eq("fid-1"), eq("WEB"));
    }

    @Test
    void saveInstallation_invalidPlatform_throws() {
        assertThatThrownBy(() -> adapter.saveInstallation(UUID.randomUUID(), "fid-1", "desktop"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("허용값: WEB, ANDROID, IOS");
        verifyNoInteractions(installationRepository);
    }
}
