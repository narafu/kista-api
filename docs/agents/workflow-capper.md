# BuyOrderPriceCapper 보정 주문

배치 실행 순서는 workflow-batch.md, 원장 상한은 workflow-ledger-price.md.

### BuyOrderPriceCapper 보정 주문

INFINITE/PRIVACY/VR 세 전략 모두 대상이며, 단일 진입점 `BuyOrderPriceCapper.capIfNeeded(type, atOpen, ...)`가 `type`(`StrategyType`: INFINITE/PRIVACY/VR)과 `atOpen`(AT_CLOSE/AT_OPEN 스코프) 두 파라미터로 처리한다 — AT_OPEN 스코프(`atOpen=true`)는 `findAtOpenPlannedByCycleAndDate`로 AT_OPEN PLANNED만 조회해 동일 사이클의 미도래 AT_CLOSE PLANNED를 건드리지 않는다. `capIfNeeded` 내부는 `cycleOrderStrategies.of(type)`으로 얻은 `CycleOrderStrategy`의 `capBuyOrders(buyOrders, cap, planState, ticker, tradeDate)`(캡 초과 BUY 재산정 — INFINITE/VR은 사다리 전체 재구성, PRIVACY는 개별 가격 치환)와 `type.capability().capsIndividualOrders()`(true=PRIVACY 개별 취소·재저장, false=INFINITE/VR 전체 취소·재저장)로 다형성 분기한다. AT_CLOSE 접수(`TradingOrderExecutor.placeOrders()`)와 AT_OPEN 접수(`placeAtOpenOrders()`) 양쪽에서 `cycleOrderStrategies.of(strategy.type()).needsCapCheck(planState)` skip 가드는 호출측 `TradingOrderExecutor.applyCap`에 있다(`capIfNeeded`가 `@Transactional`이라 내부에 두면 skip 케이스마다 빈 트랜잭션이 열리기 때문).

#### INFINITE 전략 (전후반 공통, StrategyType.INFINITE)
- 신규 후보는 `prepareForAllocation`에서 cap 후 base BUY 재산정과 correction BUY 생성을 먼저 수행하며, 이 최종 BUY 총액이 원장 상한 판정 입력이 된다. 이 단계에서는 영속화하지 않는다.
- 트리거: PLANNED BUY 주문가 중 하나라도 `currentPrice × 1.05`(`PriceCapPolicy`) 초과 시 가격 캡 후 수량 재산정 (`capIfNeeded(StrategyType.INFINITE, ...)`) — 재산정·보정 로직 자체는 `InfiniteCycleOrderStrategy.capBuyOrders()`가 `InfiniteStrategy.buildCappedBuyOrders()`에 위임 (아래 `computeEarlyBuys`/`computeSingleBuy`/`CORRECTION_ORDER_COUNT`는 InfiniteStrategy 내부 심볼)
- 첫 매수(보유 0): `computeSingleBuy` — base 중 가장 비싼 주문 가격.min(cap)으로 1회분 전액 수량을 다시 계산한 단일 LOC(`INFINITE_FIRST_BUY`). 배포 전 저장된 반반 주문(①②)이 남아 있어도 단일 LOC로 만든다
- 전반(buyOrders 2건): `computeEarlyBuys` — cappedAvg/cappedRef 기준 buy①② 재산정, 동가 시 병합
- 후반(buyOrders 1건): `computeSingleBuy` — cappedPrice 기준 단일 LOC 수량 재산정
- **cap을 두는 이유**: LOC 지정가가 실제 종가와 크게 벌어지면(경험상 15~20%, 증권사마다 다름) 증권사가 주문 실수로 보고 거부한다. 5%는 접수(장 마감 30분 전) 현재가 기준이라 남은 30분 추가 하락에 10~15% 여유를 둔 값이다. 대가는 마감 30분 내 5% 넘게 반등하면 원래 매수가보다 싸도 미체결이라는 점 — cap이 걸리는 날은 이미 급락한 날이라 추가 하락 쪽을 막는다(`PriceCapPolicy` 주석)
- **리버스모드 쿼터매수 BUY**(`ReverseInfiniteStrategy.LOC_BUY_LEG`): 가격만 cap으로 낮추고 수량은 쿼터 예산(원장 예수금/4) ÷ cap으로 재산정한다(`ReverseModePosition.quotaBuyQuantity` — 별지점 경로와 공용). 일반모드 cap과 같은 예산 보존 방식이다. 리버스 plan의 상태는 원장 예수금만 담은 `PlanState.ReverseInfinite`이고, `capBuyOrders`가 leg로 일반모드 사다리 재구성보다 먼저 분기하며 미리보기는 `displayPosition()`(null)으로 회차·기준가를 내보내지 않는다. 별지점이 5거래일 종가 평균이라 급락 구간(리버스 진입 구간)에서 종가와 벌어지기 쉽다
  - 예산 소진 판정(`isQuotaBuyExhausted` → 동일 수량 MOC 매도 전환)은 계획 시점에 cap 전 가격(별지점 − 0.01)으로 정해진다 — cap 후 가격이면 1주를 살 수 있는 날도 MOC 매도로 간다(현행 유지)
