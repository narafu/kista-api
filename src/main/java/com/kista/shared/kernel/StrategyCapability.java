package com.kista.shared.kernel;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

// 전략 타입별 정적 capability — 컴파일 타임 상수라 SSOT는 StrategyType.capability() 한 곳
// matching 커널(CycleOrderStrategy 기본 메서드)과 root /api/meta가 같은 값을 프로세스 간 HTTP 없이 공유한다
public record StrategyCapability(
        Set<StrategyTicker> availableTickers, // 사용 가능한 티커 집합
        boolean tickerFixed,                  // 티커 고정 여부 (단일 티커면 선택 불가)
        boolean requiresPrivacyBase,          // basePrice 소스가 기준 매매표인지 (PRIVACY만 true)
        boolean supportsReverseMode,          // 리버스모드(소진 후 모드) 지원 여부 (INFINITE만 true)
        boolean supportsCycleSeed,            // 사이클 재시작 정책(자동 시작·재투자 비율) 선택 가능 여부 — VR(롤오버가 교체)·DCA(영구 사이클)는 자동 시작 끔 고정
        List<Integer> divisionCounts,         // 분할 수 옵션 — 빈 목록이면 분할 개념 없음
        List<OrderType> orderTypes,           // 사용자 선택 주문유형 — 빈 목록이면 선택 없음 (DCA만 값)
        List<OrderDirection> directions,      // 사용자 선택 방향 — 빈 목록이면 선택 없음 (DCA만 값)
        List<DcaFrequency> frequencies,       // DCA 실행 주기 옵션
        List<DcaIndicator> conditionIndicators, // DCA 조건 지표 옵션
        Set<Broker> supportedBrokers,         // 등록 가능 증권사 — 빈 집합이면 전체 허용
        boolean requiresCapitalSharePrice     // 투자금 주식 추가 시 매수단가 필수 여부 (INFINITE·DCA true — 평단이 회차·규칙 계산에 바로 쓰인다; 아니면 비우면 현재가)
) {
    public StrategyCapability {
        // 방어적 복사 — 상수 공유 중 외부 변경 차단, EnumSet 순서(ordinal)를 유지해 UI 티커 정렬을 보존
        // EnumSet.copyOf는 빈 non-EnumSet 컬렉션에 IllegalArgumentException을 던지므로 빈 입력은 noneOf로 처리
        availableTickers = Collections.unmodifiableSet(availableTickers.isEmpty()
                ? EnumSet.noneOf(StrategyTicker.class)
                : EnumSet.copyOf(availableTickers));
        supportedBrokers = Collections.unmodifiableSet(supportedBrokers.isEmpty()
                ? EnumSet.noneOf(Broker.class)
                : EnumSet.copyOf(supportedBrokers));
        divisionCounts = List.copyOf(divisionCounts);
        orderTypes = List.copyOf(orderTypes);
        directions = List.copyOf(directions);
        frequencies = List.copyOf(frequencies);
        conditionIndicators = List.copyOf(conditionIndicators);
    }

    // 비DCA 전략 공용 — DCA 선택지 4종을 빈 목록으로 채운다
    public static StrategyCapability basic(Set<StrategyTicker> tickers, boolean tickerFixed, boolean requiresPrivacyBase,
                                           boolean supportsReverseMode, boolean supportsCycleSeed,
                                           List<Integer> divisionCounts, Set<Broker> supportedBrokers,
                                           boolean requiresCapitalSharePrice) {
        return new StrategyCapability(tickers, tickerFixed, requiresPrivacyBase, supportsReverseMode, supportsCycleSeed, divisionCounts,
                List.of(), List.of(), List.of(), List.of(), supportedBrokers, requiresCapitalSharePrice);
    }

    // 증권사 등록 가능 여부 — 빈 집합은 전체 허용
    public boolean supportsBroker(Broker broker) {
        return supportedBrokers.isEmpty() || supportedBrokers.contains(broker);
    }
}
