# 매매·VR 공식 SSOT

이 파일의 공식은 단위 테스트로 고정돼 있다. 공식을 바꾸면 **이 문서와 테스트를 같은 작업에서 함께 고친다**(공식 변경은 동작 변경이다 — 리팩토링 커밋과 섞지 않는다). **자동 로드되지 않는다. 매매·VR 공식·VR 로직(`matching/`·`trading/`)을 건드리는 작업 전 반드시 Read한다.**

각 전략은 네 단으로 적는다.
- **문헌 규칙**: 원 저작자 규칙. 출처 위계는 원저작자 카페 글 > 소유자 velog 글 > quantstack 제3자 정리본(목록·위계 `docs/reference/README.md`). 무한매수법은 카페 원문(`docs/reference/laor/infinite-v4.md`), VR은 velog 글(`docs/reference/laor/vr-velog.md`)이 기준이다.
- **KISTA 변형과 이유**: 문헌 규칙을 KISTA가 다르게 구현한 곳. 이유가 없으면 결함이다.
- **KISTA 고유 요소**: 문헌에 없는 실무 장치.
- **운영 기본값**(4절): 공식이 아니라 운영 판단으로 바뀔 수 있는 값.

문헌 대조 이력·판정 근거는 `docs/superpowers/fable-review/guides/08-formulas.md`.

## 1. 무한매수법 4.0 (INFINITE)

### 1-1. 문헌 규칙 (`docs/reference/laor/infinite-v4.md` — 카페 원문)
- 1회 매수금 = 잔금 ÷ (분할수 − T). T는 매수 체결 시 누적 가산, 쿼터매도 시 ×0.75. 분할 20·30·40 권장.
- 별% = 목표수익률 × (1 − 2T/분할수). TQQQ 40분할이면 T마다 0.75%p씩 15% → −15%. 별지점 = 평단 × (1 + 별%), 소수 2자리. 원문은 TQQQ·SOXL만 다루고 20·40분할 식만 준다. USD·MAGX와 30분할은 같은 일반식을 적용한 KISTA 확장이다.
- 전반전(T < 분할수/2): 1회분 절반은 별지점 LOC, 나머지는 평단 LOC(원문 예시와 맞는 배분: 별지점 쪽 절반 내림 수량을 먼저 잡고 남은 금액을 평단 쪽에 — 절차 자체는 원문에 없고 사이트 코드 §C와 같은 해석. KISTA도 이 순서다). 후반전(T ≥ 분할수/2, 원문 명시): 1회분 전액 별지점 LOC. 둘 다 그 아래로 LOC 1주씩을 계속 건다(가격 = 1회분 ÷ (누적 수량 + k), 내림, 단계 수 제한 없음).
- LOC 매수점 = 별지점 − 0.01, LOC 매도점 = 별지점(같은 종가에서 매수·매도가 함께 체결되지 않게 하는 장치 — 이 이유는 원문이 아니라 quantstack 해설). 평단 LOC 매수는 −0.01 없음.
- 매도: 보유 1/4(내림) 별지점 LOC + 나머지 지정가(평단 × (1+목표수익률)), 지정가는 프리장 시작에 접수.
- 처음 매수(보유 0): 1회분을 종가보다 10~15% 높은 가격(큰수) LOC로 걸고 그 아래로 LOC 1주씩을 계속 건다.
- T > 분할수 − 1이면 리버스모드(잔금이 남아 있어도 진입). 4.0이 쿼터손절(1/4 MOC)을 리버스모드로 대체했다는 서술은 원문 본문에는 없다(카페의 다른 글 제목과 quantstack에만 있다).
- 리버스: 첫날 보유 ÷ (분할수/2) MOC 매도, 매수 없음. 이후 별지점(직전 5거래일 종가 평균) LOC 매도(보유 ÷ (분할수/2)) + 잔금/4 쿼터매수 LOC(별지점 − 0.01). 쿼터매수로 1주도 못 사면 첫날과 같은 MOC 매도. T는 매도 ×0.95(20분할 ×0.9), 매수 T + (n − T) × 0.25. 종가가 round2(평단 × (1 − 목표수익률))보다 커지면(`>`, 2026-11-15 `≥`에서 원문대로 변경) "그 날부터" 일반모드 복귀(당일·다음 날 여부는 원문 불명확), T를 승계한다.
- 계산기 검증값(`docs/reference/quantstack/infinite-buying-v4.md` B3, TQQQ 40분할 평단 50 — 별%·별지점은 원문 공식과 일치, T=20을 "전반"으로 붙인 계산기 라벨만 원문과 다르다): T=1 14.25%·57.13(매수 57.12), T=10 7.50%·53.75, T=20 0%·50.00, T=21 −0.75%·49.63, T=40 −15%·42.50. `InfinitePositionTest.starPoint_matchesReferenceCalculator`·`InfiniteStrategyTypeTest.locPrices_*`가 이 값으로 고정돼 있다.