- **보정 주문 (전후반 공통)**: cap 경로 전용이 아니라 `InfiniteStrategy.buildOrders`가 일반모드 BUY(base) 바로 뒤에 상시 붙이고(isFinalRound·리버스 제외), cap 재산정 시 base와 함께 다시 계산한다. `CORRECTION_ORDER_COUNT`(=3)회 LOC 1주 추가
  - 가격 = `unitAmount / (누적수량 + 1)` (FLOOR, scale=2) — `buildOrders`에서도 `trimCorrectionsToBudget`을 적용한다 — 매 회 직전까지 추가된 주문 수량 합산 기준
  - 누적수량이 0이면 해당 회차 skip
  - 접수는 보정 주문을 마지막에 한다(`TradingOrderExecutor.placeEach`가 `INFINITE_CORRECTION_*`를 뒤로 안정 정렬) — 증권사는 접수 시 지정가 × 수량 전체를 주문가능금액에서 묶으므로(체결은 단위금액 안에서 끝나도) 예수금이 모자라면 거절이 보정에만 생기고 base는 접수된다. 미리보기 `accountCashCheck.correctionBuyUsd`는 `requiredBuyUsd` 중 보정 주문 지정가 합계(신규 + 저장된 PLANNED, SUBMITTING 제외)다
  - 보정 합계가 원장 예수금(`position.deposit()`)을 넘으면 `InfiniteStrategy.trimCorrectionsToBudget`이 뒤쪽 보정(03→02→01)부터 생략 — base(수량·가격)는 불변, 지정가 합계가 원장 밖이면 원장 상한 판정이 BUY 전체를 매일 거절해 잔고가 그대로 남고 리버스모드(isFinalRound) 진입도 못 하는 교착이 되기 때문
  - `StrategyLedgerBudget.fit`은 원장 한도가 전체 BUY를 못 담을 때 `CycleOrderStrategy.fitBuysToBudget`(재캡의 `BuyOrderPriceCapper`도 호출, DCA override 없음)으로 1회 축소(INFINITE=보정 생략, VR=싼 단부터 rung 단위 절단·병합 단 수량 축소·bootstrap 수량 축소, PRIVACY=비싼 매수부터 수량 축소)해 한도 안이면 축소안을 승인·저장하고, base조차 못 담을 때만 거절한다
  - 접수 직전 재캡(`capIfNeeded`)의 원장 가드: 재캡이 BUY 총액을 늘리지 않으면(PRIVACY 가격 치환 등) 이미 승인된 범위 안이라 그대로 반영한다. 늘리면 `capIfNeeded`가 아무것도 반영하지 않고 true를 반환하고, `TradingOrderExecutor.applyCap`이 `StrategyLedgerBudget.remaining(cycle, date)`(같은 날 저장된 PLANNED·SUBMITTING·PLACED BUY 차감 후 한도)를 예산으로 다시 호출한다 — capper가 자기 스코프 원본 PLANNED BUY를 되돌려 더하고, 예산 초과분은 `fitBuysToBudget`으로 축소하며 축소로도 못 담으면 재캡을 생략하고 기존 PLANNED를 유지한다. 증권사 live 잔고 조회는 없다. 이 구간(원장 조회→재캡 커밋)은 계좌별 JVM 락(`AccountBudgetLock`)으로 직렬화하고 접수는 락 밖에서 한다(계좌 사이 병렬, 계좌 안 순차). 같은 락이 배치 `TradingCandidatePlanner`의 계좌별 태스크의 판정~PLANNED 커밋도 감싼다 — 락이 없으면 같은 사이클의 판정과 재캡이 같은 한도를 이중으로 쓴다. 백테스트는 VR 사다리·bootstrap이 전략 잔고(pool) 이내로만 생성돼 한도 초과 자체가 없어 축소 훅을 타지 않는다
