package com.kista.api.admin.adapter.in.web;

import com.kista.api.admin.adapter.in.web.dto.AdminSettingsRequest;
import com.kista.api.admin.adapter.in.web.dto.RuntimeSettingsResponse;
import com.kista.api.admin.application.service.AdminSettingsService;
import com.kista.api.admin.domain.model.RuntimeSettingsBundle;
import com.kista.shared.platform.role.EngineEndpoint;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@Tag(name = "Admin", description = "관리자 API")
@RestController
@RequestMapping("/api/admin/settings")
@EngineEndpoint // PUT이 trading 정책 쓰기에 닿는다 — worker
@RequiredArgsConstructor
public class AdminSettingsController {

    private final AdminSettingsService adminSettingsService; // 관리자 설정 조회·갱신 유스케이스

    @Operation(summary = "런타임 설정 조회", description = "auth/brokers/strategies 전체 런타임 설정을 조회합니다.")
    @GetMapping
    public ResponseEntity<RuntimeSettingsResponse> getSettings() {
        return noStore(RuntimeSettingsResponse.from(adminSettingsService.getSettings()));
    }

    @Operation(summary = "런타임 설정 갱신", description = "요청 전체(auth/brokers/strategies)를 검증한 뒤 한 번에 교체합니다. 부분 갱신은 지원하지 않습니다.")
    @PutMapping
    public ResponseEntity<RuntimeSettingsResponse> updateSettings(
            @AuthenticationPrincipal UUID adminId,
            @RequestBody @Valid AdminSettingsRequest request) {
        // 요청에 빠진 증권사 키는 현재 정책 값을 유지한다 — 신규 증권사를 모르는 구 관리자 화면 호환
        // 요청 전체를 도메인 설정으로 검증한 뒤 단일 갱신 유스케이스를 호출한다.
        // benchmarks 생략 여부는 DTO 단계에서만 판별 가능 — toDomain() 변환 시 null이 기본값으로 치환되기 전에 확인한다.
        RuntimeSettingsBundle requested = request.toDomain(adminSettingsService.getSettings().tradingPolicy().brokers());
        return noStore(RuntimeSettingsResponse.from(
                adminSettingsService.updateSettings(adminId, requested, request.benchmarks() != null)));
    }

    private ResponseEntity<RuntimeSettingsResponse> noStore(RuntimeSettingsResponse response) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(response);
    }
}