### 1-2. 공식 (코드)
```
averagePrice = holdings==0 ? prevClosePrice(전일종가) : 평단  (평단 갱신은 scale=2 HALF_UP 단일 반올림 `AccountBalance.LEDGER_SCALE` — 4자리 중간값 금지: DB numeric(20,2) 재반올림과 이중 반올림이 생긴다)
purchaseAmount = averagePrice × holdings
totalAssets = deposit + purchaseAmount
unitAmount = totalAssets ÷ divisionCount  (금액 — scale=2 HALF_UP, 분모는 리터럴 20이 아닌 divisionCount)
currentRound(T) = holdings==0 ? 0 : purchaseAmount ÷ unitAmount  (비율 — 금액 자릿수로 반올림하지 않는다, 중간 scale=10, floor 없음)
priceOffsetRate(별%) = targetProfitRate × (1 − 2×T/divisionCount)  (비율 — 반올림하지 않는다)
referencePrice(별지점) = averagePrice × (1 + priceOffsetRate)  (가격 — scale=2 HALF_UP, 여기서만 반올림)
locBuyPrice = referencePrice − 0.01  (LOC 매수가)
targetPrice = averagePrice × (1 + targetProfitRate)  (scale=2 HALF_UP)
isFinalRound = unitAmount > deposit  또는  referencePrice > deposit
```
- `deposit` = 전략 원장 예수금(최신 `cycle_position.deposit` — `workflow-ledger-price.md` "전략별 원장 상한"). 브로커 잔고가 아니다.
- **전·후반 분기**: `T < divisionCount/2` → 전반, 그 외(경계 T = divisionCount/2 포함) → 후반.
- **첫 매수(holdings==0)**: LOC 매수 1건, 가격 = min(locBuyPrice, deposit), 수량 = max(1, floor(unitAmount ÷ 가격)), leg `INFINITE_FIRST_BUY`. 매도 없음. 보유 0이면 averagePrice = 전일종가라 locBuyPrice = 전일종가 × (1+targetProfitRate) − 0.01이 큰수 가격이다.
- **전반**: 수량은 별지점 쪽부터 정한다. LOC 매수②(locBuyPrice, 수량 max(1, floor(unitAmount/2 ÷ locBuyPrice))) + LOC 매수①(평단가, 수량 = (unitAmount − locBuyPrice×매수②수량) ÷ 평단 — 잔여 ≤ 0이면 없음, 아니면 최소 1주) + LOC 매도(holdings/4, referencePrice) + 지정가 매도(holdings − holdings/4, targetPrice, 개장 접수). 주문 목록 순서는 매수①→②.
- **후반, isFinalRound 아님**: LOC 매수(locBuyPrice, 수량 max(1, floor(unitAmount ÷ locBuyPrice))) + LOC 매도 + 지정가 매도(전반과 같음).
- **후반, isFinalRound**: MOC 매도 1건(holdings ÷ (divisionCount/2), 최소 1주, 마감 접수, leg `INFINITE_MOC_SELL`)만. 리버스 플래그는 마감 리포트에서만 켜지므로 플래그가 꺼진 채 최종회차가 된 날(보유 有 등록·리버스 종료 직후·리포트 뒤 인출·종가 없는 리포트)에 탄다.
- isFinalRound(리버스 진입)에 isEarlyStage 가드가 필요 없는 이유: holdings ≥ 1·원장 ≥ 0이면 전반부에서는 성립하지 않는다(전반 ⇒ 원장 > 매입액 ≥ 평단, 기준가 ≤ 평단×(1+targetProfitRate)).

### 1-3. KISTA 변형과 이유
| 항목 | 문헌 | KISTA | 이유 |
|---|---|---|---|
| T | 체결마다 누적 가산 | 원장에서 매일 재계산(`purchaseAmount ÷ unitAmount`) | 상태를 저장하지 않아 어긋날 일이 없고 추가·인출·부분 체결이 자동 반영된다. 1회 매수금은 수식상 같다: `잔금 ÷ (n − R) = D ÷ (n − n·C/(D+C)) = (D+C)/n = unitAmount`(D=예수금, C=매입액). 매수에 의한 T 변화도 같고(리버스 쿼터매수 `R' = R + (n−R)/4`), 매도는 실현 손익만큼 분모가 달라져 문헌의 ×0.75와 근사로만 같다 |
| 전·후반 경계 T = n/2 | 원문은 후반("절반 이상"). quantstack 계산기 표만 전반 | 후반 | 원문과 일치(차이 아님 — quantstack 계산기 라벨 오류) |
| 첫 매수 큰수 | 종가 +10~15%(원문 예시 +12%, 사이트 코드 +13%) | 전일종가 × (1+목표수익률) − 0.01을 접수 전 cap(현재가 × 1.05)이 낮춘다. 가격은 원장 예수금을 넘지 않는다 | 큰수는 증권사 가격 제한을 피하는 실무 장치라 비율은 규칙이 아니다. 원장 상한은 최소 1주 보장 수량이 원장을 넘어 매수 전체가 거절되는 교착을 막는다(1주 가드는 전일종가 기준) |
| 일반모드 최종회차 | (리버스로 넘어감) | 리버스 첫날 규칙 MOC를 일반모드가 낸다, 최소 1주 | 리버스 플래그가 체결 뒤 리포트에서만 켜지는 구조 때문. 다음 날 첫날 MOC가 한 번 더 나갈 수 있다(`fable-review/questions.md` Q-04). 원문은 재진입 시 첫날 MOC 1회, KISTA는 2회가 될 수 있다(Q-04에서 유지) |
| 전반 절반 배분의 자투리 | **별지점 쪽 먼저로 읽힌다**(원문 예시 1회 539.23·별지점 78.12·평단 69.75 → 별지점 3주·평단 4주) | 별지점 쪽 먼저, 최소 1주(같은 입력이면 별지점 3주·평단 4주) | 원문 예시와 일치. 2026-11-15 평단 쪽 먼저에서 바꿨다(지침서 08 F5의 유지 결정을 대체, 상한가 재계산 경로도 같은 순서). 검증: `InfinitePositionTest.earlyAllocation_matchesOriginalExample` |
| 아래 단계 LOC | 첫 매수·전반·후반 모두 1주씩 단계 제한 없이(예시 7~8단계) | 보정 3건(1-5) | 유지(2026-11-15 소유자 결정). 3단계가 평단 대비 약 −3%~−23%를 덮어 TQQQ 일간 변동 대부분이 들어오고 주문 건수가 적다. 대가: 종가가 사다리 아래로 깊이 빠진 날 1회분을 다 쓰지 못한다(전반 원문 예시에서 종가 40이면 원문 13주·KISTA 10주) |
| 1/4 수량 | 내림(원문 예시 141주 → 35주) | floor | 원문과 일치 |
| 지정가 매도 접수 시각 | 프리장 시작(서머타임 17시, 해제 18시 KST) | 장 개시 스케쥴러가 정규장 개장 시각(22:30·23:30 KST)에 접수(`scheduler-time-table.md`) | 유지(2026-11-15 소유자 결정). 매수·매도를 장 개시 배치 한 번에 접수해 단순하다. 대가: 17시~개장 프리장에서 목표가를 찍고 되돌아온 날 익절을 놓친다 |