- 재산정 결과가 모두 비어있으면 BUY 주문 전체 제외 (log.warn)
- 재캡 멱등성: 전체 취소·재저장(`applyBatchCap`) 직전에 같은 사이클·거래일의 활성 주문(PLANNED 취소 대상 제외, SUBMITTING·PLACED)과 같은 슬롯은 `TradingOrderSlots.creatable`로 걸러 이미 접수된 leg(예: 평단가 매수①)를 다시 만들지 않는다
- 재실행 중복 방지: 가격·원장이 바뀐 재실행은 leg 구성이 달라져 이미 저장된(PLANNED 포함) 몫이 다른 leg 이름으로 다시 나온다. `TradingOrderSlots.creatable`이 배치·재캡·미리보기에서 같은 규칙으로 거른다.
  - INFINITE(`conflictsWithExisting`): 마감 base 매수·매도 구성이 같은 방향의 기존 주문과 다르면 마감 후보(보정·매도 포함)를 모두 내지 않고 기존 주문을 유지한다. 구성이 같으면 빠진 leg(취소분 포함)를 보충한다. 전반 ①②의 한쪽만 접수·잔존한 채 병합으로 바뀌면 나머지 절반은 그날 사지 않는다. 매도까지 보는 이유: 투자금 추가로 리버스가 풀린 날 리버스 매도와 일반 매도가 함께 나가지 않게 한다
  - VR(`excludeCoveredBuys`): 캡 병합으로 단 번호가 밀리므로 leg가 겹치는 단을 뺀 나머지에 총수량 상한(이번 사다리 수량 − 같은 접수 시점의 저장된 수량)과 금액 상한(`remainingBudget` − 저장된 BUY 금액, 사이클 매수 한도 `poolLimit` 초과 방지)을 걸어 비싼 단부터 낸다
  - 재캡: 다시 만들 수 없으면(`cannotRebuild` — INFINITE는 접수된 leg와 재산정 구성이 다르거나 기본 매수 없이 보정 매수만 PLANNED로 남았을 때, VR은 같은 접수 시점의 단이 일부 접수된 뒤 — 접수 뒤 취소 포함) 남은 PLANNED 주문의 가격만 캡으로 낮춘다(leg·수량 유지). VR을 다시 만들면 병합으로 당겨진 단 번호가 접수된 leg와 겹쳐 남은 수량이 빠진다
  - VR 취소 단: 증권사 접수 뒤 취소된 단은 같은 시점의 다른 매수가 열려 있으면 이미 낸 몫으로 보아 재실행·재캡·미리보기가 되살리지 않는다(`TradingOrderSlots.withCancelledRungs`, `StrategyCapability.buysFormLadder`). 열린 매수가 하나도 없으면(정지·일괄 취소 뒤 재개) 사다리를 새로 낸다. 정지 때 이미 체결됐거나 취소에 실패한 단이 PLACED·SUBMITTING으로 남아 있으면 개별 취소와 구분할 수 없어 그날은 나머지를 내지 않는다. 접수 전(PLANNED) 취소는 재캡의 취소와 구분되지 않아 대상이 아니다. INFINITE·PRIVACY는 취소한 leg를 재실행이 다시 낸다. DCA는 다시 내지 않는다 — 규칙마다 거래일당 한 번만 판정하고(`dca_execution`), 그 주문이 취소·거절돼도 그날은 건너뛴다
