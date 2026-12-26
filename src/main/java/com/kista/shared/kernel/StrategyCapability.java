package com.kista.shared.kernel;

import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

// 전략 타입별 정적 capability — 컴파일 타임 상수라 SSOT는 StrategyType.capability() 한 곳
// matching 커널·trading 배치(사이클 동작 플래그)와 root /api/meta(화면 선택지)가 같은 값을 공유한다
// /api/meta는 StrategyTypeMeta로 필요한 필드만 골라 내보내므로 cycleFlags는 응답에 나가지 않는다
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
        boolean requiresCapitalSharePrice,    // 투자금 주식 추가 시 매수단가 필수 여부 (INFINITE·DCA true — 평단이 회차·규칙 계산에 바로 쓰인다; 아니면 비우면 현재가)
        CycleFlags cycleFlags                 // 배치·원장의 사이클 동작 플래그 8개 — 아래 위임 메서드로 읽는다
) {

    // 사이클 동작 플래그 — 예전 CycleOrderStrategy default 메서드(구현체별 재정의)를 타입 상수로 옮긴 것 (지침서 03 T2)
    public record CycleFlags(
            boolean requiresPrevClose,      // 계획에 현재가·전일종가가 필요한지 (INFINITE·PRIVACY·VR) — 배치는 현재가가 없으면 계획에서 뺀다
            boolean endsCycleOnLiquidation, // holdings=0(전량 청산)이면 사이클을 종료하는지 (VR·DCA는 사이클 유지)
            boolean tracksReverseMode,      // 리버스모드 상태를 cycle_position_infinite_detail에 저장하는지 (INFINITE)
            boolean requiresRolloverCheck,  // 포지션 저장 후 N주 롤오버 판정을 하는지 (VR)
            boolean capsIndividualOrders,   // 가격 캡 재산정을 주문 단위로 취소·재저장하는지 (PRIVACY) — 아니면 사다리 전체
            boolean fixesPricesAtPlan,      // 계획 시점 지정가를 고정해 예산 배정 전 재캡을 건너뛰는지 (DCA)
            boolean buysFormLadder,         // 매수가 단 번호로 이어지는 사다리 한 벌인지 (VR) — 일부 단이 접수되거나 접수 뒤 취소된 날은 다시 만들지 않는다
            boolean recordsRounds           // 규칙 회차 이력을 기록하는지 (DCA) — 회차 입력 수집·skip 이력·예산 거절 기록
    ) {
    }

    public boolean requiresPrevClose() { return cycleFlags.requiresPrevClose(); }

    public boolean endsCycleOnLiquidation() { return cycleFlags.endsCycleOnLiquidation(); }

    public boolean tracksReverseMode() { return cycleFlags.tracksReverseMode(); }

    public boolean requiresRolloverCheck() { return cycleFlags.requiresRolloverCheck(); }

    // 마감 리포트가 날마다 상태를 넘기는지(리버스모드 전이·롤오버 판정) — 주문 0건인 날도 리포트해야 상태가 멈추지 않는다 (INFINITE·VR)
    public boolean advancesStateOnReport() { return tracksReverseMode() || requiresRolloverCheck(); }

    public boolean capsIndividualOrders() { return cycleFlags.capsIndividualOrders(); }

    public boolean fixesPricesAtPlan() { return cycleFlags.fixesPricesAtPlan(); }

    // 재캡은 남은 단의 가격만 낮추고(다시 만들면 병합으로 당겨진 단 번호가 접수된 leg와 겹쳐 남은 수량이 빠진다), 재실행은 접수 뒤 취소한 단을 되살리지 않는다
    public boolean buysFormLadder() { return cycleFlags.buysFormLadder(); }

    public boolean recordsRounds() { return cycleFlags.recordsRounds(); }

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
        Objects.requireNonNull(cycleFlags, "cycleFlags");
    }

    // 비DCA 전략 공용 — DCA 선택지 4종을 빈 목록으로 채운다
    public static StrategyCapability basic(Set<StrategyTicker> tickers, boolean tickerFixed, boolean requiresPrivacyBase,
                                           boolean supportsReverseMode, boolean supportsCycleSeed,
                                           List<Integer> divisionCounts, Set<Broker> supportedBrokers,
                                           boolean requiresCapitalSharePrice, CycleFlags cycleFlags) {
        return new StrategyCapability(tickers, tickerFixed, requiresPrivacyBase, supportsReverseMode, supportsCycleSeed, divisionCounts,
                List.of(), List.of(), List.of(), List.of(), supportedBrokers, requiresCapitalSharePrice, cycleFlags);
    }

    // 증권사 등록 가능 여부 — 빈 집합은 전체 허용
    public boolean supportsBroker(Broker broker) {
        return supportedBrokers.isEmpty() || supportedBrokers.contains(broker);
    }
}