### 1-4. KISTA 고유 요소
- **최소 1주 보장**: 전반 매수②(별지점)·매수①(잔여 > 0일 때)·후반 매수·첫 매수·최종회차 MOC.
- **리버스 진입 추가 조건** `referencePrice > deposit`: 기준가로 1주도 못 사면 진입. 진입 `unitAmount > deposit`은 문헌 `T > n − 1`과 같다(`(D+C)/n > D ⟺ n·C/(D+C) > n − 1`).
- **리버스 예산 소진**: 쿼터매수로 1주도 못 사면 같은 수량을 MOC 매도(`REVERSE_INFINITE_QUOTA_MOC_SELL`). 고유 요소가 아니라 원문 규칙이다(`laor/infinite-v4.md` 5절, quantstack에는 누락).
- **리버스 종료**: 종가 > round2(평단 × (1 − targetProfitRate)), holdings > 0, 체결 후 평단 기준(`ReverseModePosition.shouldExit`). 원문과 일치(2026-11-15 `≥`에서 변경). 투자금 추가 뒤 원장이 isFinalRound가 아니어도 종료한다(추가액 무관)(KISTA 고유 — 원문은 외부 자금을 넣지 않는다).
- **리버스 소량 보유**: 보유 < 분할수/2면 매도 0주(원문 내림 그대로). 주문 0건인 날도 마감 리포트가 상태를 넘긴다.
- **보정 주문·가격 cap**: 아래 1-5·1-6.

### 1-5. 보정 주문 (INFINITE 가격 캡 경로)
```
BUY 가격이 cap(currentPrice × 1.05, PriceCapPolicy)을 넘으면 cap 기준으로 첫 매수(보유 0, 단일 LOC — base 중 가장 비싼 주문 기준)/전반(①②)/후반(단일 LOC)으로 나눠 재산정한 뒤 보정 3건을 붙인다
보정 i(1~3) = LOC 매수 1주, 가격 = unitAmount ÷ (누적수량 + 1)  (scale=2, FLOOR — (누적수량+1)×가격 ≤ unitAmount), leg INFINITE_CORRECTION_01~03, 누적수량 0이면 생략
```
- 전반 재산정: cappedAvg = 첫 base 가격.min(cap), cappedRef = (매수② 가격, 매수②가 없던 날은 locBuyPrice).min(cap). 수량은 별지점 쪽(cappedRef)부터 잡고 나머지를 평단 쪽(cappedAvg)에 준다. 동가면 두 수량 합으로 병합(`INFINITE_EARLY_MERGED_BUY`), 분리 시 매수②는 항상, 매수①은 수량 > 0일 때만.
- cap과 무관하게 일반모드 BUY마다 `buildOrders`가 보정 3건을 부착한다(isFinalRound·리버스모드 제외, base BUY 바로 뒤·SELL 앞).
- 보정 합계가 원장 예수금을 넘으면 뒤쪽 보정부터 제거(`trimCorrectionsToBudget`). base는 줄이지 않는다.

### 1-6. 가격 cap 배수 1.05 경위
- cap은 원래 `currentPrice × 1.10`이었고 PRIVACY에도 같은 cap을 적용한다(현재가와 차이가 큰 지정가가 증권사 가격 범위 초과로 취소되는 것을 막기 위함 — 과거 Toss CLS 경매 사례). 1.05는 **정량 근거 없는 운영 판단값**이다(값은 4절).
- 2026-10-25 재평가는 "보정 leg가 붙은 날 = cap 발동일"로 표본(USD 36일)을 골랐는데, 보정은 cap과 무관하게 매일 붙으므로 이 식별법은 무효다. 그 표본에서 가장 비싼 base 매수가 미체결된 날이 1일뿐이었다는 관찰만 참고로 남는다. 재평가는 식별법을 새로 정한 뒤 다시 한다(백로그 — `fable-review/findings/05-frozen-decisions.md` P-04).

### 1-7. 리버스모드 별지점
```
starPointPrice = 직전 5거래일 종가 평균 — 공용 시세 일봉(`MarketDataClient.dailyCandles`, `lastBefore(거래일−1, 5, SPLIT)`)  (scale=2, HALF_UP)
대체 경로: 조회 실패·5개 미만이면 현재 사이클에서 INFINITE 상세(`reverse_mode`)가 있는 최신 cycle_position 5건(STAR_POINT_WINDOW — 마감 리포트·등록 개장 행. 수동 체결 보정 행은 체결가가 종가 자리에 들어가므로 제외)의 closingPrice 평균(null·0 이하 제외, 남는 값이 없으면 null) + warn. 주식분할 환산 행 자체는 5건에 세지 않고, 환산 행보다 먼저 만든 행은 그 분할 비율로 나눈 뒤 평균한다(여러 번이면 이어서)
LOC 매도 가격 = starPointPrice, 쿼터매수 LOC 가격 = starPointPrice − 0.01(TICK_SIZE)
```
- 원문과 일치(2026-11-15 원장 행 5건에서 변경), 대체 경로만 원장 행이다. 미리보기 경로도 같은 조회를 쓴다. 같은 거래일에 저장된 리버스 LOC 매도가 있으면 그 가격을 별지점으로 재사용한다(누락 매수 leg와 값이 어긋나지 않게). 일봉 조회는 확정 봉만 쓴다(마감+16분 전이면 진행 중인 오늘 봉 제외).
- 쿼터매수는 접수 전 가격 캡 대상이다: 주문가 = min(starPointPrice − 0.01, 현재가 × 1.05), 수량 = floor(round2(deposit/4) ÷ 주문가) — 상세 `workflow-capper.md`.
- 리버스모드 첫날은 별지점 없이 MOC 매도만 낸다 — 별지점은 2일차부터 계산(`InfiniteKind.computeStarPointPrice`).
- 백테스트(`InfiniteBacktestKind.STAR_POINT_WINDOW` = `SeedMarketInputs.CLOSES_BEFORE_START`)도 같은 5개 윈도우 — 두 값은 함께 바꾼다. 운영처럼 사이클 경계에서 비우지 않고, 시작 전 확정 종가 5개(분할 수정)로 미리 채운다(2026-12-20, 백테스트 검토 A9). 운영도 분할 조정(SPLIT) 일봉이라 분할을 걸쳐도 기준이 같다.
- 최신 N건 조회는 Pageable이 건수를 정하는 파생 쿼리로 한다. `findTopN…` 같은 숫자 없는 `Top`/`First`는 PartTree가 1건으로 고정해 별지점이 종가 1개로 계산된 적이 있다(`RepositoryLimitingQueryTest`가 재발 차단).

