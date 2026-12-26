package com.kista.tradingcore.account.adapter.in.web.dto;

import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.account.domain.model.ApiKeyExpiry;
import com.kista.shared.platform.text.AccountNumberMasker;
import com.kista.shared.kernel.Broker;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

public record AccountResponse(
        @Schema(description = "계좌 고유 ID")
        UUID id,
        @Schema(description = "계좌 별명", example = "내 메인 계좌")
        String nickname,
        @Schema(description = "마스킹된 계좌번호", example = "****0614")
        @Nullable String accountNoMasked,
        @Schema(description = "전체 계좌번호 (본인 계좌, 토글 표시용). 목록에서는 항상 null이고 단건 조회와 등록·수정 응답에만 있다", example = "74420614")
        @Nullable String accountNo,
        @Schema(description = "증권사", example = "TOSS")
        Broker broker,
        @Schema(description = "계좌 기준 통화(증권사 파생)", example = "USD")
        String currency,
        @Schema(description = "증권사 API 키 만료 시각 (토스·메리츠는 +1년·사용자 입력, 그 외 null)")
        @Nullable Instant apiKeyExpiresAt,
        @Schema(description = "API 키 만료 판정 (KST 날짜 기준 — 남은 일수 0 이하 EXPIRED, 30일 이내 EXPIRING, 만료일 없음 NONE)")
        ApiKeyExpiry apiKeyExpiry
) {
    // 목록 항목 — 화면이 가린 번호만 쓰므로 전체 계좌번호를 브라우저까지 내리지 않는다
    public static AccountResponse forList(Account a, LocalDate todayKst) {
        return of(a, null, todayKst);
    }

    // todayKst — 만료 판정 기준일(컨트롤러가 Clock으로 구한 KST 오늘)
    public static AccountResponse from(Account a, LocalDate todayKst) {
        return of(a, a.accountNo(), todayKst);
    }

    // fullAccountNo — 응답에 실을 전체 계좌번호(목록이면 null). 가린 번호는 항상 도메인 값으로 만든다
    private static AccountResponse of(Account a, @Nullable String fullAccountNo, LocalDate todayKst) {
        // accountNo가 이미 전체 표시 형식 — TOSS: "131-01-001931"
        return new AccountResponse(
                a.id(),
                a.nickname(),
                a.accountNo() != null ? AccountNumberMasker.mask(a.accountNo()) : null, // mask(null)은 "****"라 직접 분기
                fullAccountNo,
                a.broker(),
                a.broker().getCurrency().name(),
                a.apiKeyExpiresAt(),
                ApiKeyExpiry.of(a.apiKeyExpiresAt(), todayKst)
        );
    }
}
