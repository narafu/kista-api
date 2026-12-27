package com.kista.tradingcore.matching.domain.strategy;

import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.model.PrivacyPlan;
import com.kista.tradingcore.matching.domain.model.InfinitePosition;
import com.kista.tradingcore.matching.domain.model.PlanState;
import com.kista.tradingcore.matching.domain.model.DcaRuleDecision;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import com.kista.shared.kernel.StrategyCapability;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;

// 전략 패턴 진입점 — TradingService/TradingPreviewService/CycleRotationService 의 switch(strategy.type()) 분기를 다형성으로 대체
// 각 구현체는 cycleType()으로 자기 타입을, inputType()으로 자기 입력 타입을 선언한다.
// 서비스는 CycleOrderStrategies로 타입별 구현을 찾고, 입력은 planChecked()로 넘겨 타입 불일치를 즉시 실패시킨다
public interface CycleOrderStrategy<I extends PlanInput> {

    // 이 전략이 담당하는 사이클 타입
    StrategyType cycleType();

    // 이 전략이 받는 계획 입력 타입
    Class<I> inputType();

    // 정적 capability 상수 — SSOT는 StrategyType.capability()(shared.kernel), 구현체는 재정의하지 않는다
    // 사이클 동작 플래그(전일종가 조회·청산 시 종료·리버스 기록·롤오버·개별 캡·계획가 고정·회차 기록)는 capability()에서 읽는다
    default StrategyCapability capability() { return cycleType().capability(); }

    // 미리보기 실행 전 기준매매표 조회 필요 여부 (PRIVACY만 true)
    default boolean requiresPrivacyBase() { return capability().requiresPrivacyBase(); }

    // 리버스모드(소진 후 모드) 지원 여부 (INFINITE만 true) — UI 배지/표시 가드
    default boolean supportsReverseMode() { return capability().supportsReverseMode(); }

    // 지원하는 분할 수 옵션 — 빈 목록이면 분할 개념 없음 (PRIVACY). UI 분할 선택지·divisionCount 전송 여부 결정
    default List<Integer> availableDivisionCounts() { return capability().divisionCounts(); }

    // 주문 계획 — Optional.empty()는 "전략 차원에서 skip" (예: PRIVACY 기준매매표 미수신)
    Optional<OrderPlan> plan(PlanCommon common, I input);

    // 타입을 모르는 호출부(레지스트리 조회 결과)용 진입점 — 입력 타입이 이 전략의 것이 아니면 즉시 실패한다
    default Optional<OrderPlan> planChecked(PlanCommon common, PlanInput input) {
        if (!inputType().isInstance(input)) {
            throw new IllegalArgumentException("전략 종류에 맞지 않는 계획 입력입니다.");
        }
        return plan(common, inputType().cast(input));
    }

    // 사이클 재등록 최소금액 — null이면 가드 미적용
    // 호출부(등록 폼 미리보기·재등록 가드)가 계획 입력 없이 부르므로 지금 인자를 유지한다
    BigDecimal minRequiredDeposit(BigDecimal price, PrivacyPlan privacyPlan, int divisionCount);

    // 캡 초과 BUY 재산정 — INFINITE/VR은 사다리 전체 재구성(개수·구성이 원본과 달라질 수 있음),
    // PRIVACY는 개별 주문 가격만 치환(개수·순서 불변). 캡 미적용 대상(상태 없음, 부트스트랩 등)이면
    // 입력을 그대로(참조 동일) 반환한다 — 호출부가 이 "변경 없음"을 감지해 취소·재저장을 건너뛴다.
    default List<PlannedOrder> capBuyOrders(List<PlannedOrder> buyOrders, BigDecimal cap, PlanState state,
                                             StrategyTicker ticker, LocalDate tradeDate) {
        return buyOrders;
    }

    // 원장과 별개인 사이클 매수 한도의 잔여(체결 기록이 있는 매수를 뺀 금액) — 한도가 없는 전략은 empty(VR만 override)
    default Optional<BigDecimal> remainingCycleBuyLimit(PlanState state) {
        return Optional.empty();
    }

