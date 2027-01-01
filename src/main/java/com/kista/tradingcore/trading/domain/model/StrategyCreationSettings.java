package com.kista.tradingcore.trading.domain.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.kista.shared.kernel.StrategyTicker;
import io.swagger.v3.oas.annotations.media.Schema;
import java.math.BigDecimal;
import java.util.List;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

// 전략별 신규 생성 정책 — admin RuntimeSettings.strategies() 값 타입, trading StrategyKind.resolveCreation이 그대로 소비
@NullMarked
@Schema(name = "RuntimeStrategySettings") // 스키마 이름은 kista-ui 생성 타입 계약
public record StrategyCreationSettings(
        @Schema(description = "신규 전략 생성 허용 여부")
        boolean enabled,
        @Schema(description = "전략 타입별 생성 필드 정책 (적용 안 되는 필드는 생략)")
        Fields fields
) {
    // 적용 안 되는 필드는 null이고 JSON에서 생략한다
    @JsonInclude(JsonInclude.Include.NON_NULL)
    @Schema(name = "FieldResponses")
    public record Fields(
            @Schema(description = "종목 생성 설정 (customizable/allowedValues/defaultValue)")
            @Nullable StrategyFieldSettings<StrategyTicker> ticker,
            @Schema(description = "무한매수 분할 수 생성 설정")
            @Nullable StrategyFieldSettings<Integer> divisionCount,
            @Schema(description = "VR 정기 입출금 방향 생성 설정")
            @Nullable StrategyFieldSettings<RecurringMode> recurringMode,
            @Schema(description = "VR 밴드 폭 생성 설정 (%)")
            @Nullable StrategyFieldSettings<BigDecimal> bandWidth, // StrategyVrDetail.bandWidth와 동일한 BigDecimal 정밀도 유지
            @Schema(description = "VR 롤오버 주기 생성 설정 (주 단위)")
            @Nullable StrategyFieldSettings<Integer> intervalWeeks
    ) {
        public Fields {
            if (recurringMode != null) requireHoldWhenFixed(recurringMode);
        }
    }

    // 필드를 바로 나열하는 생성 — JSON 역직렬화는 정규 생성자를 쓴다
    public StrategyCreationSettings(boolean enabled,
                                    @Nullable StrategyFieldSettings<StrategyTicker> ticker,
                                    @Nullable StrategyFieldSettings<Integer> divisionCount,
                                    @Nullable StrategyFieldSettings<RecurringMode> recurringMode,
                                    @Nullable StrategyFieldSettings<BigDecimal> bandWidth,
                                    @Nullable StrategyFieldSettings<Integer> intervalWeeks) {
        this(enabled, new Fields(ticker, divisionCount, recurringMode, bandWidth, intervalWeeks));
    }

    // recurringMode 고정 정책은 signed recurringAmount의 유일한 무입출금 표현인 HOLD만 허용한다.
    // 관리자 요청 변환도 같은 검사를 불러 거절을 recurringMode 칸에 붙인다
    public static void requireHoldWhenFixed(StrategyFieldSettings<RecurringMode> recurringMode) {
        if (!recurringMode.customizable()
                && (recurringMode.defaultValue() != RecurringMode.HOLD
                || !recurringMode.allowedValues().equals(List.of(RecurringMode.HOLD)))) {
            throw new IllegalArgumentException("변경 불가 recurringMode는 HOLD만 허용하고 기본값으로 가져야 합니다.");
        }
    }

    public @Nullable StrategyFieldSettings<StrategyTicker> ticker() { return fields.ticker(); }

    public @Nullable StrategyFieldSettings<Integer> divisionCount() { return fields.divisionCount(); }

    public @Nullable StrategyFieldSettings<RecurringMode> recurringMode() { return fields.recurringMode(); }

    public @Nullable StrategyFieldSettings<BigDecimal> bandWidth() { return fields.bandWidth(); }

    public @Nullable StrategyFieldSettings<Integer> intervalWeeks() { return fields.intervalWeeks(); }
}