## 2. VR (밸류 리밸런싱)

### 2-1. 문헌 규칙 — 실력공식 (`docs/reference/laor/vr-velog.md` 3절)
KISTA는 VR 5.0 기본공식(`V' = V + P/G + C`, quantstack 정리본)이 아니라 소유자 velog 글의 **실력공식**을 쓴다(2026-11-12 사용자 결정, 지침서 08 F7). 두 식의 차이는 `(평가금 − V)/(2√G)` 항 하나다. 글에는 이 항의 유도·적용 조건이 없다(velog 대조 U2).

### 2-2. 공식 (코드)
```
lowerBand = V × (1 − bandWidth/100)  (scale=2, HALF_UP)
upperBand = V × (1 + bandWidth/100)  (scale=2, HALF_UP)
buyPrice(m)  = lowerBand ÷ (holdings + m − 1)  (scale=2, HALF_UP, m=1..20, divisor<1이면 skip)
sellPrice(s) = upperBand ÷ (holdings − s + 1)  (scale=2, HALF_UP, s=1..20)

V' = V + pool/G + recurringAmount + (평가금 − V) / (2√G)  (scale=2 HALF_UP, 중간 scale=10 — VrPosition.nextValue)
- V=0이면 기준 V를 평가금으로 대신한다 → V' = 평가금 + pool/G + recurringAmount(괴리항 0). 현금만으로 시작해 bootstrap으로 보유가 생긴 첫 롤오버에서 V'가 평가금보다 훨씬 작아져 다음 날 매도 사다리가 보유분 대부분에 시장가 아래 매도를 거는 문제를 막는다. 보유 0이면 평가금 0이라 결과가 같다. 운영 롤오버와 BacktestEngine이 같은 식을 쓴다
     평가금 = holdings × 종가
     pool = 적립·인출 반영 전 예수금(`VrRollover.decide`)
```
- **gradient(G)·poolLimitRate 램프**: 전략 최초 사이클 startDate부터 경과한 주수(weeks)에 따라 바뀐다. 값·기본값은 4절.
  - `gradientAt(weeks)`: `weeks < gGraceWeeks` → `initialGradient`; 이후 `gStepWeeks`마다 `+1`(고정, `StrategyVrDetail.G_STEP`), `gMax` 상한
    - `gStepWeeks=0`은 gradient 램프 자체를 비활성화(항상 `initialGradient` 유지) — 이때 `gMax`·`gGraceWeeks`는 무관해지므로 0 허용(등록·재설정 양쪽 `gStepWeeks > 0`일 때만 `gMax >= initialGradient` 강제)
  - `poolLimitRateAt(weeks)`: `weeks < pGraceWeeks` → `initialPoolLimitRate`; 이후 `pStepWeeks`마다 `-5%p`(고정, `StrategyVrDetail.POOL_LIMIT_STEP`), `poolLimitFloor` 하한(scale=2 HALF_UP)
    - `pStepWeeks=0`은 poolLimitRate 램프 자체를 비활성화(항상 `initialPoolLimitRate` 유지) — 이때 `poolLimitFloor`·`pGraceWeeks`는 무관해지므로 검증 없이 0 허용(등록·재설정 양쪽 `pStepWeeks > 0`일 때만 `0 < poolLimitFloor <= initialPoolLimitRate` 강제)
  - G·poolLimitRate 두 램프의 유예·단계주기는 서로 독립
  - weeks 재계산 시점: 램프 시계는 `strategy_cycle.vr_ramp_weeks`(사이클 시작 시점의 일정상 경과 주수, 최초 사이클 0)에 보관한다. 사이클 롤오버(`VrCycleRolloverService`)는 `현재 사이클 vr_ramp_weeks + intervalWeeks`(롤오버일이 여러 번 지났으면 지난 횟수만큼)를 새 사이클에 저장하고 그 값으로 G·pool 상한을 계산한다 — 앞당긴 롤오버일(일·월 → 토, 휴장 → 전날)이 아닌 일정으로 세므로 앞당김이 여러 번 쌓여도(예: 화요일 시작 2주 주기가 MLK 3일 + 성금요일 1일) 한 주 덜 세지 않는다. 다음 롤오버 예정값(`VrStrategyDetailService`)·백테스트(메모리 카운터)도 같은 규칙. 여기서 `intervalWeeks`는 현재 사이클이 열린 버전 주기(due일과 같은 주기)다 — 운영 중 재설정으로 주기를 바꿔도 지금 사이클 길이는 그대로라 활성 버전 주기를 더하면 어긋난다. 운영 중 재설정(`VrReconfigureService`)은 새 사이클을 열지 않으므로 램프 주수를 바꾸지 않고, 시작 전 재설정(in-place)은 현재 사이클 값을 그대로 쓴다. `vr_ramp_weeks`가 NULL인 행(컬럼 도입 전 이미지가 배포 사이에 만든 사이클)만 옛 계산으로 대신한다 — 롤오버·예정값은 `rampWeeksAtDue(최초 시작일, due일)`(일수 반올림), 재설정은 실제 경과 주수. 기존 행은 마이그레이션이 백필(시작일이 이전 사이클 due일 6일 전 ~ due일이고 이전 사이클과 같은 버전이거나 새 버전이 사이클보다 1분 넘게 먼저 발급됐으면 정기 롤오버 = 이전 값 + 주기, 그 밖의 사이클(통일 전 운영 중 재설정·자본 조정이 새 버전과 함께 한 트랜잭션에서 연 사이클) = 실제 경과 주수 내림 — 통일 뒤엔 시작 후 재설정이 버전만 미리 바꾸고 다음 정기 롤오버가 새 버전으로 열리므로 버전이 바뀐 것만으로는 판정하지 않는다). 사이클 진행 중엔 `strategy_cycle.vr_*` 스냅샷(gradient·poolLimitRate) 고정
