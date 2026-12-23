package com.kista.api.ops.application.service;

import com.kista.api.ops.domain.model.RuntimeSettings;
import lombok.RequiredArgsConstructor;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Service;

// 공개 런타임 설정(메타 번들 GET /api/meta, 로그인 전 화면) 조회 — 읽기 전용, web에서도 가능
@Service
@NamedInterface("api") // 공개 런타임 설정 — 메타 번들(api.app MetaController)이 읽는다
@RequiredArgsConstructor
public class RuntimeConfigService {

    private final RuntimeSettingsService runtimeSettingsService; // 런타임 설정 (DB)

    public RuntimeSettings getSettings() {
        return runtimeSettingsService.load();
    }
}
