package com.kista.api.ops.application.service;

import com.kista.api.ops.adapter.out.persistence.settings.RuntimeSettingsStore;
import com.kista.api.ops.domain.model.BenchmarkFieldSettings;
import com.kista.api.ops.domain.model.BenchmarkSettings;
import com.kista.api.benchmark.domain.model.EtfBenchmarkSymbol;
import com.kista.api.ops.domain.model.RuntimeSettings;
import com.kista.api.user.application.event.ApprovalRequirementDisabledEvent;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import static com.kista.api.ops.domain.model.RuntimeSettingsFixtures.withApproval;
import static com.kista.api.ops.domain.model.RuntimeSettingsFixtures.withBroker;

@ExtendWith(MockitoExtension.class)
class RuntimeSettingsServiceTest {

    @Mock RuntimeSettingsStore settingsStore; // 설정 저장소 대역
    @Mock ApplicationEventPublisher eventPublisher; // 커밋 후 이벤트 발행 대역

    private RuntimeSettingsService service; // 테스트 대상

    @BeforeEach
    void setUp() {
        service = new RuntimeSettingsService(settingsStore, eventPublisher);
    }

    @Test
    void load_returnsCurrentSettings() {
        RuntimeSettings settings = RuntimeSettings.defaults();
        when(settingsStore.load()).thenReturn(settings);

        assertThat(service.load()).isEqualTo(settings);
    }

    @Test
    void update_whenApprovalTurnsOff_savesOnceAndPublishesApprovalDisabledEvent() {
        RuntimeSettings previous = RuntimeSettings.defaults();
        RuntimeSettings updated = withApproval(previous, false);
        when(settingsStore.loadForUpdate()).thenReturn(previous);
        when(settingsStore.save(updated)).thenReturn(updated);

        RuntimeSettingsService.Updated result = service.update(updated, true);

        assertThat(result.previous()).isEqualTo(previous);
        assertThat(result.saved()).isEqualTo(updated);
        verify(settingsStore, times(1)).save(updated);
        verify(eventPublisher).publishEvent(any(ApprovalRequirementDisabledEvent.class));
    }

    @Test
    void update_whenBenchmarksOmitted_keepsPreviousBenchmarks() {
        BenchmarkSettings customBenchmarks = new BenchmarkSettings(
                new BenchmarkFieldSettings<>(List.of(EtfBenchmarkSymbol.IBIT, EtfBenchmarkSymbol.ETHA), EtfBenchmarkSymbol.IBIT));
        RuntimeSettings previous = RuntimeSettings.defaults().withBenchmarks(customBenchmarks);
        // 요청 DTO에 benchmarks가 없었던 상황을 재현 — toDomain()이 이미 null을 defaults()로 치환한 상태
        RuntimeSettings requested = withApproval(RuntimeSettings.defaults(), false);
        RuntimeSettings expectedSaved = withApproval(previous, false);
        when(settingsStore.loadForUpdate()).thenReturn(previous);
        when(settingsStore.save(expectedSaved)).thenReturn(expectedSaved);

        RuntimeSettingsService.Updated result = service.update(requested, false);

        assertThat(result.saved().benchmarks()).isEqualTo(customBenchmarks);
        verify(settingsStore).save(expectedSaved);
        verify(settingsStore, never()).save(requested);
    }

    @Test
    void approvalRequiredForUpdate_delegatesToLoadForUpdate() {
        when(settingsStore.loadForUpdate()).thenReturn(RuntimeSettings.defaults());

        assertThat(service.approvalRequiredForUpdate()).isTrue();
        verify(settingsStore).loadForUpdate();
    }

    @Test
    void update_whenApprovalRemainsOff_doesNotPublishEvent() {
        RuntimeSettings disabled = withApproval(RuntimeSettings.defaults(), false);
        when(settingsStore.loadForUpdate()).thenReturn(disabled);
        when(settingsStore.save(disabled)).thenReturn(disabled);

        service.update(disabled, true);

        verifyNoInteractions(eventPublisher);
    }

    @Test
    @DisplayName("enabled는 저장된 증권사 설정을 그대로 반환한다 — account BrokerEnabledPort 구현")
    void enabled_readsStoredBrokerSettings() {
        when(settingsStore.load()).thenReturn(withBroker(RuntimeSettings.defaults(), Broker.TOSS, false));

        assertThat(service.enabled(Broker.TOSS)).isFalse();
        assertThat(service.enabled(Broker.MOCK)).isTrue();
    }

    @Test
    @DisplayName("find는 전략 타입별 생성 정책을 반환한다 — trading StrategyCreationPolicyPort 구현")
    void find_returnsStoredStrategySettings() {
        when(settingsStore.load()).thenReturn(RuntimeSettings.defaults());

        assertThat(service.find(StrategyType.INFINITE)).contains(RuntimeSettings.defaults().strategy(StrategyType.INFINITE));
    }
}
