package com.kista.tradingcore.matching.domain.strategy;

import com.kista.shared.kernel.OrderTiming;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.model.PrivacyPlan;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.InfinitePosition;
import com.kista.tradingcore.matching.domain.model.VrPosition;
import com.kista.tradingcore.matching.domain.model.DcaRuleDecision;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import com.kista.shared.kernel.StrategyCapability;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;

// 전략 패턴 진입점 — TradingService/TradingPreviewService/CycleRotationService 의 switch(strategy.type()) 분기를 다형성으로 대체
// 각 구현체는 cycleType()으로 자기 타입을 선언하며, 서비스는 Map<StrategyType, CycleOrderStrategy>로 주입받아 사용
public interface CycleOrderStrategy {

    // 이 전략이 담당하는 사이클 타입
    StrategyType cycleType();

    // 정적 capability 상수 — SSOT는 StrategyType.capability()(shared.kernel), 구현체는 재정의하지 않는다
    default StrategyCapability capability() { return cycleType().capability(); }

    // 미리보기 실행 전 전일종가 조회 필요 여부 (INFINITE만 true — 0회차 평단가 대용)
    default boolean requiresPrevClose() { return false; }

    // 미리보기 실행 전 기준매매표 조회 필요 여부 (PRIVACY만 true)
    default boolean requiresPrivacyBase() { return capability().requiresPrivacyBase(); }

    // 리버스모드(소진 후 모드) 지원 여부 (INFINITE만 true) — UI 배지/표시 가드
    default boolean supportsReverseMode() { return capability().supportsReverseMode(); }

    // 지원하는 분할 수 옵션 — 빈 목록이면 분할 개념 없음 (PRIVACY). UI 분할 선택지·divisionCount 전송 여부 결정
    default List<Integer> availableDivisionCounts() { return capability().divisionCounts(); }

    // 주문 계획 — Optional.empty()는 "전략 차원에서 skip" (예: PRIVACY 기준매매표 미수신)
    // INFINITE: position non-null / PRIVACY: position null
    Optional<OrderPlan> plan(PlanContext ctx);

    // 사이클 재등록 최소금액 — null이면 가드 미적용
    BigDecimal minRequiredDeposit(BigDecimal price, PrivacyPlan privacyPlan, int divisionCount);

    // holdings=0(전량 청산) 시 사이클 종료 여부 — VR만 false(사이클 유지), 나머지 true(종료)
    default boolean endsCycleOnLiquidation() { return true; }

    // 리버스모드(소진 후 모드) 상태를 cycle_position_infinite_detail에 저장할지 여부 (INFINITE만 true)
    default boolean tracksReverseMode() { return false; }

    // 포지션 저장 후 N주 롤오버 판정을 수행할지 여부 (VR만 true)
    default boolean requiresRolloverCheck() { return false; }

    // 캡 초과 BUY 재산정 — INFINITE/VR은 사다리 전체 재구성(개수·구성이 원본과 달라질 수 있음),
    // PRIVACY는 개별 주문 가격만 치환(개수·순서 불변). 캡 미적용 대상(position/vrPosition 없음, 부트스트랩 등)이면
    // 입력을 그대로(참조 동일) 반환한다 — 호출부가 이 "변경 없음"을 감지해 취소·재저장을 건너뛴다.
    default List<PlannedOrder> capBuyOrders(List<PlannedOrder> buyOrders, BigDecimal cap,
                                             InfinitePosition position, VrPosition vrPosition,
                                             StrategyTicker ticker, LocalDate tradeDate) {
        return buyOrders;
    }

    // live 예산(budget) 안에 못 담는 BUY를 전략별로 축소 — 기본은 축소 없음(호출부가 전체 거절)
    // 결과가 비었거나 여전히 budget 초과면 호출부가 거절한다
    // 계약: 입력 BUY의 상대 순서를 유지한 축소본(주문 제외·수량 축소 허용, 새 주문 추가 금지) — allocator.mergeApproved가
    // 원본 후보의 BUY 자리를 이 목록으로 순서대로 교체한다(PriceCapPolicy.replaceBuysPreservingOrder)
    // INFINITE: 뒤쪽 보정 주문 제외(base 수량은 공식값이라 불변) / VR: 싼 단부터 rung 단위 절단(병합 단 수량 축소 포함)
    default List<PlannedOrder> fitBuysToBudget(List<PlannedOrder> buyOrders, BigDecimal budget) {
        return buyOrders;
    }

