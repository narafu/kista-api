package com.kista.api.ops.application.service;

import com.kista.api.ops.adapter.out.persistence.settings.RuntimeSettingsStore;
import com.kista.api.ops.domain.model.RuntimeSettings;
import com.kista.api.user.application.event.ApprovalRequirementDisabledEvent;
import com.kista.api.user.application.port.output.ApprovalPolicyPort;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.account.application.port.output.BrokerEnabledPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCreationPolicyPort;
import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// 런타임 설정 한 벌의 트랜잭션 경계 — 승인 판정과 관리자 변경이 같은 행 잠금을 공유한다.
// 설정을 쓰는 모듈(user·account·trading)이 정의한 조회 포트를 같은 행 위에서 구현한다.
@Service
@RequiredArgsConstructor
@Transactional
class RuntimeSettingsService implements ApprovalPolicyPort, BrokerEnabledPort, StrategyCreationPolicyPort {

    private final RuntimeSettingsStore settingsStore; // 런타임 설정 저장소
    private final ApplicationEventPublisher eventPublisher; // 트랜잭션 커밋 후 이벤트 발행용

    // 갱신 결과 — 감사 로그 diff 계산용으로 이전·저장 값을 함께 돌려준다
    record Updated(RuntimeSettings previous, RuntimeSettings saved) {}

    @Transactional(readOnly = true)
    public RuntimeSettings load() {
        return settingsStore.load();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean approvalRequired() {
        return settingsStore.load().approvalRequired();
    }

    @Override
    @Transactional
    public boolean approvalRequiredForUpdate() {
        return settingsStore.loadForUpdate().approvalRequired();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean enabled(Broker broker) {
        return settingsStore.load().brokerEnabled(broker);
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<StrategyCreationSettings> find(StrategyType type) {
        return Optional.ofNullable(settingsStore.load().strategy(type));
    }

    // benchmarksProvided=false면 요청에서 benchmarks가 생략된 것으로 보고 기존 값을 유지한다(문서화된 예외 규칙).
    // 요청 도메인 변환 단계에서 null이 이미 기본값으로 치환되므로 컨트롤러가 전달한 플래그로만 판별 가능하다.
    public Updated update(RuntimeSettings requested, boolean benchmarksProvided) {
        RuntimeSettings previous = settingsStore.loadForUpdate();
        RuntimeSettings effective = benchmarksProvided ? requested : requested.withBenchmarks(previous.benchmarks());
        RuntimeSettings saved = settingsStore.save(effective);
        // 승인 설정을 끄는 순간 PENDING 사용자 일괄 승인이 필요 — admin↔user 빈 순환을 피하려
        // UserService를 직접 호출하지 않고 커밋 후 이벤트로 위임한다(user 모듈이 구독해 처리).
        if (previous.approvalRequired() && !saved.approvalRequired()) {
            eventPublisher.publishEvent(new ApprovalRequirementDisabledEvent());
        }
        return new Updated(previous, saved);
    }
}
