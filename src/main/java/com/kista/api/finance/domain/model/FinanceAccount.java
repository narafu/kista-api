package com.kista.api.finance.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.time.Instant;
import java.util.UUID;
import org.springframework.modulith.NamedInterface;

public record FinanceAccount(
        UUID id,             // PK
        UUID groupId,        // FK → finance_groups.id, null이면 개인 계좌
        UUID userId,         // FK → users.id, 소유자
        Type accountType,
        String name,         // 계좌명 (예: 토스증권 일반계좌)
        String accountNo,    // 계좌번호(복호화된 값), null 허용
        String memo,         // null 허용
        String institution,  // 기관(자유 입력), null 허용
        String owner,        // 소유자(자유 입력), null 허용
        Instant createdAt    // DB created_at, 신규 등록 시 null
) implements GroupShareable<FinanceAccount> {
    @Override
    public String kindLabel() {
        return "계좌";
    }

    @Override
    public FinanceAccount withGroupId(UUID groupId) {
        return new FinanceAccount(id, groupId, userId, accountType, name, accountNo, memo, institution, owner, createdAt);
    }

    // 수정: 식별자·소유(id·groupId·userId)와 createdAt은 그대로 두고 커맨드의 입력 필드만 바꾼 사본
    public FinanceAccount with(FinanceAccountCommand command) {
        return new FinanceAccount(id, groupId, userId, command.accountType(), command.name(), command.accountNo(),
                command.memo(), command.institution(), command.owner(), createdAt);
    }

    @Getter
    @RequiredArgsConstructor
    @NamedInterface("api")
    public enum Type {
        SECURITIES("증권사"),
        BANK("은행"),
        INSURANCE("보험"),
        EXCHANGE("거래소");

        private final String label;
    }

    // 계좌 삭제 요청 시 매핑된 자산 기록이 남아있으면 차단 — 먼저 자산 기록의 계좌를 미지정으로 바꿔야 한다.
    public static class LinkedAssetSnapshotsException extends RuntimeException {
        public LinkedAssetSnapshotsException() {
            super("이 계좌에 매핑된 자산 기록이 있어 삭제할 수 없습니다. 먼저 자산 기록의 계좌 매핑을 해제해주세요");
        }
    }

    // 같은 장부(개인 장부 또는 그룹 장부) 안 계좌번호 중복(L14, HMAC-SHA256 해시 기반 partial unique index 2개).
    // 문구에 계좌번호를 싣지 않는다 — 다른 장부의 번호 존재를 알리지 않고, 응답·로그에 번호가 남지 않게
    public static class DuplicateAccountNoException extends RuntimeException {
        public DuplicateAccountNoException() {
            super("이 장부에 이미 등록된 계좌번호입니다.");
        }
    }
}
