package com.kista.api.user.adapter.in.web.dto;

import com.kista.api.user.domain.model.ConsentItem;
import com.kista.api.user.domain.model.ConsentKind;
import com.kista.api.user.domain.model.ConsentRequirement;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;

@Schema(description = "지금 받아야 할 약관 동의")
public record ConsentResponse(
        @Schema(description = "SIGNUP: 동의해야 가입 신청이 끝나는 신규(바로 차단), EXISTING: 기존 회원(dueAt까지 허용)", example = "EXISTING")
        ConsentKind kind,
        @Schema(description = "동의할 약관 버전", example = "2027-03-01")
        String version,
        @Schema(description = "이 회원이 모두 동의해야 하는 항목")
        List<ConsentItem> items,
        @Schema(description = "동의 기한 — 지나면 일부 기능만 쓸 수 있다. SIGNUP은 null")
        @Nullable Instant dueAt
) {
    public static @Nullable ConsentResponse from(@Nullable ConsentRequirement requirement) {
        return requirement == null ? null
                : new ConsentResponse(requirement.kind(), requirement.version(), requirement.items(), requirement.dueAt());
    }
}