- **`strategy_cycle.vr_pool_limit_rate`**(비율, 달러 아님)를 스냅샷 저장. poolLimit(달러)은 저장하지 않고 조회 시점에 개장 `CyclePosition.deposit × poolLimitRate`로 파생 — 첫 사이클은 `poolLimitRateAt(0)`, 롤오버·재설정 사이클은 `poolLimitRateAt(weeks)`를 저장
- rollover 시점: due일 = `cycle.startDate() + intervalWeeks`, 롤오버일 = due일 이전(당일 포함) 마지막 거래일(`SessionTradeDates.lastOpenOnOrBefore`, 캘린더 미적재로 못 찾으면 due일). `today ≥ 롤오버일`이면 롤오버하고, 평가 종가·옛 사이클 종료일·새 사이클 시작일은 모두 롤오버일
  - due일이 비거래일(KST 일·월 = 미국 토·일, 미국 휴장)이면 다음 거래일까지 기다리지 않고 직전 거래일 마감 리포트에서 미리 롤오버한다 — 늦게 돌면 평가일(직전 거래일) 종가에 실행일까지의 체결 잔고가 섞인다. 일·월 시작 전략은 첫 롤오버부터 토요일 사이클이 되고(토요일 등록과 같은 매매 세션), 휴장 due일이면 사이클 요일이 직전 거래일로 당겨진다
  - 장기 정지나 보류로 롤오버일이 여러 번 지났으면 가장 최근에 지난 롤오버일 하나로 한 번에 넘긴다(`VrRolloverSchedule`) — 평가는 그날 종가, 적립·인출은 1회만, 램프 주수는 지난 주기만큼 일정대로 더한다. 첫 주기는 사이클 버전, 그 뒤는 활성 버전 주기로 직전 롤오버일부터 이어 센다(쉬지 않고 돌렸을 때와 같은 날짜). 예정값 조회와 백테스트도 같은 규칙
  - 평가 종가 = 평가 세션(롤오버일의 미국 세션)의 확정 원주가 ÷ 분할일이 그 세션보다 뒤이고 이 전략에 반영(`APPLIED`)한 주식분할의 비율(여러 번이면 이어서). 분할 전 원주가에 환산된 보유 수량을 곱하면 평가금이 비율만큼 부풀기 때문이다. 반영한 분할이 없으면 원주가 그대로다. 주식분할 반영을 기다리는 전략은 롤오버를 미루고, 환산 뒤 마감 리포트가 같은 평가일로 따라잡는다
  - 종가 누락으로 롤오버가 밀리면 다음 매매일에 재시도하되 평가일은 롤오버일로 고정한다. 보류 해제, 정지 후 재개, 배치 실패로 롤오버일보다 늦게 실행될 때도 같다. 늦게 실행되면 롤오버일 종가에 실행일 보유량을 곱하는 근사가 남는다(→ `decisions.md` "밀린 VR 롤오버의 평가는 근사를 유지한다")
  - 백테스트(`VrBacktestKind.rolloverIfDue`)도 같은 규칙: 오늘 캔들이 due일 이후이거나 다음 캔들이 due일을 넘으면 오늘 롤오버
- 롤오버 판정 규칙의 위치: 보류 두 가지, V′, 적립·인출 반영 예수금, 새 G·poolLimitRate는 `VrRollover.decide`(matching 도메인) 한 곳에서 정하고 운영(`VrCycleRolloverService`, 잠금·조회·저장·알림)과 백테스트(`VrBacktestKind`, 상태 갱신·경고)가 함께 쓴다. 순서: 예수금 + 적립액 < 0 → 보류(`NEGATIVE_DEPOSIT`) → V′ 계산 → V′ ≤ 0 → 보류(`NON_POSITIVE_VALUE`) → 진행. 롤오버일 판정과 밀린 주기 처리는 각자 둔다(`VrRolloverSchedule`, 백테스트 `rolloverReached`)
- V′ ≤ 0이면 롤오버 보류 — 사이클 유지, 관리자·사용자 알림. V=0·holdings=0인 채로 롤오버가 진행되는 경우도 `nextValue()` 결과를 그대로 쓴다(예전 존재했던 "V 강제 0 유지" 가드는 폐기됨) — `pool/G+recurringAmount` 항으로 다음 사이클 V가 자연 성장하고, 실제 매수는 항상 pool/poolLimit 실측 잔고 한도 내에서만 이뤄지므로 과다지출 위험이 없다
- 롤오버 보류 알림: 보류 사유(인출 반영 후 예수금 음수, V′ ≤ 0)는 매 거래일 다시 판정하지만 알림은 보류가 시작되거나 사유가 바뀔 때만 관리자·사용자에게 보낸다. 마지막 사유는 `strategy_cycle.vr_rollover_hold_reason`에 저장하고 새 사이클은 NULL로 시작한다. 백테스트 경고도 같은 규칙

### 2-3. KISTA 고유 요소
- **주문 사다리**: 문헌은 "목적지는 V"까지만 말하고 주문표 산식이 없다. KISTA는 위 buyPrice/sellPrice로 1주씩 계단을 만든다(2주치 예약 주문 운용). 동일 가격 연속 rung은 수량 병합(매수), 매도는 모든 단이 1주라 하루 최대 20주다.
- **G·poolLimitRate 자동 램프**: 문헌의 점진 조정 권고(G는 1년마다 +1, Pool 한도는 6개월마다 5%p씩 — `laor/vr-velog.md`)를 자동화한 것.
- **bootstrap 진입 판정(`VrStrategy.buildOrders`)**: `firstCycle` 개념 없이 현재 상태만 본다. V=0이면 밴드가 0이라 사다리가 무의미하므로 보유 0일 때만 bootstrap 매수를 내고, 보유가 있으면 주문하지 않는다. V>0이면 매수 사다리를 만들고, 첫 유효 단(보유 0이면 m=2, 가격=lowerBand 그대로)조차 잔여예산을 넘어 비면 bootstrap 매수로 대체한다 — `nextValue()` 공식이 holdings와 무관하게 매 롤오버 V를 키우므로(`pool/G+recurringAmount` 항), 그대로 두면 V가 예산 대비 과도하게 커져 사다리로는 영원히 매수가 불가능해질 수 있기 때문
  - **holdings>0 드리프트 케이스**: 등록 시 V=전일 종가×수량(`StrategyCreationService` — `requireLatestClose`)으로 확립되지만, 이후 holdings가 늘지 않는 채로 롤오버가 반복되면(`nextValue()`가 holdings 무관하게 V를 계속 키움) 사다리 첫 유효 단(m=1, divisor=holdings)조차 잔여예산을 초과할 수 있다. 이 경우도 매수만 bootstrap(예산 내 캡 가격 LOC)으로 대체하고, 매도 사다리는 이 드리프트와 무관하게 정상 생성한다(전량 bootstrap 전환과 달리 매도까지 사라지지 않음)
