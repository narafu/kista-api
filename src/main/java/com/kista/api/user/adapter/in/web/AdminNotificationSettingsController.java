package com.kista.api.user.adapter.in.web;

import com.kista.api.user.adapter.in.web.dto.AdminNotificationSettingsResponse;
import com.kista.api.user.adapter.in.web.dto.NotificationChannelRequest;
import com.kista.api.user.adapter.in.web.dto.NotificationTypeEnabledRequest;
import com.kista.api.user.adapter.in.web.dto.TelegramUpdateRequest;
import com.kista.api.user.application.service.AdminNotificationSettingsService;
import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.NotificationChannel;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@Tag(name = "관리자 알림 설정", description = "로그인한 관리자 본인의 관리자 알림 수단·봇·종류")
@RestController
@RequestMapping("/api/admin/notification-settings")
@RequiredArgsConstructor
public class AdminNotificationSettingsController {

    private final AdminNotificationSettingsService adminNotificationSettingsService;

    @Operation(summary = "관리자 알림 설정 조회", description = "봇 토큰과 채팅 ID는 싣지 않습니다.")
    @ApiResponse(responseCode = "200", description = "조회 성공")
    @GetMapping
    public ResponseEntity<AdminNotificationSettingsResponse> getAdminNotificationSettings(@AuthenticationPrincipal UUID adminId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(AdminNotificationSettingsResponse.from(
                adminNotificationSettingsService.get(adminId), adminNotificationSettingsService.noReachableAdmin()));
    }

    @Operation(summary = "관리자 알림 텔레그램 연결", description = "봇 토큰을 확인해 암호화 저장하고 알림 수단에 텔레그램을 더합니다.")
    @ApiResponse(responseCode = "204", description = "저장 성공")
    @ApiResponse(responseCode = "400", description = "유효하지 않은 Bot Token")
    @PutMapping("/telegram")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateAdminTelegram(@AuthenticationPrincipal UUID adminId, @Valid @RequestBody TelegramUpdateRequest body) {
        adminNotificationSettingsService.updateTelegram(adminId, body.botToken(), body.chatId());
    }

    @Operation(summary = "관리자 알림 텔레그램 해제", description = "저장된 봇을 지우고 알림 수단에서 텔레그램을 뺍니다.")
    @ApiResponse(responseCode = "204", description = "해제 성공")
    @DeleteMapping("/telegram")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeAdminTelegram(@AuthenticationPrincipal UUID adminId) {
        adminNotificationSettingsService.removeTelegram(adminId);
    }

    @Operation(summary = "관리자 알림 수단 변경", description = "NONE / TELEGRAM / FCM / ALL 중 선택. 봇을 연결하지 않고 텔레그램을 고르면 거절합니다.")
    @ApiResponse(responseCode = "204", description = "변경 성공")
    @ApiResponse(responseCode = "400", description = "알 수 없는 수단이거나 봇이 연결되지 않음")
    @PatchMapping("/channel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateAdminNotificationChannel(@AuthenticationPrincipal UUID adminId, @Valid @RequestBody NotificationChannelRequest body) {
        NotificationChannel channel = NotificationChannel.tryParse(body.channel())
                .orElseThrow(() -> new IllegalArgumentException("알 수 없는 알림 채널입니다."));
        adminNotificationSettingsService.updateChannel(adminId, channel);
    }

    @Operation(summary = "관리자 알림 종류 on/off", description = "종류 코드는 메타 번들의 adminNotificationTypes를 따릅니다.")
    @ApiResponse(responseCode = "204", description = "변경 성공")
    @ApiResponse(responseCode = "400", description = "알 수 없는 종류")
    @PatchMapping("/types/{type}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateAdminNotificationType(@AuthenticationPrincipal UUID adminId, @PathVariable String type,
                                            @Valid @RequestBody NotificationTypeEnabledRequest body) {
        AdminNotificationType notificationType = AdminNotificationType.tryParse(type)
                .orElseThrow(() -> new IllegalArgumentException("알 수 없는 관리자 알림 종류입니다."));
        adminNotificationSettingsService.updateType(adminId, notificationType, body.enabled());
    }
}