- INFINITE BUY는 항상 AT_CLOSE라 `capIfNeeded(StrategyType.INFINITE, atOpen=true, ...)`은 실질 no-op — 전략별 분기 대칭성 유지 목적으로만 존재

#### PRIVACY 전략 (StrategyType.PRIVACY)
- 신규 후보는 원장 상한 판정 전에 cap 초과 BUY 가격만 교체한 금액으로 한도를 검증하며, 이 단계에서는 영속화하지 않는다.
- 트리거: PLANNED BUY 주문가 중 하나라도 `currentPrice × 1.05`(`PriceCapPolicy`) 초과 시 (`capIfNeeded(StrategyType.PRIVACY, ...)`)
- **수량 재산정 없음** — cap 초과 BUY 주문가만 `currentPrice × 1.05`로 교체, 수량은 FIDA 원본 유지 (`PrivacyCycleOrderStrategy.capBuyOrders()`)
- `TradingOrderExecutor.placeOrders()`: PRIVACY는 `needsCapCheck()`가 기본값(항상 true)이라 `PlanState` 유무 가드 대상이 아니며(`applyCap`의 skip 가드는 INFINITE/VR가 override한 `needsCapCheck()`에서만 실질적으로 걸림) 항상 `capIfNeeded` 호출
- `TradingService`: PRIVACY도 `startPrice = price`로 `CycleState`에 전달
- PRIVACY BUY도 항상 AT_CLOSE라 `capIfNeeded(StrategyType.PRIVACY, atOpen=true, ...)`은 실질 no-op (대칭성 유지 목적)
- PRIVACY의 `capability().capsIndividualOrders() = true` — 값이 바뀐 행만 개별 취소·재저장(`BuyOrderPriceCapper.applyIndividualCap`), 변하지 않은 행은 DB에 그대로 둔다

#### VR 전략 (StrategyType.VR)
- bootstrap 주문(LOC+AT_CLOSE, `PriceCapPolicy.capFor(referencePrice)` = referencePrice×1.05)은 사다리 공식과 무관한 별도 산정식이라 보정 대상에서 제외한다 — BUY 중 하나라도 `OrderType.LOC`이면 이번 배치 전체를 bootstrap으로 판별해 skip(`VrCycleOrderStrategy.isVrBootstrapShaped`, private static — `capBuyOrders()` 내부에서 호출)
- 사다리(LIMIT+AT_OPEN) BUY만 보정 대상: cap 초과 시 기존 buyOrders 인자 없이 `VrPosition`+cap만으로 `VrStrategy.buildCappedBuyOrders()`가 사다리 전체를 자기완결적으로 재생성 — poolLimit·pool 한도 내로 자연 재수렴
- AT_CLOSE 스코프(`capIfNeeded(StrategyType.VR, atOpen=false, ...)`)는 사이클+거래일 전체 PLANNED BUY를, AT_OPEN 스코프(`atOpen=true`)는 `findAtOpenPlannedByCycleAndDate`로 사다리 BUY만 조회 — bootstrap이 같은 사이클에 공존해도 스코프 밖이라 자연히 제외됨
- VR의 `capability().capsIndividualOrders()`는 false — 사다리 전체 취소·재저장(`BuyOrderPriceCapper.applyBatchCap`). 일부 단이 접수된 뒤만 예외(위 "재실행 중복 방지"의 재캡)
