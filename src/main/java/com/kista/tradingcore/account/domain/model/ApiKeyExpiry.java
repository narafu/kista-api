package com.kista.tradingcore.account.domain.model;

import com.kista.shared.platform.time.TimeZones;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import org.springframework.modulith.NamedInterface;

// 증권사 API 키 만료 판정 SSOT — 계좌 응답 apiKeyExpiry와 만료 알림 스케쥴러가 같이 쓴다. 날짜는 KST 기준. 응답으로 그대로 나가 필드를 바꾸면 API가 바뀐다
@Schema(name = "ApiKeyExpiryResponse")
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record ApiKeyExpiry(
        @Schema(description = "만료 상태", example = "EXPIRING")
        Status status,
        @Schema(description = "만료일 (KST, 만료일 없으면 null)", example = "2026-12-01")
        @Nullable LocalDate expiresOn,
        @Schema(description = "오늘(KST)부터 만료일까지 남은 일수 (0=오늘 만료, 음수=지남, 만료일 없으면 null)", example = "6")
        @Nullable Integer daysLeft
) {
    static final int EXPIRING_DAYS = 30; // 만료 임박 기준 — 만료 알림(D-30)과 같은 값

    @Getter
    @RequiredArgsConstructor
    @NamedInterface("api")
    public enum Status {
        OK("정상"),                       // 30일 넘게 남음
        EXPIRING("API 키 만료 임박"),      // 1~30일 남음
        EXPIRED("API 키 재등록 필요"),     // 남은 일수 0 이하
        NONE("만료일 없음");               // 만료일 정보 없음

        private final String label; // 한국어 표시 이름 (메타 번들)
    }

    public static ApiKeyExpiry of(@Nullable Instant expiresAt, LocalDate todayKst) {
        if (expiresAt == null) return new ApiKeyExpiry(Status.NONE, null, null);
        LocalDate expiresOn = expiresAt.atZone(TimeZones.KST).toLocalDate();
        int daysLeft = (int) ChronoUnit.DAYS.between(todayKst, expiresOn);
        Status status = daysLeft <= 0 ? Status.EXPIRED : daysLeft <= EXPIRING_DAYS ? Status.EXPIRING : Status.OK;
        return new ApiKeyExpiry(status, expiresOn, daysLeft);
    }
}
