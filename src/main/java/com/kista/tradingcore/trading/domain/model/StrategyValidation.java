package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.creation.VrRampParams;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.util.List;

// 등록·수정·VR 재설정 입력의 저장 없는 검증 결과 — 저장 경로와 같은 해석·검증 단계가 던진 첫 거절과 서버 파생값.
// 검증 전용 엔드포인트의 응답으로 그대로 나가 필드를 바꾸면 API가 바뀐다. 중첩 스키마 이름은 다른 FieldError·Warning 레코드와 겹치지 않게 명시한다
@Schema(name = "StrategyValidationResponse")
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record StrategyValidation(
        @Schema(description = "거절 사유 (통과면 빈 목록, 첫 거절에서 멈춰 최대 1개). 실제 요청이 400·409로 돌려주는 detail과 같은 문장")
        List<FieldError> fieldErrors,
        @Schema(description = "저장은 되지만 알릴 경고 (없으면 빈 목록)")
        List<Warning> warnings,
        @Schema(description = "서버가 채우는 기본값·파생값 (알 수 없는 값은 null)")
        Derived derived
) {
    // 거절 하나 — field는 요청 JSON 필드 이름, 여러 필드에 걸친 거절은 null
    @Schema(name = "StrategyValidationFieldError")
    public record FieldError(
            @Schema(description = "요청 JSON 필드 이름 (여러 필드에 걸친 거절은 null)", example = "scheduledStartDate")
            @Nullable String field,
            @Schema(description = "한국어 거절 문장")
            String detail
    ) {

        // 저장 경로가 던진 거절을 필드에 귀속한다 — 종목 중복(409)은 ticker
        public static FieldError of(RuntimeException e) {
            String field = switch (e) {
                case FieldRejectedException f -> f.field();
                case DuplicateStrategyTickerException d -> "ticker";
                default -> null;
            };
            return new FieldError(field, e.getMessage());
        }
    }

    @Schema(name = "StrategyValidationWarning")
    public record Warning(
            @Schema(description = "경고 코드 (라벨은 메타 strategyValidationWarningCodes)", example = "AVAILABLE_CASH_EXCEEDED")
            Code code,
            @Schema(description = "한국어 안내 문장")
            String detail
    ) {}

    @Getter
    @RequiredArgsConstructor
    public enum Code {
        AVAILABLE_CASH_EXCEEDED("가용 예수금 초과"); // 입력 예수금이 계좌 미배정 현금보다 큼 — 등록은 막지 않는다

        private final String label; // 한국어 표시 이름 (메타 번들)
    }

    // 서버 파생값 — 등록은 해석된 런타임 기본값·시드 미리보기, VR은 램프 실효값·인출식 필요 자산, 수정은 최소 시드
    @Schema(name = "StrategyValidationDerived")
    public record Derived(
            @Schema(description = "해석된 종목 (등록)") @Nullable StrategyTicker ticker,
            @Schema(description = "해석된 분할 수 (등록)") @Nullable Integer divisionCount, // VR·DCA는 저장 기본값
            @Schema(description = "VR 해석된 적립 방향") @Nullable RecurringMode recurringMode,
            @Schema(description = "VR 해석된 밴드 폭") @Nullable BigDecimal bandWidth,
            @Schema(description = "VR 해석된 리밸런싱 주기") @Nullable Integer intervalWeeks,
            @Schema(description = "VR 램프 실효값 (등록=모드별 기본값, 재설정=현재 버전 상속 반영)") @Nullable VrRampParams ramp,
            @Schema(description = "VR 인출식 필요 최소 자산 (인출식 아니면 null)") @Nullable BigDecimal requiredWithdrawalAssets,
            @Schema(description = "시드 미리보기 기준가 (등록)") @Nullable BigDecimal basePrice,
            @Schema(description = "최소 필요 투자금 (등록 시드 미리보기, 수정은 INFINITE 시드 수정 기준)") @Nullable BigDecimal minSeed,
            @Schema(description = "시드 미리보기 계산 불가 사유", example = "NO_PRIVACY_BASE") @Nullable String skipReason,
            @Schema(description = "가용 예수금(계좌 미배정 현금, 모의계좌·조회 실패면 null)") @Nullable BigDecimal availableCash
    ) {
        public static final Derived EMPTY = new Derived(null, null, null, null, null, null, null, null, null, null, null);
    }

    // 입력 예수금이 가용 예수금을 넘으면 경고 — 등록은 차단하지 않는다(StrategyCreationService 종목 중복 검사 주석). 둘 중 하나라도 모르면 경고 없음
    public static List<Warning> depositWarnings(@Nullable BigDecimal initialDeposit, @Nullable BigDecimal availableCash, Currency currency) {
        if (initialDeposit == null || availableCash == null || initialDeposit.compareTo(availableCash) <= 0) {
            return List.of();
        }
        // 계좌 통화 표기(Currency.display)
        return List.of(new Warning(Code.AVAILABLE_CASH_EXCEEDED,
                "입력 예수금이 가용 예수금 %s보다 큽니다. 계좌 예수금이 부족하면 매수 주문이 거절될 수 있습니다."
                        .formatted(currency.display(availableCash))));
    }
}