- **bootstrap 잔여예산(`remainingBudget`)**: 원칙은 `poolLimit − poolUsed`(이번 사이클에 이미 매수 체결된 금액 차감). 단 `poolLimit`이 0(사이클 개장 시점 예수금 자체가 0이었던 완전 무일푼 시작이라 poolLimit이 그 사이클 내내 영구 고정)이면 DB상 예수금(`pool`, `cycle_position` 최신 스냅샷)을 그대로 상한으로 대신 쓴다. 어느 쪽이든 DB상 예수금은 넘지 않는다(`governanceLimit.min(pool)`). `poolUsed`가 실제 체결 기준이라 부분/미체결 여부와 무관하게 다음날 정확한 잔여예산이 재계산된다. 예산<=0이면 빈 주문(다음 롤오버에서 `nextValue()` 공식이 V를 자연 성장시킴 — 실제로 holdings가 생기면 이 판정 자체가 꺼지므로 별도 처리 불필요)
- bootstrap LOC 가격: `PriceCapPolicy.capFor(referencePrice)`(= referencePrice × 1.05, currentPrice 없으면 전일종가로 대체 가능) — 일반 매수 캡과 동일 기준 사용. 주문 수량은 잔여예산/가격 내림 정수. 원장 예산(`StrategyLedgerBudget.fit`)이 모자라면 floor(원장 예산 ÷ 가격)주로 줄이고 1주도 못 사면 그날 BUY를 거절한다(`VrCycleOrderStrategy.fitBuysToBudget`)
- 가격 캡: `buyPrice > currentPrice × 1.05`(`PriceCapPolicy`, INFINITE/PRIVACY의 `BuyOrderPriceCapper`와 공용) 이면 cap 가격으로 교체 — scale=2 HALF_UP (currentPrice=null이면 미적용). VR은 매수 사다리 생성 시점(`VrStrategy.buildBuyOrders`)에는 캡을 적용하지 않고, 접수 직전 `BuyOrderPriceCapper`가 `VrCycleOrderStrategy.capBuyOrders()`를 거쳐 `VrStrategy.buildCappedBuyOrders()`로 재산정한다 — INFINITE/PRIVACY와 동일한 공통 보정 경로(전략별 다형성 디스패치는 `CycleOrderStrategy.capBuyOrders()`)
- 등록 검증: `initialValue`, `initialDeposit`, `recurringAmount` null은 0으로 취급
  - 적립식(`recurringAmount > 0`): 초기 V와 초기 시드가 모두 0이어도 등록 가능
  - 거치식/인출식(`recurringAmount <= 0`): `initialValue + initialDeposit > 0` 필수
  - 인출식(`recurringAmount < 0`): `initialValue + initialDeposit >= abs(recurringAmount) × 100 × (4 / intervalWeeks)` 필수 — 운영 중 재설정으로 `recurringAmount`를 인출식으로 바꾸는 경우도 `VrReconfigureService`가 동일 규칙 재검증
- **개장 금액 계약**: `initialDeposit` = 사이클 개장 USD pool(개장 `CyclePosition.deposit`에서 사이클 시작 뒤 그 행에 in-place로 들어간 현금 추가·인출 이력을 되돌린 값, `VrOpeningPool`), `startAmount` = 개장 예수금 + 개장 보유분 시장가, `poolLimit` = 개장 pool × `poolLimitRate` (scale=2 HALF_UP). 보유분 시장가를 pool에 포함하지 않는다.
- **종료 금액 계약**: VR 롤오버 `endAmount` = 마감 예수금 + 보유분 종가 평가액(scale=2 HALF_UP). 운영 중 재설정·투자금 조정은 사이클을 종료하지 않는다.
- **롤오버 잔고 기준**: 롤오버는 사이클 행을 잠근 뒤(`lockForUpdate`) 최신 포지션 잔고와 사이클 V를 다시 읽어 V′·종료금액·승계 잔고를 계산한다(같은 트랜잭션에서 사이클 교체). 마감 리포트 마커가 커밋된 뒤 롤오버 전에 들어온 투자금 추가·인출을 놓치지 않기 위해서다 — 잠금 뒤에는 그 사이클이 아직 열린 최신 사이클인지 다시 보고, 다른 실행이 이미 롤오버했거나 닫혔으면 건너뛴다. 활성 버전도 다시 보고, 준비하는 사이 재설정됐으면 잠금을 풀고 새 버전으로 처음부터 다시 계산한다. 롤오버 중 들어온 조정은 잠금을 기다렸다가 새로 열린 사이클을 한 번 더 잠가 그 사이클 잔고로 검증·처리한다(`CapitalLedgerService.lockLatestOpenCycle`, 잠시 뒤 다시 누른 것과 같은 결과). 사이클이 닫히기만 했으면 "진행 중인 사이클이 없어" 거절한다.
- **운영 중 재설정** (`PUT /api/trading-cycles/{id}/vr-config`, `VrReconfigureService`): 밴드폭·주기·적립금·램프 파라미터 수정만 다룬다. 새 `strategy_version`만 발급하고 현재 사이클·잔고·V·미체결 주문은 그대로 둔다 — 새 버전은 다음 롤오버(`VrCycleRolloverService`)부터 반영된다(2026-12-12 변경, 예전엔 강제 롤오버). 롤오버·배치 주문 저장·투자금 조정과 같은 사이클 행 잠금(`lockLatestByStrategyId`)을 잡은 뒤 읽기·검증·저장을 한다. 기다리는 동안 새 사이클이 열렸거나 첫 개장이 지났으면 그 상태로 다시 판정한다. 개장 배치는 주문을 계산한 뒤 사이클 버전이 바뀌었으면 저장하지 않고 알린다. 밴드폭은 0 초과 100 미만이어야 한다(`VrRampValidator`, 등록·백테스트 공용). VR 전용, 소유권 검증 필수
  - 롤오버: due일은 현재 사이클이 열린 버전의 주기로 계산하고, 새 사이클의 버전·V′ 적립금·G·poolLimitRate는 활성(최신) 버전 값으로 계산한다. 그날 주문 밴드도 사이클 버전 기준이라 롤오버 전까지 바뀌지 않는다
  - 시작 전 재설정(`!VrCycleStart.startedAt` — 개장 pool의 시작 전 조정과 같은 경계, 아래 poolLimit 항목)은 첫 사이클의 버전을 바로 교체하고 사이클 VR 상세(G·poolLimitRate, V 유지)를 다시 스냅샷한다(`CycleSnapshotCreator.reconfigureVrCycleBeforeStart`, startDate·startAmount·잔고 유지, 램프 weeks는 최초 사이클 기준(음수면 0), 새 사이클 시작 알림 없음)
  - 램프 시계(경과주수)는 재설정해도 리셋하지 않음 — 시작 전 재설정(in-place)은 현재 사이클 `vr_ramp_weeks`를 그대로 쓰고(NULL 행만 최초 사이클 startDate부터 실제 경과 주수), 시작 후 재설정은 사이클 VR 상세를 건드리지 않는다. 다음 롤오버의 램프 주수는 현재 사이클 `vr_ramp_weeks` + 사이클이 열린 버전 주기(due일과 같은 주기, 롤오버일이 더 지났으면 그 뒤 주기는 활성 버전 주기로 더한다)
  - 인출식 적립금으로 바꾸면 현재 V + 예수금이 인출 하한(`|r| × 100 × 4 / intervalWeeks`) 이상인지 재검증한다
