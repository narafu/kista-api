package com.kista.api.notify.adapter.out.persistence;

import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.UuidGenerator;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "fcm_installations", schema = "public")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class FcmInstallationEntity {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7) // 시간순 UUID v7 — 인덱스 끝에 append
    @Column(columnDefinition = "UUID")
    private UUID id;

    @Column(name = "user_id", nullable = false, columnDefinition = "UUID")
    private UUID userId;

    @Column(nullable = false, unique = true, length = 64)
    private String fid; // Firebase 설치 ID — 기기(브라우저)마다 하나

    @Column(nullable = false, length = 10)
    private String platform; // WEB | ANDROID | IOS

    @Column(name = "created_at", insertable = false, updatable = false)
    private Instant createdAt;
}
