package com.kista.api.notify.adapter.in.web;

import com.kista.api.notify.adapter.in.web.dto.FcmInstallationRequest;
import com.kista.api.notify.application.port.output.FcmDeviceTokenPort;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@Tag(name = "FCM", description = "푸시 알림 기기 등록 관리")
@RestController
@RequestMapping("/api/fcm")
@RequiredArgsConstructor
public class FcmController {

    private final FcmDeviceTokenPort fcmDeviceTokenPort;

    // FID(Firebase 설치 ID) 등록 (WEB | ANDROID | IOS)
    @Operation(summary = "FID 등록", description = "body: {\"fid\": \"...\", \"platform\": \"WEB\"}")
    @ApiResponse(responseCode = "204", description = "등록 성공")
    @PostMapping("/installations")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void registerInstallation(@AuthenticationPrincipal UUID userId,
                                     @Valid @RequestBody FcmInstallationRequest body) {
        fcmDeviceTokenPort.saveInstallation(userId, body.fid(), body.platform());
    }

    // FID 삭제
    @Operation(summary = "FID 삭제", description = "로그아웃 또는 알림 비활성화 시 호출")
    @ApiResponse(responseCode = "204", description = "삭제 성공")
    @DeleteMapping("/installations/{fid}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unregisterInstallation(@AuthenticationPrincipal UUID userId,
                                       @PathVariable String fid) {
        fcmDeviceTokenPort.deleteInstallation(userId, fid);
    }
}