- **VR 투자금 추가·인출** (`capital-injection`·`capital-withdrawal`, 다른 전략과 같은 `CapitalLedgerService` 경로, 마감 리포트 창 검사 포함): 현재 사이클 안에서 바로 반영하고 새 사이클·주문 취소·롤오버 일정 변경이 없다
  - 예수금 추가·인출: deposit만 증감, V 불변. 인출은 체결 전 매수 약정을 뺀 가용 예수금 이내
  - 주식 추가 +N주: `holdings+=N`, `avgPrice` 가중평균(매수단가 미입력 시 현재가), `V += N × 현재가`(계좌 증권사 현재가, 트랜잭션 밖 조회). 단 V=0인데 보유가 이미 있으면(현금 시작 후 첫 롤오버 전) V를 0으로 둔다 — 추가분만 V로 잡으면 매도 사다리가 보유 전량을 헐값에 내므로, 첫 롤오버가 평가금 기준으로 V를 정한다(`VrPosition.nextValue`)
  - 주식 인출 -N주: `V = V × 남은 수량/기존 수량`(`VrValueAdjustment`, 밴드 안 위치 유지·음수 불가 — 예전 `V −= N×현재가`는 평가금이 V보다 크면 음수), 잔여 평단가 유지, 원금은 평단 원가만큼 감소(롤오버 뒤 가격이 내려 평단 원가가 시작 금액보다 크면 `startAmount`는 0에서 멈추고 인출은 허용). 0주가 되는 인출은 거절, 인출 가능 수량 = 보유 − 체결 전 매도 − 리포트 전 취소 매도 체결분
  - 인출식 적립금 전략은 인출 후 V + 예수금이 인출 하한 이상이어야 한다
  - poolLimit(개장 pool × rate)은 다시 계산하지 않는다 — 사이클 중 예수금 추가·인출은 날짜와 상관없이 다음 롤오버 pool부터 반영. 롤오버 당일처럼 개장 행이 최신 행이라 in-place 조정이 개장 예수금을 바꿔도, 주문 계산·조회 응답은 INJECT/WITHDRAW 이력(그 행 id)을 되돌려 개장 pool을 쓴다(RESET은 개장 원장을 다시 정한 것이라 유지). 단 사이클 시작 전 조정(`VrCycleStart.startedAt` — VR 시작 전 재설정과 같은 경계)은 되돌리지 않는다: 첫 거래 전에 넣은 돈은 첫 사이클 pool에 바로 잡힌다. 최초 사이클은 첫 매매 거래일 세션의 개장 시각(`SessionTradeDates.firstSessionOpenAfter`)부터 시작이라 시작일 저녁·주말·휴장일 조정도 시작 전이다. 롤오버로 열린 사이클은 조정 시각의 거래일에서 `!hasStartedBy`로 보고, 세션은 KST 날짜가 시작일인 조정만 읽는다(`SessionTradeDates.tradeDateResolver`, 호출 단위로 날짜당 1회). 첫 개장 시각이나 그 세션 행이 미적재·검증 실패면 거래일 규칙·04:30 KST 경계로 폴백해 상세·목록·주문 계산을 막지 않는다

## 3. PRIVACY (KISTA 고유 — 문헌 없음)
- **주문 방식**: PRIVACY 전략은 매수·매도 모두 장마감 30분 전 LIMIT VWAP(메리츠 35)으로 접수한다, 등록은 MERITZ·MOCK만. FIDA 기준표의 LIMIT 주문을 `PrivacyStrategy.executionType`이 `LIMIT_VWAP`(지정가 + 접수부터 장마감까지 VWAP 분할 체결)으로 바꾸고, 토스 등 미지원 증권사는 등록 단계에서 400으로 막는다(`StrategyCapability.supportedBrokers`).
- **배수(자산비)** (`PrivacyStrategy.multiple` — 운영 주문 계획·미리보기·백테스트 공용): 배수 = `ourAsset ÷ fidaAsset`, 소수 2자리 FLOOR. `ourAsset` = 예수금 + 보유 × P, `fidaAsset` = (FIDA `current_cycle_start` + `current_cycle_realized_pnl` − FIDA 보유 × FIDA 평단) + FIDA 보유 × P. P는 공용 시세(Alpaca) 전일 종가(배치 조회가 실패하면 그 계좌 현재가 — `workflow-ledger-price.md` "시세 출처")다. `cycle_position.closing_price`는 수동 체결 보정의 체결가가 섞여 쓰지 않는다. FIDA 보유가 0이고 평단이 null이면 보유 항은 0이다. 무효(`PrivacyValuationException`)는 `fidaAsset ≤ 0`, `ourAsset ≤ 0`, FIDA 보유 > 0인데 평단 null, P가 필요한데 null일 때다 — 배치는 해당 전략만 격리하고 관리자에게 알리며, 미리보기는 `PRIVACY_BASE_BLOCKED`, 백테스트는 경고만 남기고 그 세션 주문을 건너뛴다. BUY 가감·SELL cap·버림 보정은 이 배수를 입력으로 쓸 뿐 공식은 그대로다. 추가 투입·인출은 최신 행 예수금을 바꾸므로 다음 계산 배수에 자동 반영된다. 예시(2026-11-11 운영 검증): P 56.20, 우리 자산 33814.11, FIDA 자산 661.13 + 6294.40 = 6955.53 → 배수 4.86, 계획 BUY 11주 기준 가감 후 BUY 45주. 2026-11-11 사용자 승인으로 고정 배수(start_amount ÷ currentCycleStart)에서 자산비 배수로 변경했다.

