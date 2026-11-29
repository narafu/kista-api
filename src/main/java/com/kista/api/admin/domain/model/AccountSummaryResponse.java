package com.kista.api.admin.domain.model;

import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.account.domain.model.Account;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.UUID;

// 계좌 요약 — appKey/secretKey(복호화된 브로커 자격증명)·brokerAccountCode는 의도적으로 싣지 않는 narrowing
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다
public record AccountSummaryResponse(
        UUID id,           // PK
        UUID userId,       // FK -> users.id
        String nickname,   // 계좌 별칭 (사용자 지정)
        @Nullable String accountNo,  // 계좌번호 (복호화된 원본, 마스킹 전)
        Broker broker,     // 증권사
        Instant createdAt  // DB created_at
) {
    // Account → 요약 — 자격증명 필드는 옮기지 않는다
    public static AccountSummaryResponse from(Account a) {
        return new AccountSummaryResponse(a.id(), a.userId(), a.nickname(), a.accountNo(), a.broker(), a.createdAt());
    }
}
