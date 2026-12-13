package com.kista.api.app.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import com.kista.shared.kernel.StrategyCapability;
import com.kista.tradingcore.trading.domain.model.RecurringMode;
import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.TradingPolicySettings;
import com.kista.tradingcore.trading.domain.creation.VrRampInput;
import com.kista.tradingcore.trading.domain.creation.VrRampParams;
import org.jspecify.annotations.Nullable;

import java.util.EnumMap;
import java.util.Map;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record StrategyTypeMeta(
        @Schema(description = "enum name() 값", example = "INFINITE")
        String code,                   // enum name() 값
        @Schema(description = "한국어 표시 이름", example = "무한매수법")
        String label,                  // 한국어 표시 이름 — StrategyType.description이 SSOT
        @Schema(description = "전략 설명")
        String description,            // 전략 설명
        @Schema(description = "사용 가능한 티커 name() 목록 (정렬됨)")
        List<String> availableTickers, // 사용 가능한 티커 name() 목록 (정렬됨)
        @Schema(description = "basePrice 소스가 기준매매표인지 (UI basePrice 분기 SSOT)")
        boolean requiresPrivacyBase,   // basePrice 소스가 기준매매표인지 (UI basePrice 분기 SSOT)
        @Schema(description = "티커 고정 여부 (선택 불가, 단일 티커)")
        boolean tickerFixed,           // 티커 고정 여부 (선택 불가, 단일 티커)
        @Schema(description = "리버스모드 배지 표시 가드")
        boolean supportsReverseMode,   // 리버스모드 배지 표시 가드
        @Schema(description = "투자금 주식 추가 시 매수단가 필수 여부 (false면 비워 두면 현재가로 넣는다)")
        boolean requiresCapitalSharePrice, // 투자금 주식 추가 매수단가 필수 여부 (UI 필수/선택 표시 SSOT)
        @Schema(description = "분할 수 옵션 (빈 목록이면 분할 개념 없음)")
        List<Integer> divisionCounts,  // 분할 수 옵션 — 빈 목록이면 분할 개념 없음
        @Schema(description = "사용자 선택 주문유형 name() 목록 (빈 목록이면 선택 없음)")
        List<String> orderTypes,       // 사용자 선택 주문유형 — DCA만 값
        @Schema(description = "사용자 선택 방향 name() 목록 (빈 목록이면 선택 없음)")
        List<String> directions,       // 사용자 선택 방향 — DCA만 값
        @Schema(description = "DCA 실행 주기 name() 목록")
        List<String> frequencies,      // DCA 실행 주기 옵션
        @Schema(description = "DCA 조건 지표 name() 목록")
        List<String> conditionIndicators, // DCA 조건 지표 옵션
        @Schema(description = "등록 가능 증권사 name() 목록 (빈 목록이면 전체 허용)")
        List<String> supportedBrokers, // 등록 가능 증권사 — 빈 목록이면 전체 허용
        @Schema(description = "신규 전략 생성 허용 여부 (RuntimeConfigService strategies[type].enabled와 같은 값)")
        boolean enabled,               // 신규 전략 생성 허용 여부
        @Schema(description = "생성 필드별 허용값·기본값 (RuntimeConfigService strategies[type].fields와 같은 값)")
        StrategyFieldsMeta fields,     // 생성 필드 정책
        @Schema(description = "VR 램프 기본값표 — 적립 모드(DEPOSIT·HOLD·WITHDRAW)별. VR 외 전략은 생략")
        @Nullable Map<RecurringMode, VrRampParams> vrRampDefaults // VR 전용 램프 기본값표
) {
    // 런타임 정책 없이 쓰는 정적 조립 — 정책은 기본 정책(TradingPolicySettings.defaults)을 쓴다
    public static StrategyTypeMeta from(StrategyType t) {
        return from(t, TradingPolicySettings.defaults().strategy(t));
    }

    public static StrategyTypeMeta from(StrategyType t, StrategyCreationSettings policy) {
        StrategyCapability capability = t.capability();
        List<String> tickers = capability.availableTickers().stream().map(Enum::name).toList();
        return new StrategyTypeMeta(
                t.name(), t.getDescription(), t.getDescription(), tickers,
                capability.requiresPrivacyBase(),
                capability.tickerFixed(),
                capability.supportsReverseMode(),
                capability.requiresCapitalSharePrice(),
                capability.divisionCounts(),
                names(capability.orderTypes()), names(capability.directions()),
                names(capability.frequencies()), names(capability.conditionIndicators()),
                capability.supportedBrokers().stream().map(Enum::name).toList(),
                policy.enabled(), StrategyFieldsMeta.from(policy),
                t == StrategyType.VR ? vrRampTable() : null
        );
    }

    // 적립 모드별 램프 기본값 — VrRampInput.withDefaults 표를 그대로 꺼낸다(값 복제 없음)
    private static Map<RecurringMode, VrRampParams> vrRampTable() {
        Map<RecurringMode, VrRampParams> table = new EnumMap<>(RecurringMode.class);
        for (RecurringMode mode : RecurringMode.values()) {
            table.put(mode, VrRampInput.defaultsFor(mode));
        }
        return table;
    }

    private static List<String> names(List<? extends Enum<?>> values) {
        return values.stream().map(Enum::name).toList();
    }
}
