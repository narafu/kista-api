package com.kista.api.user.adapter.out.persistence.user;

import com.kista.shared.platform.crypto.AesStringConverter;
import com.kista.shared.platform.persistence.BaseAuditEntity;
import com.kista.api.user.domain.model.User;
import com.kista.shared.kernel.NotificationChannel;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.SQLRestriction;

import java.time.Instant;
import java.util.UUID;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;

@Entity
@Table(name = "users", schema = "public")
@SQLRestriction("deleted_at IS NULL")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class UserEntity extends BaseAuditEntity {

    @Id
    @Column(columnDefinition = "UUID")
    private UUID id; // 카카오 OAuth UID — DB가 아닌 앱에서 할당

    @Column(name = "kakao_id", nullable = false, length = 50)
    private String kakaoId; // 유니크 제약은 DB의 uq_users_kakao_id_active(활성 row 한정 partial index)가 담당

    @Column(length = 100)
    private String nickname;

    @Convert(converter = AesStringConverter.class)
    @Column(length = 512)
    private String email; // 평문 보유 — DB에는 AES-256 암호문 저장(컨버터), 이메일 동의 안 하면 null

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private UserStatus status;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private UserRole role; // 사용자 권한 (USER / ADMIN)

    @Convert(converter = AesStringConverter.class)
    @Column(name = "telegram_bot_token", length = 512)
    private String telegramBotToken; // 평문 보유 — DB에는 AES-256 암호문 저장(컨버터)

    @Column(name = "telegram_chat_id", length = 50)
    private String telegramChatId;

    @Column(name = "telegram_bot_username", length = 64)
    private String telegramBotUsername; // 평문 저장 (공개 정보)

    @Column(name = "last_reapplied_at")
    private Instant lastReappliedAt; // nullable — 쿨다운 기준 시각

    @Enumerated(EnumType.STRING)
    @Column(name = "notification_channel", nullable = false, length = 20)
    private NotificationChannel notificationChannel; // 알림 수단 (기본: FCM(User.DEFAULT_CHANNEL))

    @Column(name = "last_accessed_at", updatable = false)
    private Instant lastAccessedAt; // 마지막 로그인·토큰 갱신 시각(없으면 null) — save()가 덮어쓰지 않게 막고 updateLastAccessedAt만 바꾼다

    @Column(name = "deleted_at")
    private Instant deletedAt; // null이면 활성, non-null이면 소프트 삭제됨

    static UserEntity fromModel(User user) {
        UserEntity e = new UserEntity();
        e.id = user.id();
        e.kakaoId = user.kakaoId();
        e.nickname = user.nickname();
        e.email = user.email();
        e.status = user.status();
        e.role = user.role();
        e.telegramBotToken = user.telegramBotToken();
        e.telegramChatId = user.telegramChatId();
        e.telegramBotUsername = user.telegramBotUsername();
        e.lastReappliedAt = user.lastReappliedAt();
        e.notificationChannel = user.notificationChannel();
        return e;
    }

    User toModel() {
        return new User(id, kakaoId, nickname, email, status, role,
                telegramBotToken, telegramChatId, telegramBotUsername, lastReappliedAt,
                notificationChannel);
    }
}