    // 재실행 보충분에서 이미 저장된(PLANNED 포함) 매수가 채운 몫을 뺀다 — 가격이 달라져 leg 구성이 바뀌면 같은 몫이 다른 leg 이름으로 다시 나온다
    // missing: candidates 중 같은 leg가 없는 주문, candidates: 이번 계산의 전체 주문, existing: 같은 날 살아 있는 주문
    // vrPosition: VR 전용 — 사이클 매수 한도(poolLimit) 확인용, 그 외 전략은 null
    // 기본은 그대로 — leg가 가격과 무관하게 고정된 전략(PRIVACY·DCA)
    default List<PlannedOrder> excludeCoveredBuys(List<PlannedOrder> missing, List<PlannedOrder> candidates, List<PlannedOrder> existing,
                                                   VrPosition vrPosition) {
        return missing;
    }

    // true: capBuyOrders 결과를 buyOrders와 인덱스별로 비교해 값이 바뀐 주문만 개별 취소·재저장(PRIVACY)
    // false: buyOrders 전체를 한 번에 취소하고 결과 전체를 재저장(INFINITE/VR — 사다리 재구성은 개별 대응이 무의미, 일부 접수된 VR은 buysFormLadder)
    default boolean capsIndividualOrders() { return false; }

    // true: 매수가 단 번호로 이어지는 사다리 한 벌(VR) — 일부 단이 접수되거나 접수 뒤 취소된 날은 사다리를 다시 만들지 않는다
    // 재캡은 남은 주문의 가격만 낮추고(다시 만들면 병합으로 당겨진 단 번호가 접수된 leg와 겹쳐 남은 수량이 빠진다), 재실행은 취소한 단을 되살리지 않는다
    default boolean buysFormLadder() { return false; }

    // 가격 캡 로직을 시도하기 전에 필요한 입력(position/vrPosition)이 갖춰졌는지 여부 —
    // false면 호출부가 DB 조회·트랜잭션을 열지 않고 즉시 스킵한다(스케쥴러 매 틱 빈 트랜잭션 방지)
    default boolean needsCapCheck(InfinitePosition position, VrPosition vrPosition) { return true; }

    // 계획 시점 지정가를 고정하는지 (DCA만 true) — true면 호출부가 예산 배정 전 현재가 기준 재캡(prepareForAllocation)을 건너뛴다
    default boolean fixesPricesAtPlan() { return false; }

    // 규칙 회차 이력을 기록하는 전략인지 (DCA만 true) — true면 배치가 회차 입력을 수집해 plan()에 넘기고,
    // OrderPlan.skips·저장 주문을 회차 이력으로 기록하며 예산 거절을 잔고 부족 알림 대신 skip 이력으로 남긴다
    default boolean recordsRounds() { return false; }

    // 기존 주문만으로 오늘 생성 가능한 주문 슬롯이 모두 점유됐는지 여부
    // existingOrders: 호출부(TradingService)가 영속 Order를 Order::toPlanned로 강등해 전달한다
    default boolean canSkipOrderComputation(List<PlannedOrder> existingOrders, Set<OrderTiming> creatableTimings) {
        return false;
    }

