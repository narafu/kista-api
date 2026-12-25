package com.kista.api.ops.adapter.out.persistence.audit;

import com.kista.shared.support.FixedClockTestConfig;
import com.kista.api.ops.domain.model.AppErrorLog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.springframework.transaction.PlatformTransactionManager;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AppErrorLogPersistenceAdapterTest {

    @Mock AppErrorLogJpaRepository repo;
    @Mock PlatformTransactionManager txManager; // TransactionTemplate이 getTransaction/commit만 호출 — mock으로 충분
    AppErrorLogPersistenceAdapter adapter;

    @BeforeEach
    void setUp() {
        adapter = new AppErrorLogPersistenceAdapter(repo, txManager, FixedClockTestConfig.FIXED, null);
    }

    @Test
    void save_clientError_stores_entity_without_exception() {
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        ArgumentCaptor<AppErrorLogEntity> captor = ArgumentCaptor.forClass(AppErrorLogEntity.class);

        adapter.save("TypeError", "cannot read property", "at foo()\nat bar()", java.util.Map.of("pathname", "/login"));

        verify(repo).save(captor.capture());
        AppErrorLogEntity saved = captor.getValue();
        assertThat(saved.getErrorType()).isEqualTo("TypeError");
        assertThat(saved.getMessage()).isEqualTo("cannot read property");
        assertThat(saved.getStackTrace()).isEqualTo("at foo()\nat bar()");
        assertThat(saved.getContext()).containsEntry("pathname", "/login");
    }

    @Test
    void save_clientErrorOverload_swallowsRepoFailure() {
        // 이 메서드는 저장 실패해도 예외를 던지지 않는다는 계약(호출부 4곳에서 이관된 격리 책임) 검증
        doThrow(new RuntimeException("db down")).when(repo).save(any());

        assertThatCode(() -> adapter.save("TypeError", "cannot read property", "at foo()", java.util.Map.of("pathname", "/login")))
                .doesNotThrowAnyException();
    }

    @Test
    void resolve_alreadyResolved_throwsNotFound_withoutOverwrite() {
        java.util.UUID id = java.util.UUID.randomUUID();
        Instant resolvedAt = Instant.parse("2026-01-01T00:00:00Z");
        AppErrorLogEntity entity = new AppErrorLogEntity(id, "T", "m", "s", Map.of(), resolvedAt);
        when(repo.findById(id)).thenReturn(java.util.Optional.of(entity));

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> adapter.resolve(id))
                .isInstanceOf(java.util.NoSuchElementException.class);
        assertThat(entity.getResolvedAt()).isEqualTo(resolvedAt);
    }

    @Test
    void save_redactsTokensInMessageStackTraceAndContext() {
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        String jwt = "eyJhbGciOiJFUzI1NiJ9.eyJzdWIiOiJ1c2VyIn0.c2lnbmF0dXJl-_x";
        String botToken = "1234567890:AAExampleExampleExampleExampleExam-_";
        java.util.HashMap<String, String> context = new java.util.HashMap<>();
        context.put("url", "/callback?token=" + jwt + "&next=/home");
        context.put("empty", null);

        adapter.save("AuthError", "Authorization: Bearer opaque-token_value.1234567890== 거절",
                "at a(" + jwt + ")\nI/O error on GET https://api.telegram.org/bot" + botToken + "/getMe", context);

        ArgumentCaptor<AppErrorLogEntity> captor = ArgumentCaptor.forClass(AppErrorLogEntity.class);
        verify(repo).save(captor.capture());
        AppErrorLogEntity saved = captor.getValue();
        assertThat(saved.getMessage()).isEqualTo("Authorization: Bearer *** 거절");
        assertThat(saved.getStackTrace()).isEqualTo("at a(***)\nI/O error on GET https://api.telegram.org/bot***/getMe");
        assertThat(saved.getContext()).containsEntry("url", "/callback?token=***&next=/home").containsEntry("empty", null);
    }

    @Test
    void save_keepsOrdinaryTextAboutTokens() {
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));

        adapter.save("AuthError", "Bearer token expired at com.kista.api.user.JwtAuthFilter.doFilter", null, null);

        ArgumentCaptor<AppErrorLogEntity> captor = ArgumentCaptor.forClass(AppErrorLogEntity.class);
        verify(repo).save(captor.capture());
        assertThat(captor.getValue().getMessage()).isEqualTo("Bearer token expired at com.kista.api.user.JwtAuthFilter.doFilter");
        assertThat(captor.getValue().getStackTrace()).isNull();
    }
}
