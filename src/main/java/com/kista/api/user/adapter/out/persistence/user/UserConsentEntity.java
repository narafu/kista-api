package com.kista.api.user.adapter.out.persistence.user;

import com.kista.api.user.domain.model.ConsentItem;
import com.kista.api.user.domain.model.UserConsent;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.UuidGenerator;

import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "user_consents", schema = "public")
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class UserConsentEntity {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7) // 시간순 UUID v7
    private UUID id;

    @Column(name = "user_id", nullable = false)
    private UUID userId; // 동의한 회원

    @Column(name = "terms_version", nullable = false, length = 20)
    private String termsVersion; // 약관 버전 (application.yml terms.versions)

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ConsentItem item; // 동의 항목

    @Column(name = "agreed_at", nullable = false)
    private Instant agreedAt; // 동의 시각

    static UserConsentEntity fromModel(UserConsent consent) {
        UserConsentEntity e = new UserConsentEntity();
        e.userId = consent.userId();
        e.termsVersion = consent.termsVersion();
        e.item = consent.item();
        e.agreedAt = consent.agreedAt();
        return e;
    }

    UserConsent toModel() {
        return new UserConsent(userId, termsVersion, item, agreedAt);
    }
}
