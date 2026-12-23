package com.kista.api.notify.adapter.in.web.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;

// FID 등록 요청 body
public record FcmInstallationRequest(
        @Schema(description = "Firebase 설치 ID(FID)")
        @NotBlank(message = "FID는 필수입니다.")
        @Size(max = 64, message = "FID는 64자 이하여야 합니다.") String fid,
        @Schema(description = "디바이스 플랫폼", example = "WEB")
        @NotBlank(message = "디바이스 플랫폼은 필수입니다.") String platform,
        @Schema(description = "이 기기가 전에 등록한 FCM 토큰. 보내면 삭제해 알림이 두 번 가지 않게 한다")
        @Nullable String replacedToken) {}
