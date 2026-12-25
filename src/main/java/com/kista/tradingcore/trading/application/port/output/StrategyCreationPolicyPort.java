package com.kista.tradingcore.trading.application.port.output;

import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import com.kista.shared.kernel.StrategyType;

import java.util.Optional;
import org.springframework.modulith.NamedInterface;

// 전략 등록 시 타입별 생성 정책(활성화 여부·필드 허용값) 조회 — StrategyCreationService가 소비한다.
// 포트는 필요로 하는 쪽(trading)이 정의하고, 설정을 가진 root ops(RuntimeSettingsService)가 구현한다.
@NamedInterface("api")
public interface StrategyCreationPolicyPort {
    Optional<StrategyCreationSettings> find(StrategyType type);
}
