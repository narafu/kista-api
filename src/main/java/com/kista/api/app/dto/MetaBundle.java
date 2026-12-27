package com.kista.api.app.dto;

import com.kista.tradingcore.stats.domain.backtest.DcaCashFlowMode;
import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.Map;

public record MetaBundle(
        @Schema(description = "전략 타입 목록")
        List<StrategyTypeMeta> strategyTypes,  // 전략 타입 목록
        @Schema(description = "티커 목록")
        List<TickerMeta> tickers,              // 티커 목록
        @Schema(description = "증권사 목록")
        List<BrokerMeta> brokers,               // 증권사 목록
        @Schema(description = "전략 상태 목록")
        List<EnumMeta> strategyStatuses,       // 전략 상태 목록
        @Schema(description = "자산군 목록")
        List<EnumMeta> assetClasses,           // 자산군 목록
        @Schema(description = "시장 목록")
        List<EnumMeta> markets,                // 시장 목록
        @Schema(description = "재무 계좌 유형 목록")
        List<EnumMeta> financeAccountTypes,    // 재무 계좌 유형 목록
        @Schema(description = "재무 카테고리 유형 목록")
        List<EnumMeta> financeCategoryTypes,   // 재무 카테고리 유형 목록
        @Schema(description = "주문 유형 목록")
        List<EnumMeta> orderTypes,             // 주문 유형 목록 (상수 순서 = UI 필터 순서)
        @Schema(description = "주문 방향 목록")
        List<EnumMeta> orderDirections,        // 주문 방향 목록
        @Schema(description = "주문 상태 목록")
        List<EnumMeta> orderStatuses,          // 주문 상태 목록
        @Schema(description = "주문 접수 시점 목록")
        List<EnumMeta> orderTimings,           // 주문 접수 시점 목록
        @Schema(description = "DCA 실행 주기 목록")
        List<EnumMeta> dcaFrequencies,         // DCA 실행 주기 목록
        @Schema(description = "DCA 조건 연산자 목록")
        List<EnumMeta> dcaOperators,           // DCA 조건 연산자 목록
        @Schema(description = "DCA 회차 미주문 사유 목록")
        List<EnumMeta> dcaSkipReasons,         // DCA 미주문 사유 목록
        @Schema(description = "DCA 회차 판정 상태 목록")
        List<EnumMeta> dcaExecutionStatuses,   // DCA 회차 판정 상태 목록 (주문됨·건너뜀)
        @Schema(description = "DCA 규칙 규모 유형 목록")
        List<EnumMeta> dcaSizingTypes,         // DCA 규모 유형 목록 (고정 금액·보유 비율)
        @Schema(description = "DCA 규칙 부족 정책 목록")
        List<EnumMeta> dcaShortfallPolicies,   // DCA 가용 부족 정책 목록
        @Schema(description = "DCA 백테스트 현금 흐름 방식 목록")
        List<EnumMeta> dcaCashFlowModes,       // DCA 백테스트 현금 흐름 방식 목록 (시작 예수금만·회차마다 입금)
        @Schema(description = "DCA 백테스트 현금 흐름 방식 기본값 — 요청에서 cashFlowMode를 생략하면 서버가 쓰는 값")
        DcaCashFlowMode dcaCashFlowModeDefault, // DCA 백테스트 현금 흐름 방식 기본값
        @Schema(description = "DCA 조건 지표 목록")
        List<DcaIndicatorMeta> dcaIndicators,  // DCA 조건 지표 목록 (SMA 기간 옵션 포함)
        @Schema(description = "계정 상태 목록")
        List<EnumMeta> userStatuses,           // 계정 상태 목록
        @Schema(description = "약관 동의 항목 목록")
        List<EnumMeta> consentItems,           // 약관 동의 항목 목록
        @Schema(description = "약관 동의가 필요한 이유 목록")
        List<EnumMeta> consentKinds,           // 약관 동의가 필요한 이유 목록
        @Schema(description = "사용자 권한 목록")
        List<EnumMeta> userRoles,              // 사용자 권한 목록
        @Schema(description = "VR 정기 입출금 방향 목록")
        List<EnumMeta> recurringModes,         // VR 정기 입출금 방향 목록
        @Schema(description = "통화 목록")
        List<EnumMeta> currencies,             // 통화 목록
        @Schema(description = "목록 기간 프리셋 목록 (range 파라미터 코드)")
        List<EnumMeta> dateRangePresets,       // 목록 기간 프리셋 목록
        @Schema(description = "API 키 만료일 출처 목록")
        List<EnumMeta> apiKeyExpirySources,    // API 키 만료일 출처 목록
        @Schema(description = "알림 채널 목록")
        List<EnumMeta> notificationChannels,   // 알림 채널 목록
        @Schema(description = "알림 종류 목록")
        List<EnumMeta> notificationTypes,      // 알림 종류 목록
        @Schema(description = "관리자 알림 종류 목록")
        List<EnumMeta> adminNotificationTypes, // 관리자 알림 종류 목록
        @Schema(description = "벤치마크 자산 종류 목록")
        List<EnumMeta> benchmarkAssetTypes,    // 벤치마크 자산 종류 목록
        @Schema(description = "ETF 벤치마크 심볼 목록 (label=티커)")
        List<EnumMeta> etfBenchmarkSymbols,    // ETF 벤치마크 심볼 목록
        @Schema(description = "벤치마크 비교가 빈 이유 목록 (비교 응답 emptyReason 코드값)")
        List<EnumMeta> benchmarkEmptyReasons,  // 벤치마크 비교가 빈 이유 목록
        @Schema(description = "가계부 그룹 초대 상태 목록")
        List<EnumMeta> financeInvitationStatuses, // 가계부 그룹 초대 상태 목록
        @Schema(description = "가계부 그룹 멤버 역할 목록")
        List<EnumMeta> financeGroupRoles,      // 가계부 그룹 멤버 역할 목록
        @Schema(description = "가계부 일괄 등록 항목 종류 목록 (일괄 등록 응답 failedItems[].kind 코드값)")
        List<EnumMeta> financeBulkItemKinds,   // 가계부 일괄 등록 항목 종류 목록
        @Schema(description = "가계부 일괄 등록 실패 사유 코드 목록 (일괄 등록 응답 failedItems[].code 코드값)")
        List<EnumMeta> financeBulkFailureCodes, // 가계부 일괄 등록 실패 사유 코드 목록
        @Schema(description = "다음 주문 미리보기 skip 사유 목록")
        List<EnumMeta> nextOrdersSkipReasons,  // 다음 주문 미리보기 skip 사유 목록
        @Schema(description = "전략 행위 목록 (전략 응답 allowedActions·blockedActions 코드값)")
        List<EnumMeta> strategyActions,        // 전략 행위 목록
        @Schema(description = "전략 행위 막힘 사유 목록 (blockedActions[].reasonCode 코드값)")
        List<EnumMeta> strategyActionBlockReasons, // 전략 행위 막힘 사유 목록
        @Schema(description = "API 키 만료 상태 목록 (계좌 응답 apiKeyExpiry.status 코드값)")
        List<EnumMeta> apiKeyExpiryStatuses,   // API 키 만료 상태 목록
        @Schema(description = "다음 주문 미리보기 경고 코드 목록 (미리보기 warnings[].code 코드값)")
        List<EnumMeta> orderPreviewWarningCodes, // 미리보기 경고 코드 목록
        @Schema(description = "전략 입력 검증 경고 코드 목록 (검증 전용 엔드포인트 warnings[].code 코드값)")
        List<EnumMeta> strategyValidationWarningCodes, // 전략 입력 검증 경고 코드 목록
        @Schema(description = "개장·마감 수동 실행 거절 사유 목록 (수동 실행 응답 reasonCode 코드값)")
        List<EnumMeta> manualRunRejectReasons, // 수동 실행 거절 사유 목록
        @Schema(description = "주식분할 출처 목록 (관리자 주식분할 응답 source 코드값)")
        List<EnumMeta> stockSplitSources,      // 주식분할 출처 목록
        @Schema(description = "주식분할 처리 상태 목록 (관리자 주식분할 응답 status 코드값)")
        List<EnumMeta> stockSplitStatuses,     // 주식분할 처리 상태 목록
        @Schema(description = "전략별 주식분할 반영 상태 목록 (관리자 반영 상태 응답 status 코드값)")
        List<EnumMeta> splitApplicationStatuses, // 전략별 분할 반영 상태 목록
        @Schema(description = "가입 승인 필수 여부 (RuntimeConfigService auth.approvalRequired와 같은 값)")
        boolean approvalRequired,              // 가입 승인 필수 여부
        @Schema(description = "ETF 벤치마크 비교 자산 허용값·기본값")
        BenchmarkEtfMeta benchmarkEtf          // ETF 벤치마크 설정
) {
    // 컴포넌트 이름 → 값 맵으로 조립한다 — 같은 타입 List<EnumMeta> 위치 인자가 늘어도 자리 바뀜이 없고,
    // 값이 빠지거나 모르는 이름이 있으면 즉시 실패해 MetaEnumRegistry 필드 이름과 이 레코드가 어긋나는 것을 막는다.
    public static MetaBundle assemble(Map<String, Object> values) {
        var components = MetaBundle.class.getRecordComponents();
        if (values.size() != components.length) {
            throw new IllegalStateException("메타 번들 필드가 맞지 않습니다: " + values.keySet());
        }
        Object[] args = new Object[components.length];
        Class<?>[] types = new Class<?>[components.length];
        for (int i = 0; i < components.length; i++) {
            args[i] = values.get(components[i].getName());
            types[i] = components[i].getType();
            if (args[i] == null) {
                throw new IllegalStateException("메타 번들 값이 없습니다: " + components[i].getName());
            }
        }
        try {
            return MetaBundle.class.getDeclaredConstructor(types).newInstance(args);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("메타 번들 조립 실패", e);
        }
    }
}
