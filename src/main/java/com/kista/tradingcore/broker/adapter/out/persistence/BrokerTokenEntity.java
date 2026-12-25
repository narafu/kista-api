package com.kista.tradingcore.broker.adapter.out.persistence;

import com.kista.shared.platform.persistence.BaseAuditEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.OffsetDateTime;
import java.util.UUID;

// broker 토큰 캐시(현재 메리츠 사용) — 계좌별 액세스 토큰과 만료 시각
@Entity
@Table(name = "broker_tokens", schema = "trading")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class BrokerTokenEntity extends BaseAuditEntity {

    @Id
    @Column(name = "account_id")
    private UUID accountId; // 계좌별 PK (멀티계좌 독립 토큰 관리)

    @Convert(converter = BrokerTokenConverter.class)
    @Column(name = "access_token", nullable = false, columnDefinition = "TEXT")
    private String accessToken; // AES 암호문으로 저장 — 풀지 못하는 행은 null로 읽힌다

    @Column(name = "expires_at", nullable = false)
    private OffsetDateTime expiresAt;

    BrokerTokenEntity(UUID accountId, String accessToken, OffsetDateTime expiresAt) {
        this.accountId = accountId;
        this.accessToken = accessToken;
        this.expiresAt = expiresAt;
    }

    // 증권사가 거절한 토큰을 지난 만료 시각으로 바꿔 다음 조회가 재발급하게 한다
    void invalidate(String invalidatedToken, OffsetDateTime invalidatedAt) {
        this.accessToken = invalidatedToken;
        this.expiresAt = invalidatedAt;
    }
}
