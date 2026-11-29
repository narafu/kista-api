package com.kista.api.admin.application.service;

import com.kista.api.admin.domain.model.RuntimeSettingsBundle;
import com.kista.tradingcore.trading.application.service.TradingPolicyService;
import lombok.RequiredArgsConstructor;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Service;

// 공개 런타임 설정(메타 번들 GET /api/meta, 로그인 전 화면) 조회 — root 설정과 trading-core 정책을 한 묶음으로 읽는다.
// 정책은 같은 프로세스의 TradingPolicyService를 직접 읽는다(읽기 전용, web에서도 가능).
@Service
@NamedInterface("api") // 공개 런타임 설정 — 메타 번들(api.web MetaController)이 같은 경로로 읽는다
@RequiredArgsConstructor
public class RuntimeConfigService {

    private final RuntimeSettingsService runtimeSettingsService; // root 소유 설정 (DB)
    private final TradingPolicyService tradingPolicyService; // trading-core 소유 정책 (직접 호출)

    // 공개 런타임 설정 조회 — root 설정 + trading-core 정책 묶음
    public RuntimeSettingsBundle getSettings() {
        return new RuntimeSettingsBundle(runtimeSettingsService.load(), tradingPolicyService.getPolicy());
    }
}