## 4. 운영 기본값 (공식 아님 — 운영 판단으로 바뀔 수 있다)
값을 바꾸는 것은 공식 변경이 아니다. 기존 전략은 등록 시점 값이 저장돼 있어 영향받지 않는다(가격 cap 제외).

| 값 | 현재 | SSOT |
|---|---|---|
| 무한매수 분할수 | 20/30/40, 기본 20 | `StrategyDefaults.DEFAULT_DIVISION_COUNT`, `StrategyType.capability()` `divisionCounts`, RuntimeSettings |
| 종목별 목표수익률 | `StrategyTicker.getTargetProfitRate()` | `StrategyTicker` |
| 매수 가격 cap 배수 | 1.05(1-6 경위) | `PriceCapPolicy.CAP_MULTIPLIER` |
| PRIVACY 최소금액 | FIDA `current_cycle_start` × 0.5 — 배수 0.5면 FIDA 2주가 우리 1주다. 그보다 작으면 버림으로 빠지는 주문이 늘어난다. 서버는 알리기만 하고 등록·시드 수정은 UI가 막는다 | `PrivacyCycleOrderStrategy.minRequiredDeposit` |
| PRIVACY 매도가 확인 알림 | 전일 종가보다 30% 넘게 낮은 매도가(비싼 매도는 보지 않는다) | `PrivacyBaseGuard.SELL_PRICE_ALERT_RATIO` |
| 무한매수 재등록 최소금액 계수 | 현재가 × 분할수 × 2 | `InfiniteCycleOrderStrategy.MIN_DEPOSIT_FACTOR` |
| VR 밴드폭 | 허용 10/15/20, 기본 15(%) — 카페 밴드폭 백테스트의 권고와 같다(`laor/vr-velog.md` 9-1) | `RuntimeSettings` `bandWidth` |
| VR 램프 | 아래 표 | `VrRampInput.withDefaults()`/`VrRampValidator` |

VR 램프 초기값·램프 파라미터 8개는 전략 등록 시 사용자 입력(`StrategyVrDetail`: `initialGradient/gGraceWeeks/gStepWeeks/gMax/initialPoolLimitRate/pGraceWeeks/pStepWeeks/poolLimitFloor`)이고, 생략 시 recurringMode(적립/거치/인출) 표 + 유예 52주·단계 gradient 52주/poolLimitRate 26주로 채운다(SSOT `VrRampInput.withDefaults`, UI는 메타 `vrRampDefaults`를 쓴다). 등록(`StrategyCreationService`)·재설정(`VrReconfigureService`, 검증만)·백테스트(tradingcore.stats `BacktestService`/`BacktestEngine`)가 공유한다.

| recurringMode | initialGradient | gMax | initialPoolLimitRate | poolLimitFloor |
|---|---|---|---|---|
| 적립(`recurringAmount>0`) | 10 | 20 | 1.0 | 0.5 |
| 거치(`recurringAmount==0`) | 10 | 20 | 0.75 | 0.5 |
| 인출(`recurringAmount<0`) | 40 | 50 | 0.1 | 0.1 |

소유자 velog 글의 값과 7건 다르다(인출 시작 G 20, 거치 pool 한도 90% 등 — 표는 지침서 08 3절. 처음엔 G 변경 주기까지 8건이었는데 2026-12-12 gStepWeeks 52 변경으로 글과 같아졌다). 2026-11-12 사용자가 코드 값이 맞다고 확인했다. 카페 백테스트 글은 G를 "1년마다 +1"로 올리라고 하는데 KISTA 기본값도 유예 52주 뒤 52주마다 +1이다(2026-12-12 사용자 요청으로 gStepWeeks 기본값 26→52, pStepWeeks는 26 유지). 인출식 시작 G 40은 글의 "최소 /20~/30"보다 보수적이다. 둘 다 같은 확인 범위의 운영 판단 값이다.

## 5. 통계 원금 (매매 공식 아님)
Stats는 `startAmount`가 아니라 `strategy_cycle.open_amount`(개장 시가 평가 — 개장 예수금 + 개장 보유분 시장가, DCA는 초기 보유 원가)에 추가·인출 이력을 더해 원금으로 쓴다(CQ-67). 매매 계산은 `open_amount`를 읽지 않는다. 개장 시점엔 두 값이 같고, 추가·인출은 `startAmount`만 바꾼다. 시드 수정도 `startAmount`만 바꾸고 `open_amount`는 그대로 두며, 원장 차액을 `cycle_capital_event` RESET으로 남긴다(CQ-69 — 원금 이중 계상 방지). VR 재설정은 2026-12-12부터 금액을 바꾸지 않아 RESET을 남기지 않는다. 그 전에 VR 시작 전 재설정이 남긴 RESET 행의 원금 차액은 원가 기준이다: 예수금 ± 주식 추가 수량 × 입력 단가 − 인출 수량 × 평단. 기존 행은 trading V17이 첫 스냅샷 종가로 백필했다(종가가 없거나 보유 0이면 `start_amount − 이력 합계`).
