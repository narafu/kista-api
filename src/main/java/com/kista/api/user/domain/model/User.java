package com.kista.api.user.domain.model;

import com.kista.shared.kernel.NotificationChannel;
import lombok.With;
import org.jspecify.annotations.Nullable;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.modulith.NamedInterface;

public record User(
        UUID id,                        // 카카오 OAuth UID (앱에서 할당)
        String kakaoId,                 // 카카오 고유 ID
        @With String nickname,          // 카카오 닉네임
        UserStatus status,              // 계정 상태
        @With UserRole role,            // 사용자 권한 (USER / ADMIN)
        String telegramBotToken,        // 전체 계좌 텔레그램 봇 토큰 (AES-256 암호화 저장, null 가능)
        String telegramChatId,          // 전체 계좌 텔레그램 Chat ID (null 가능)
        String telegramBotUsername,     // 텔레그램 봇 username (저장 시 getMe로 취득, 평문, null 가능)
        Instant lastReappliedAt,        // nullable — 마지막 reapply()/reject() 호출 시점 (쿨다운 기준)
        @With NotificationChannel notificationChannel, // 알림 수단
        @Nullable Instant signupPendingAt // 약관 동의 전 신규 가입 시각 — null이면 가입 신청을 마친 회원
) {
    public static final NotificationChannel DEFAULT_CHANNEL = NotificationChannel.FCM; // 신규 유저 기본값 — 로그인 시 UI가 푸시 등록을 안내한다
    public static final Duration PENDING_REAPPLY_COOLDOWN = Duration.ofHours(1);   // PENDING 상태 재신청 쿨다운
    public static final Duration REJECTED_REAPPLY_COOLDOWN = Duration.ofHours(24); // REJECTED 상태 재신청 쿨다운

    // 재신청 쿨다운 미경과 시 발생 — ProblemDetailExceptionHandler에서 429(Retry-After) 매핑
    public static class CooldownException extends RuntimeException {
        private final Instant retryAfter; // 재신청 가능 시각

        public CooldownException(Instant retryAfter) {
            super("재신청 대기 중입니다. 잠시 후 다시 시도해주세요.");
            this.retryAfter = retryAfter;
        }

        public Instant getRetryAfter() { return retryAfter; }
    }

    // 이미 ACTIVE인 사용자 재승인 시 발생 — ProblemDetailExceptionHandler에서 409 매핑
    @NamedInterface("api")
    public static class AlreadyActiveException extends IllegalStateException {
        public AlreadyActiveException() {
            super("이미 승인된 사용자입니다.");
        }
    }

    // 약관 동의 전이라 가입 신청이 끝나지 않은 신규
    public boolean signupPending() {
        return signupPendingAt != null;
    }

    // 가입 신청을 마쳤는지 — 승인·반려·재신청이 먼저 확인한다
    public void requireSignupComplete() {
        if (signupPending()) throw new SignupIncompleteException();
    }

    // 승인 — PENDING·REJECTED만 ACTIVE로 전환, 이미 ACTIVE면 AlreadyActiveException
    public User approve() {
        requireSignupComplete();
        if (status == UserStatus.ACTIVE) throw new AlreadyActiveException();
        return withStatus(UserStatus.ACTIVE);
    }

    // 텔레그램 봇 토큰 + Chat ID가 모두 설정된 경우에만 true
    public boolean hasTelegramBot() {
        return telegramBotToken != null && !telegramBotToken.isBlank() && telegramChatId != null;
    }

    // 상태만 교체 — 나머지 필드 보존
    public User withStatus(UserStatus newStatus) {
        return new User(id, kakaoId, nickname, newStatus, role,
                telegramBotToken, telegramChatId, telegramBotUsername,
                lastReappliedAt, notificationChannel, signupPendingAt);
    }

    // 상태 + lastReappliedAt 동시 교체 (reject/reapply 용)
    public User withStatus(UserStatus newStatus, Instant newLastReappliedAt) {
        return new User(id, kakaoId, nickname, newStatus, role,
                telegramBotToken, telegramChatId, telegramBotUsername,
                newLastReappliedAt, notificationChannel, signupPendingAt);
    }

    // 거절 — 승인 대기(PENDING)만 REJECTED로 전환하고 24h 재신청 카운트다운을 시작한다.
    // 승인된 사용자(관리자 포함)를 거절로 바꾸는 경로는 없다(관리자 화면도 승인 대기 행에만 거절 버튼을 둔다)
    public User reject(Instant now) {
        requireSignupComplete();
        if (status != UserStatus.PENDING) throw new IllegalStateException("승인 대기 중인 사용자만 거절할 수 있습니다.");
        return withStatus(UserStatus.REJECTED, now);
    }

    // 텔레그램 설정 교체
    public User withTelegram(String botToken, String chatId, String botUsername) {
        return new User(id, kakaoId, nickname, status, role,
                botToken, chatId, botUsername, lastReappliedAt, notificationChannel, signupPendingAt);
    }

    // 재신청 쿨다운 해제 시각 — 쿨다운이 걸려 있으면 그 시각, 지났거나 적용 대상이 아니면 null (reapply 판정·/me 노출 공용)
    // 승인 불필요 전환 직후 남은 PENDING은 쿨다운 없이 즉시 재신청 가능하다
    public @Nullable Instant reapplyAvailableAt(boolean approvalRequired, Instant now) {
        Duration cooldown = switch (status) {
            case PENDING -> approvalRequired ? PENDING_REAPPLY_COOLDOWN : null;
            case REJECTED -> REJECTED_REAPPLY_COOLDOWN;
            default -> null;
        };
        if (cooldown == null || lastReappliedAt == null) return null;
        Instant availableAt = lastReappliedAt.plus(cooldown);
        return now.isBefore(availableAt) ? availableAt : null;
    }

    // 쿨다운 미경과 시 CooldownException — reapply()가 호출
    public void requireReapplyAllowed(boolean approvalRequired, Instant now) {
        Instant availableAt = reapplyAvailableAt(approvalRequired, now);
        if (availableAt != null) throw new CooldownException(availableAt);
    }
}
