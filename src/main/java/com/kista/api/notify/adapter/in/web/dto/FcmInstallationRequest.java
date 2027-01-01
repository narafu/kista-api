package com.kista.api.notify.adapter.in.web.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

// FID 등록 요청 body
public record FcmInstallationRequest(
        @Schema(description = "Firebase 설치 ID(FID)")
        @NotBlank(message = "FID는 필수입니다.")
        @Size(max = 64, message = "FID는 64자 이하여야 합니다.") String fid,
        @Schema(description = "디바이스 플랫폼", example = "WEB")
        @NotBlank(message = "디바이스 플랫폼은 필수입니다.") String platform) {}
