package com.kista.tradingcore.account.application.port.output;

import com.kista.shared.kernel.Broker;
import org.springframework.modulith.NamedInterface;

// 증권사 신규 계좌 등록·연결 테스트 허용 여부 조회 — AccountService.register()/test()가 소비한다.
// 포트는 필요로 하는 쪽(account)이 정의하고, 설정을 가진 root ops(RuntimeSettingsService)가 구현한다.
@NamedInterface("api")
public interface BrokerEnabledPort {
    boolean enabled(Broker broker);
}
