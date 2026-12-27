package com.kista.shared.kernel;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;

// 매매 전략 종류 — Strategy 도메인 nested enum(Type)에서 shared.kernel로 이관(constraints.md "User/Account/Strategy 공유 enum").
// 상수명 byte-identical 유지 필수 — StrategyEntity.type @Enumerated(STRING) DB 컬럼과 직결.
// 선언 순서 = 화면 표시 순서(계좌 안 전략 목록·/api/meta·관리자 설정) = 같은 계좌 안 접수 순서(Strategy.PLACEMENT_ORDER) — 바꾸면 둘 다 바뀐다
@Getter
@RequiredArgsConstructor
public enum StrategyType {
    PRIVACY("Fanding P전략"), // SOXL 전용
    INFINITE("무한매수법"), // MAGX/USD/TQQQ/SOXL 지원 (DCA 전용 티커 제외)
    VR("밸류리밸런싱"), // TQQQ 전용 — 밸류 기반 리밸런싱
    DCA("적립식 분할매매"); // UPRO/QLD/BITO/EETH — 주기별 고정 금액 단방향 매매

    private final String description; // 전략 설명

    // 전략 타입별 capability 상수 SSOT — RuntimeSettings 기본 허용 분할 수(20/30/40)와 동기화
    public StrategyCapability capability() {
        return switch (this) {
            case INFINITE -> StrategyCapability.basic(
                    EnumSet.of(StrategyTicker.MAGX, StrategyTicker.USD, StrategyTicker.TQQQ, StrategyTicker.SOXL),
                    false, false, true, true, List.of(20, 30, 40), Set.of(), true, INFINITE_FLAGS);
            case PRIVACY -> StrategyCapability.basic(EnumSet.of(StrategyTicker.SOXL), true, true, false, true, List.of(),
                    EnumSet.of(Broker.MERITZ, Broker.MOCK), false, PRIVACY_FLAGS); // FIDA Limit VWAP 주문은 메리츠(·Mock)만 지원
            case VR -> StrategyCapability.basic(EnumSet.of(StrategyTicker.TQQQ), true, false, false, false, List.of(), Set.of(), false,
                    VR_FLAGS);
            case DCA -> new StrategyCapability(
                    EnumSet.of(StrategyTicker.UPRO, StrategyTicker.QLD, StrategyTicker.BITO, StrategyTicker.EETH),
                    false, false, false, false, List.of(),
                    List.of(OrderType.MOO, OrderType.MOC), List.of(OrderDirection.BUY, OrderDirection.SELL),
                    List.of(DcaFrequency.values()), List.of(DcaIndicator.values()), Set.of(), true, DCA_FLAGS);
        };
    }

    // 사이클 동작 플래그 — 인자 순서: 전일종가 조회, 청산 시 사이클 종료, 리버스모드 기록, 롤오버 판정, 개별 캡, 계획가 고정, 매수 사다리, 회차 기록
    private static final StrategyCapability.CycleFlags INFINITE_FLAGS =
            new StrategyCapability.CycleFlags(true, true, true, false, false, false, false, false);
    private static final StrategyCapability.CycleFlags PRIVACY_FLAGS =
            new StrategyCapability.CycleFlags(true, true, false, false, true, false, false, false);
    private static final StrategyCapability.CycleFlags VR_FLAGS = // 전량 청산 후에도 사이클 유지, 롤오버가 사이클을 바꾼다
            new StrategyCapability.CycleFlags(true, false, false, true, false, false, true, false);
    private static final StrategyCapability.CycleFlags DCA_FLAGS = // 영구 사이클, 계획 시점 지정가 고정, 규칙 회차 기록
            new StrategyCapability.CycleFlags(false, false, false, false, false, true, false, true);

    // INFINITE: MAGX/USD/TQQQ/SOXL, PRIVACY: SOXL 단일, VR: TQQQ 단일 — capability()에 위임
    public Set<StrategyTicker> availableTickers() {
        return capability().availableTickers();
    }
}
