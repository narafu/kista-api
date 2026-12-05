package com.kista.api.finance.adapter.in.web.dto;

import org.jspecify.annotations.Nullable;
import com.kista.api.finance.domain.model.FinanceGroup;
import com.kista.api.finance.domain.model.FinanceGroupMember;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.UUID;

public record FinanceGroupMemberResponse(
        @Schema(description = "사용자 ID")
        UUID userId,
        @Schema(description = "닉네임")
        @Nullable String nickname,
        @Schema(description = "그룹 내 역할", example = "OWNER")
        FinanceGroup.MemberRole role
) {
    public static FinanceGroupMemberResponse from(FinanceGroupMember m, String nickname) {
        return new FinanceGroupMemberResponse(m.userId(), nickname, m.role());
    }
}
