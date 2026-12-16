package com.kista.api.ops.adapter.in.web.dto;

import org.jspecify.annotations.Nullable;
import com.kista.api.ops.domain.model.AccountSummaryResponse;
import com.kista.api.user.domain.model.UserSummary;
import com.kista.api.ops.domain.model.StrategyResponse;
import com.kista.shared.platform.text.AccountNumberMasker;
import com.kista.tradingcore.trading.domain.model.AccountLedger;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.UUID;

// 관리자 계좌 목록 응답 DTO — 소유자 닉네임 + 마스킹된 계좌번호 포함
public record AdminAccountResponse(
        @Schema(description = "계좌 고유 ID")
        UUID id,
        @Schema(description = "소유자 사용자 ID")
        UUID userId,
        @Schema(description = "소유자 닉네임")
        @Nullable String ownerNickname,   // User.nickname
        @Schema(description = "계좌 별칭")
        String nickname,        // Account.nickname
        @Schema(description = "마스킹된 계좌번호", example = "****1234")
        @Nullable String accountNoMasked, // "****1234"
        @Schema(description = "브로커 코드", example = "TOSS")
        @Nullable String broker,          // Broker.name()
        @Schema(description = "계좌에 등록된 전략 목록")
        List<AdminStrategyResponse> strategies,
        @Schema(description = "원장 합계 (예수금·평가금) — 계좌 목록 조회에서만 채우고 그 외 응답은 null")
        @Nullable AdminAccountLedgerResponse ledger
) {
    public static AdminAccountResponse from(AccountSummaryResponse a, UserSummary user, List<StrategyResponse> strategies) {
        return of(a, user, strategies.stream().map(AdminStrategyResponse::from).toList(), null);
    }

    // 원장 포함 — 전략별 원장은 ledger.strategies()에서 전략 ID로 찾는다
    public static AdminAccountResponse from(AccountSummaryResponse a, UserSummary user, List<StrategyResponse> strategies,
                                            AccountLedger ledger) {
        List<AdminStrategyResponse> withLedger = strategies.stream()
                .map(s -> {
                    AccountLedger.StrategyLedger sl = ledger.strategies().get(s.id());
                    return AdminStrategyResponse.from(s, sl == null ? null : AdminStrategyLedgerResponse.from(sl));
                })
                .toList();
        return of(a, user, withLedger, AdminAccountLedgerResponse.from(ledger));
    }

    private static AdminAccountResponse of(AccountSummaryResponse a, UserSummary user, List<AdminStrategyResponse> strategies,
                                           @Nullable AdminAccountLedgerResponse ledger) {
        String ownerNickname = user != null ? user.nickname() : "(알 수 없음)";
        return new AdminAccountResponse(
                a.id(), a.userId(), ownerNickname, a.nickname(), a.accountNo() == null ? null : AccountNumberMasker.mask(a.accountNo()),
                a.broker() != null ? a.broker().name() : null,
                strategies, ledger);
    }
}