    // 전략 계산 입력 — execute/preview 공통
    // 공통 4필드 + 전략 전용 입력 묶음(infinite/privacy/vr)으로 그룹핑 — 각 구현체는 자기 묶음만 소비
    // accountId: 로그 식별자 (백테스트는 계좌가 없어 null)
    record PlanContext(
            AccountBalance balance,
            StrategyTicker ticker,  // 거래 종목 — Strategy 전체가 아닌 커널이 실제로 쓰는 값만 주입(matching↔trading 순환 방지)
            LocalDate tradeDate,
            UUID accountId,
            InfiniteInputs infinite,  // INFINITE 전용 입력 (PRIVACY·VR은 무시)
            PrivacyInputs privacy,    // PRIVACY 전용 입력 (INFINITE·VR은 무시)
            VrInputs vr,              // VR 전용 입력 (INFINITE·PRIVACY는 무시)
            DcaPlanInputs dca         // DCA 전용 입력 (그 외 전략은 무시)
    ) {

        // DCA 외 전략용 — dca 입력 없음
        public PlanContext(AccountBalance balance, StrategyTicker ticker, LocalDate tradeDate, UUID accountId,
                           InfiniteInputs infinite, PrivacyInputs privacy, VrInputs vr) {
            this(balance, ticker, tradeDate, accountId, infinite, privacy, vr, null);
        }

        // DCA 전략 전용 입력 묶음 — 이번 배치에서 판정할 규칙별 입력(입력 순서 유지, 빈 목록 = 판정할 규칙 없음)
        // 같은 배치 앞 SELL 규칙 계획분 차감은 판정 결과에 의존하므로 plan()이 순회하며 적용한다
        public record DcaPlanInputs(List<DcaCycleOrderStrategy.DcaRuleInputs> dueRules) {}

        // INFINITE 전략 전용 입력 묶음
        // divisionCount: 전략 버전 상세값 (없으면 기본 분할 수)
        // prevClosePrice: 전일종가 (0회차 진입 방향 판단용)
        // starPointPrice: 리버스모드 별지점 (직전 5거래일 종가 평균, 리버스모드 2일차+에서만 non-null)
        // isReverseMode: 오늘의 리버스모드 여부 (cycle_position 최신 행에서 판단)
        // isFirstReverseDay: 리버스모드 진입 첫날 여부 (직전 행이 일반모드였음)
        public record InfiniteInputs(
                Integer divisionCount,
                BigDecimal prevClosePrice,
                BigDecimal starPointPrice,
                boolean isReverseMode,
                boolean isFirstReverseDay
        ) {}

        // PRIVACY 전략 전용 입력 묶음
        // valuationPrice: 자산비 배수 산출용 평가가 (전일종가 등 — 보유가 모두 0이면 null 허용)
        // privacyPlan: 당일 기준매매표(커널 입력 변환본) (미수신 시 null → 전략 차원 skip)
        // currentPrice: 스케쥴러 시작 시점 현재가 (allocateRemainingBudget 분모 산출용 — preview 시 null)
        public record PrivacyInputs(
                BigDecimal valuationPrice,
                PrivacyPlan privacyPlan,
                BigDecimal currentPrice
        ) {}

        // VR 전략 전용 입력 묶음
        // value: 현재 V값 (사이클 시작 시 StrategyCycleVrDetail.value 스냅샷에서 로드)
        // bandWidth: 밴드 폭 % (StrategyVrDetail.bandWidth)
        // poolLimit: 개장 USD pool×StrategyCycleVrDetail.poolLimitRate로 파생한 pool 상한 금액
        // poolUsed: 이번 주기에 이미 사용한 pool 누적 금액
        // referencePrice: BUY bootstrap(V=0,pool>0)·일반 사다리 캡 판정 공용 기준가 — currentPrice 없으면 전일종가로 대체(fallback 허용)
        // currentPrice: 스케쥴러 시작 시점 실시간 현재가
        // recurringAmount: nextValue() 공식(롤오버 V′ 계산)용
        public record VrInputs(
                BigDecimal value,
                BigDecimal bandWidth,
                BigDecimal poolLimit,
                BigDecimal poolUsed,
                BigDecimal referencePrice,
                BigDecimal currentPrice,
                int recurringAmount
        ) {}
    }

    // 전략 계산 결과 — position은 INFINITE만 non-null(리버스모드는 가격 캡 전용), vrPosition은 VR만 non-null
    // (preview의 INSUFFICIENT_BALANCE 케이스에서도 보존 — BuyOrderPriceCapper 접수 전 보정에 재사용, 프론트 단위금액·현재가·부족 금액 표시)
    // skips: DCA 규칙 skip 판정(이력 기록용), referencePrices: DCA 주문 leg → 주문 기준가 — DCA 외 전략은 빈 값
    // reverseMode: INFINITE 리버스모드 — position은 가격 캡 재산정 전용이라 화면 표시(displayPosition)에서 뺀다
    record OrderPlan(InfinitePosition position, VrPosition vrPosition, List<PlannedOrder> orders,
                     List<DcaRuleDecision.Skipped> skips, Map<String, BigDecimal> referencePrices, boolean reverseMode) {

        public OrderPlan(InfinitePosition position, VrPosition vrPosition, List<PlannedOrder> orders) {
            this(position, vrPosition, orders, List.of(), Map.of(), false);
        }

        // 미리보기 표시용 포지션 — 리버스모드의 회차·기준가는 일반모드 공식이라 내보내지 않는다
        public InfinitePosition displayPosition() {
            return reverseMode ? null : position;
        }
    }
}
