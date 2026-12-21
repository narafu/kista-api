package com.kista.api.finance.adapter.in.web.dto;

import org.jspecify.annotations.Nullable;
import com.kista.api.finance.domain.model.FinanceAccount;
import com.kista.api.finance.domain.model.FinanceAccountCommand;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

// 등록·수정 공용
public record FinanceAccountRequest(
        @Schema(description = "계좌 타입", example = "SECURITIES")
        @NotNull(message = "계좌 타입은 필수입니다.") FinanceAccount.Type accountType,
        @Schema(description = "계좌명 (50자 이내, 앞뒤 공백 제거)", example = "토스증권 일반계좌")
        @NotBlank(message = "계좌명은 필수입니다.") @Size(max = 50, message = "계좌명은 50자 이내여야 합니다.") String name,
        @Schema(description = "계좌번호 (선택, 숫자만, 50자 이내)")
        @Pattern(regexp = "^\\d*$", message = "계좌번호는 숫자만 입력할 수 있습니다.")
        @Size(max = 50, message = "계좌번호는 50자 이내여야 합니다.") // 암호문(AES-GCM Base64)이 컬럼 512자 안에 들도록
        @Nullable String accountNo,
        @Schema(description = "메모 (선택, 255자 이내)")
        @Size(max = 255, message = "메모는 255자 이내여야 합니다.") @Nullable String memo,
        @Schema(description = "기관 (선택, 자유 입력)", example = "토스증권")
        @Size(max = 50, message = "기관은 50자 이내여야 합니다.") @Nullable String institution,
        @Schema(description = "소유자 (선택, 자유 입력)", example = "본인")
        @Size(max = 50, message = "소유자는 50자 이내여야 합니다.") @Nullable String owner
) {
    public FinanceAccountCommand toCommand() {
        // 빈 문자열은 null로 정규화 — 그대로 두면 hash("")가 결정론적이라 계좌번호 미입력 계좌끼리 같은 장부 중복 오탐 발생
        return new FinanceAccountCommand(accountType, name, blankToNull(accountNo), memo,
                blankToNull(institution), blankToNull(owner));
    }

    // 빈 문자열·공백만 입력은 미입력(null)으로 정규화
    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value;
    }
}
