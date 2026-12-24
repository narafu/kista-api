package com.kista.api.user.domain.auth;


import java.time.Duration;
import java.util.UUID;
import com.kista.api.user.domain.model.ConsentRequirement;
import com.kista.api.user.domain.model.UserRole;
import org.jspecify.annotations.Nullable;
import com.kista.api.user.domain.model.UserStatus;

// TokenService.refresh() 반환 타입 — 컨트롤러가 AT 발급 + RT 쿠키 설정에 사용
public record TokenRefreshResult(UUID userId, UserRole userRole, UserStatus userStatus,
                                 @Nullable ConsentRequirement consent, String newRawRefreshToken,
                                 Duration refreshTokenRemaining) {} // refreshTokenRemaining: 새 RT의 남은 수명 — 쿠키 maxAge
