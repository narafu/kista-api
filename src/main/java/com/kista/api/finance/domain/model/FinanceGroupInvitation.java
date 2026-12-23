package com.kista.api.finance.domain.model;

import java.time.Instant;
import java.util.UUID;
import org.springframework.modulith.NamedInterface;

public record FinanceGroupInvitation(
        UUID id,             // PK
        UUID groupId,        // FK → finance_groups.id
        UUID invitedBy,      // FK → users.id, 초대한 사람
        UUID inviteeUserId,  // FK → users.id, 코드 수락 전에는 null
        String code,         // 공유용 초대 코드 (URL-safe)
        Status status,
        Instant expiresAt,
        Instant createdAt    // DB created_at, 신규 등록 시 null
) {
    @NamedInterface("api")
    public enum Status {
        PENDING("대기"), ACCEPTED("수락"), DECLINED("거절"), EXPIRED("만료");

        private final String label; // 한국어 표시 이름 (메타 번들)

        Status(String label) {
            this.label = label;
        }

        public String getLabel() {
            return label;
        }
    }

    // 응답(수락·거절)이 반영된 사본 — 조건부 UPDATE가 성공한 뒤 돌려줄 값
    public FinanceGroupInvitation respondedBy(Status responded, UUID invitee) {
        return new FinanceGroupInvitation(id, groupId, invitedBy, invitee, code, responded, expiresAt, createdAt);
    }

    // 만료되었거나 이미 처리된 초대 수락/거절 시도 — 컨트롤러에서 409 매핑
    public static class InvalidInvitationStateException extends RuntimeException {
        public InvalidInvitationStateException(String message) {
            super(message);
        }
    }
}