    // live 예산(budget) 안에 못 담는 BUY를 전략별로 축소 — 기본은 축소 없음(호출부가 전체 거절)
    // 결과가 비었거나 여전히 budget 초과면 호출부가 거절한다
    // 계약: 입력 BUY의 상대 순서를 유지한 축소본(주문 제외·수량 축소 허용, 새 주문 추가 금지) — allocator.mergeApproved가
    // 원본 후보의 BUY 자리를 이 목록으로 순서대로 교체한다(PriceCapPolicy.replaceBuysPreservingOrder)
    // INFINITE: 뒤쪽 보정 주문 제외(base 수량은 공식값이라 불변) / VR: 싼 단부터 rung 단위 절단(병합 단 수량 축소 포함), bootstrap은 수량 축소 / PRIVACY: 비싼 매수부터 수량 축소
    default List<PlannedOrder> fitBuysToBudget(List<PlannedOrder> buyOrders, BigDecimal budget) {
        return buyOrders;
    }

    // 가격 캡 로직을 시도하기 전에 필요한 상태가 갖춰졌는지 여부 —
    // false면 호출부가 DB 조회·트랜잭션을 열지 않고 즉시 스킵한다(스케쥴러 매 틱 빈 트랜잭션 방지)
    // "상태 없음이면 건너뜀"으로 일반화하지 않는다 — PRIVACY는 상태 없이도 캡을 적용하고, DCA는 상태와 무관하게 건너뛴다
    default boolean needsCapCheck(PlanState state) { return true; }

    // 재실행 보충분에서 이미 저장된(PLANNED 포함) 매수가 채운 몫을 뺀다 — VR만 재정의한다(캡 병합으로 단 번호가 밀려 같은 몫이 다른 leg 이름으로 다시 나온다)
    // missing: candidates 중 같은 leg가 없는 주문, candidates: 이번 계산의 전체 주문, existing: 같은 날 살아 있는 주문(접수 뒤 취소한 단 포함)
    default List<PlannedOrder> excludeCoveredBuys(List<PlannedOrder> missing, List<PlannedOrder> candidates, List<PlannedOrder> existing,
                                                   PlanState state) {
        return missing;
    }

    // 오늘 이미 있는 주문과 후보의 주문 구성이 달라 후보를 함께 내면 안 되는지 여부 — 같은 슬롯 제외(TradingOrderSlots)보다 먼저 본다
    // existingOrders: 호출부가 영속 Order를 Order::toPlanned로 강등해 전달한다
    default boolean conflictsWithExisting(List<PlannedOrder> candidates, List<PlannedOrder> existingOrders) {
        return false;
    }

    // 전략 계산 결과 — state는 전략별 상태(INFINITE 일반: InfinitePosition, 리버스: ReverseInfinite, VR: VrPosition, 그 외 NONE)
    // (preview의 INSUFFICIENT_BALANCE 케이스에서도 보존 — BuyOrderPriceCapper 접수 전 보정에 재사용, 프론트 단위금액·현재가·부족 금액 표시)
    // skips: DCA 규칙 skip 판정(이력 기록용), referencePrices: DCA 주문 leg → 주문 기준가 — DCA 외 전략은 빈 값
    record OrderPlan(PlanState state, List<PlannedOrder> orders,
                     List<DcaRuleDecision.Skipped> skips, Map<String, BigDecimal> referencePrices) {

        public OrderPlan {
            if (state == null) state = PlanState.NONE;
        }

        public OrderPlan(PlanState state, List<PlannedOrder> orders) {
            this(state, orders, List.of(), Map.of());
        }

        // 미리보기 표시용 포지션 — 일반모드 INFINITE만. 리버스모드의 회차·기준가는 일반모드 공식이라 내보내지 않는다
        public InfinitePosition displayPosition() {
            return state instanceof InfinitePosition position ? position : null;
        }
    }
}
