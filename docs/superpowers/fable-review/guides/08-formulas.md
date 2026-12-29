# 지침서 08. 매매 공식 — 기준 문헌 대조 판정

> **실행 세션은 먼저 맨 끝의 8절 "실행 전 보정"과 `00-roadmap.md` 9절(공통 규칙)을 읽는다.** 본문과 다르면 그쪽이 우선한다. (2026-11-14)

작성 2026-11-12 (Fable). 기준 문헌: `docs/reference/quantstack/`(quantstack.app 정리본, 2026-11-11 수집). 대조 전수표: `findings/08-formula-diff.md`(차이 약 40행). 이 문서는 그중 주문 가격·수량에 영향을 주는 항목을 Fable이 코드로 직접 확인하고 판정한 결과다.

사용자 결정은 3절에 확정돼 있다(2026-11-12). F1·F3·F4·F6은 실제 주문이 바뀌므로 4절의 T7(변경 전후 주문 미리보기 확인)을 거쳐 배포한다.

## 0. 전제와 한계

- quantstack은 원저작자와 무관한 제3자 해설 사이트다. 정리본은 "규칙 요약(A절)"과 "계산기 로직(B절)"만 근거로 쓰고, 사이트 운영자의 구현(C절)과 해설(D절)은 참고로만 썼다.
- 직접 읽은 코드: `matching/domain/model/InfinitePosition.java`, `ReverseModePosition.java`, `VrPosition.java`, `matching/domain/strategy/InfiniteStrategy.java`, `ReverseInfiniteStrategy.java`, `docs/agents/modules/tradingcore/trading-formulas.md`.
- 읽지 않은 것: `VrStrategy`·`VrCycleRolloverService` 본문, PRIVACY·DCA(문헌에 없는 KISTA 고유 전략), 사이클 재시작 금액, 백테스트 엔진, 리버스모드 단위 테스트. VR 판정은 `VrPosition`과 서브에이전트 대조표에 기댄다.
- 수치 시뮬레이션은 하지 않았다. 아래 수식 유도는 손으로 한 것이다.

## 1. 판정 요약

| # | 항목 | 문헌 | KISTA | 판정 | 권고 |
|---|---|---|---|---|---|
| F1 | 별% 자릿수 | 14.25% 등 소수 유지 | 1%p 단위로 반올림 | **결함** | 고친다 |
| F2 | T 정의 | 누적 가산 | 원장에서 매일 재계산 | 의도된 변형, 수식상 동등 | 유지, 문서에 명시 |
| F3 | LOC 0.01 위치 | 매수 별−0.01, 매도 별 | 일반모드는 매수 별, 매도 별+0.01. 리버스는 문헌과 같음 | KISTA 내부 비일관 | 문헌 방식으로 통일 |
| F4 | 첫 매수 | 1회분 전액을 종가 +10~15% 큰수 LOC | 절반은 전일 종가, 절반은 +15%(접수 전 cap 1.05) | 문헌 의도와 다름 | 전액 큰수로 바꿀지 결정 |
| F5 | 전반전 절반 배분 | 절반·절반(자투리 배분은 문헌 불명확) | 평단 쪽 먼저, 최소 1주 보장 | 허용 범위 | 유지 → 2026-11-15 변경: 카페 원문 예시가 별지점 쪽 먼저라 그 순서로 바꿨다(`trading-formulas.md` 1-3) |
| F6 | 일반모드 최종회차 MOC 1/4 매도 | 4.0은 쿼터손절을 리버스모드로 대체 | 리버스 플래그 없이 최종회차면 보유의 1/4을 MOC 매도 | 4.0 이전 방식의 잔재 의심 | 도달 가능성 확인 후 리버스 첫날 규칙으로 교체 |
| F7 | VR의 V 갱신식 | `V + P/G + C` | `V + P/G + C + (평가금−V)/(2√G)` | 버전 불일치 | 어느 식을 쓸지 결정 |
| F8 | VR 기본값 | 인출식 G 20→30, pool 한도 75/50/25% | 인출식 G 40→50, pool 한도 100/75/10% | 기본값 차이(사용자 입력으로 변경 가능) | 문헌값으로 맞출지 결정 |
| F9 | VR 주문 사다리 | 목적지는 V. 주문표 산식은 문헌에 없음 | 밴드 경계 ÷ 보유 수량 계단식 | 문헌 불명확 | 유지 |
| F10 | 리버스 세부(진입 추가 조건, 예산 소진 시 MOC, 종료 `≥`, 별지점 5행) | 일부 불명확 | KISTA 고유 처리 | 허용 범위 | 유지, 문서에 "KISTA 고유"로 표시 |

## 2. 항목별 근거

### F1. 별%를 금액 자릿수로 반올림한다 (결함)

`InfinitePosition.priceOffsetRate()`가 결과를 `Currency.USD.amountScale()`(=2)로 반올림한다. 이 값은 금액이 아니라 비율(0.1425)인데 금액용 자릿수를 써서 0.14가 된다.

```java
return ticker.getTargetProfitRate()
        .multiply(BigDecimal.ONE.subtract(BigDecimal.valueOf(roundFactor)))
        .setScale(Currency.USD.amountScale(), HALF_UP);   // 비율을 소수 2자리로 = 1%p 단위
```

- 문헌 계산기 검증값(TQQQ 40분할, 평단 50, T=1): 별% 14.25%, 별지점 57.13. KISTA는 14%, 57.00.
- 오차는 평단의 최대 ±0.5%p다. 평단 50달러면 LOC 주문가가 최대 0.25달러 어긋난다.
- 같은 반올림 때문에 전·후반 경계가 밀린다. `trading-formulas.md`가 "SOXL 20분할 currentRound≥9.76부터 후반으로 판정된다"고 적어 둔 것이 이 증상이다. 증상을 문서화했을 뿐 원인은 그대로다.
- `constraints.md`는 "비율·퍼센트 자릿수는 금액 자릿수와 별개"라고 규정한다. 이 코드는 그 규칙에도 어긋난다.
- `currentRound()`도 같은 뿌리다. 비율인데 `amountScale`로 나눠 소수 2자리가 된다.
- 단위 테스트(`InfinitePositionTest.java:52`)가 이 반올림을 기대값으로 고정하고 있다: `priceOffsetRate` 0.17, 주석 "0.20 × (1 - 2×1.33/20) = 0.1734 → scale=2 반올림 0.17", 기준가 23.40(반올림이 없으면 23.47). 테스트가 결함을 지키고 있는 상태다.

권고: `priceOffsetRate`와 `currentRound`는 반올림하지 않거나 충분한 자릿수(소수 6자리 이상)로 두고, 가격(`referencePrice`)에서만 2자리로 반올림한다. 전·후반 판정은 `currentRound`와 `divisionCount/2`의 비교로 바꾼다(경계 T=n/2는 지금처럼 후반).

### F2. T를 저장하지 않고 원장에서 재계산한다 (유지)

문헌 4.0은 T를 누적 가산하고 1회 매수금을 `잔금 ÷ (분할수 − T)`로 정한다. KISTA는 `currentRound = 매입액 ÷ unitAmount`, `unitAmount = (예수금 + 매입액) ÷ 분할수`다.

두 방식은 1회 매수금에서 정확히 같다. KISTA의 R을 T 자리에 넣으면:

```
잔금 ÷ (n − R) = D ÷ (n − n·C/(D+C)) = D·(D+C) ÷ (n·D) = (D+C) ÷ n = unitAmount     (D=예수금, C=매입액)
```

T의 변화도 매수에서는 같다. 리버스 쿼터매수(예수금의 1/4 매수)를 넣으면 `R' = R + (n − R)/4`로 문헌의 `T + (n − T) × 0.25`와 일치한다. 매도에서는 실현 손익만큼 분모가 달라져 문헌의 ×0.75·×0.95와 근사로만 같다.

KISTA 방식의 이점: 상태를 저장하지 않아 어긋날 일이 없고, 투자금 추가·인출과 부분 체결이 자동으로 반영된다(문헌은 부분 체결 처리가 불명확하다). memory `project_infinite_sizing_reviewed`의 기존 결론(원장 기반 재계산 유지)을 재심해도 같은 결론이다.

할 일은 문서뿐이다. `trading-formulas.md`에 "KISTA는 4.0의 누적 T 대신 원장 파생 T를 쓴다. 1회 매수금은 동등하다"와 위 유도를 적는다.

### F3. LOC 주문가의 0.01 위치가 모드마다 다르다

문헌: 매수점 = 별지점 − 0.01, 매도점 = 별지점(같은 종가에서 매수·매도가 함께 체결되지 않게 하는 장치).

- 일반모드(`InfiniteStrategy.addCommonSellOrders`): 매수 = 기준가, 매도 = 기준가 + 0.01.
- 리버스모드(`ReverseInfiniteStrategy.buildOrders`): 매수 = 별지점 − 0.01, 매도 = 별지점.

같은 문제를 두 모드가 다르게 풀었다. 영향은 종가가 경계와 1센트 이내일 때뿐이지만 일관성 위반이다. 문헌 방식(리버스모드 쪽)으로 통일한다. F1과 같은 테스트를 고치므로 함께 처리한다.

### F4. 첫 매수가 절반만 체결될 수 있다

문헌: 보유 0일 때는 "무조건 1회 매수"가 의도다. 1회분 전액을 종가보다 10~15% 높은 가격에 LOC로 낸다.

KISTA: 보유 0이면 평단 자리에 전일 종가를 넣고 전반전 규칙을 그대로 탄다. 절반은 전일 종가 LOC, 나머지는 전일 종가 × 1.15(접수 직전 cap으로 현재가 × 1.05) LOC다. 그날 종가가 전일 종가보다 높으면 앞의 절반은 체결되지 않는다. 상승일에 시작하면 첫 회차가 절반만 들어간다.

권고: 보유 0이면 1회분 전액을 단일 LOC로 내고 가격은 cap(현재가 × 1.05)에 맡긴다. 문헌의 "큰수"는 증권사 가격 제한을 피하는 실무 장치라 비율 자체는 규칙이 아니다.

### F5. 전반전 절반 배분 (유지)

문헌 본문은 "절반은 별지점, 절반은 평단"까지만 말한다. 자투리를 어느 쪽에 주는지는 사이트 구현에만 있다(별지점 먼저). KISTA는 평단 먼저, 최소 1주 보장이다. 문헌이 정하지 않은 부분이라 유지한다.

### F6. 일반모드에 남은 최종회차 MOC 1/4 매도

`InfiniteStrategy.buildLateStageOrders`는 `isFinalRound()`이면 보유의 1/4을 개장 시 MOC로 판다. 4.0은 쿼터손절을 없애고 리버스모드(첫날 보유의 1/10 또는 1/20 MOC)로 대체했다.

정상 흐름에서는 마감 체결 후 리버스 플래그가 먼저 켜져 다음 날은 리버스 전략이 주문을 만든다. 그래서 이 분기는 드물게만 탄다(플래그가 꺼진 상태에서 계획 시점에 최종회차가 되는 경우: 장중 인출, 보유를 가진 채 등록 등). 탔을 때는 4.0과 다른 수량(1/4 대 1/10~1/20)을 판다.

운영 DB 조회(2026-11-12, 읽기 전용): `INFINITE_MOC_SELL` leg 주문은 0건이다. 리버스 첫날 `REVERSE_INFINITE_MOC_SELL`은 1건(2026-07-31), 예산 소진 `REVERSE_INFINITE_QUOTA_MOC_SELL`은 0건이다. 즉 이 분기는 운영에서 한 번도 타지 않았다. 남은 확인은 코드상 도달 경로다. 도달 가능하면 리버스 첫날 규칙으로 바꾸고, 도달 불가면 분기를 지운다.

### F7. VR의 V 갱신식에 문헌에 없는 항이 있다

`VrPosition.nextValue`: `V' = V + pool/G + recurringAmount + (평가금 − V)/(2√G)`. 문헌(VR 5.0, 2022년 4월 공개): `V' = V + P/G + C`.

추가 항은 평가금이 V보다 높으면 V를 더 올리고 낮으면 더 내린다. G=10이면 차이의 약 16%, G=20이면 약 11%가 매 사이클 V에 반영된다. V가 달라지면 밴드와 사다리 가격 전부가 달라진다.

코드 주석은 이 식을 "실력공식"이라 부른다. 5.0 이전 버전의 식으로 보이지만 정리본에는 이전 버전 규칙이 없어(사이트가 5.0만 싣는다) 확인하지 못했다. **어느 쪽이 맞다고 단정할 근거가 없다.** 5.0을 따르기로 하면 항을 지우고, 지금 식을 의도적으로 쓰는 것이면 "KISTA는 VR 5.0이 아니라 실력공식 버전을 쓴다"고 문서에 적는다.

### F8. VR 기본값

| 유형 | 문헌 시작 G | KISTA 시작 G → 상한 | 문헌 pool 한도 | KISTA 한도 초기 → 하한 |
|---|---|---|---|---|
| 적립식 | 10 | 10 → 20 | 75% | 100% → 50% |
| 거치식 | 10 | 10 → 20 | 50% | 75% → 50% |
| 인출식 | 20 (이후 30) | 40 → 50 | 25% | 10% → 10% |

KISTA는 적립·거치에서 문헌보다 공격적이고 인출에서 보수적이다. 전부 등록 시 사용자가 바꿀 수 있는 기본값이라 주문 로직의 결함은 아니다. 자동 램프(유예 52주 뒤 52주마다 G +1 — 2026-12-12 26주에서 변경, 한도 −5%p)는 문헌의 "1년 단위로 점진 조정" 권고를 자동화한 KISTA 확장이다. 기본값을 문헌에 맞출지만 정하면 된다. 기존 전략은 등록 시점 값이 저장돼 있어 영향받지 않는다.

### F9. VR 사다리 (유지)

문헌은 "목적지는 V"라고만 하고 주문표 산식이 없다. KISTA는 `매수가(m) = 하단 ÷ (보유 + m − 1)`, `매도가(s) = 상단 ÷ (보유 − s + 1)`로 1주씩 계단을 만든다. 가격이 한 계단 움직일 때마다 1주를 거래해 평가금을 밴드 경계에 붙이는 방식이다. 문헌이 정하지 않은 부분이고 2주치 예약 주문이라는 운용과 맞아 유지한다.

### F10. 리버스모드 세부 (유지)

- 진입 추가 조건 `referencePrice > deposit`(기준가로 1주도 못 사면 진입): 문헌에 없지만 주문 자체가 불가능한 상태를 처리하는 실무 조건이다.
- 쿼터매수 예산 소진 시 같은 수량을 MOC 매도: 문헌에 없는 KISTA 고유 동작이다. 손실 확정을 앞당긴다. 의도된 것으로 보고 유지하되 문서에 "KISTA 고유"로 표시한다.
- 종료 조건이 `≥`(문헌 "보다 커지면"): 종가가 임계와 정확히 같은 날만 다르다.
- 별지점이 "5거래일"이 아니라 "저장된 최신 5행": 보통 같고, 사이클 초반에는 5행 미만 평균이 된다.

진입 `unitAmount > deposit`은 문헌의 `T > n − 1`과 수식상 같다(`(D+C)/n > D ⟺ n·C/(D+C) > n − 1`). 첫날·둘째 날 매도 수량(`보유 ÷ (n/2)`)과 쿼터매수(`예수금/4`)도 문헌과 같다.

## 3. 사용자 결정 (2026-11-12 확정)

| # | 결정 | 내용 |
|---|---|---|
| F1 | **진행** | 별%·currentRound 반올림 제거. 진행 중인 INFINITE 전략의 LOC 주문가가 평단의 최대 0.5%p 달라지고 전·후반 경계가 정확히 n/2가 된다 |
| F3 | **진행** | 일반모드 LOC를 매수 별−0.01, 매도 별로 통일 |
| F4 | **진행** | 보유 0일 때 1회분 전액을 단일 LOC로 |
| F6 | **진행** | 일반모드 최종회차 MOC 1/4 분기: 도달 경로 확인 후 교체 또는 삭제(운영 발생 0건) |
| F7 | **KISTA 유지** | VR은 실력공식을 쓴다. 근거: 소유자 글 `docs/reference/laor/vr-velog.md`(원본 https://velog.io/@narafu/VR , 원저작자 라오어 카페 글 인용). 코드(`VrPosition.java:70-86`)가 글의 실력공식과 일치함을 확인했다. quantstack은 기본공식만 싣는다 |
| F8 | **KISTA 유지** | VR 기본값은 현재 코드 값을 유지한다 |

출처 위계: 원저작자 카페 글(로그인 필요로 수집하지 못함) > 소유자 velog 글 > quantstack 제3자 해설. 무한매수법은 velog 글이 없어 quantstack이 기준이다. (2026-12-14 보정: 이후 카페 글 요약 `docs/reference/laor/infinite-v4.md`를 수집해 무한매수법도 카페 원문이 기준이다 — `docs/reference/README.md`)

### F8 참고: 소유자 글과 코드의 기본값 차이

F8은 유지로 확정됐다. `findings/13-vr-velog-diff.md`에서 소유자 글의 값과 코드 기본값이 8건(2026-12-12 G 변경 주기가 맞춰져 지금은 7건) 다르게 나왔고, **사용자가 코드(KISTA) 값이 맞다고 확인했다(2026-11-12).** 기본값은 운영 판단으로 언제든 바뀔 수 있는 값이라 공식 문서에서 "변경 금지"로 다루지 않는다. 아래 표는 기록용이다.

| 항목 | velog 글 | 코드 기본값 |
|---|---|---|
| 인출식 시작 G | 20 | 40 |
| ~~G 변경 주기~~ | 매년 +1 | ~~52주 유예 뒤 26주마다 +1~~ → 2026-12-12 52주마다 +1로 바꿔 글과 같아짐(차이에서 제외, 지금 7건) |
| 거치식 pool 한도 시작 | 90% | 75% |
| 인출식 pool 한도 시작 | 80% | 10% |
| 적립식 pool 한도 도달값 | 75% | 하한 50% |
| 인출식 pool 한도 도달값 | 25% | 10% |
| pool 한도 감소 시작 | 유예 언급 없음 | 52주 유예 뒤 |
| 인출금 상한 | 월 시드의 0.5% | 4주당 1%까지 허용 |

일치: 적립·거치 G 10, 밴드 ±10/15/20(기본 15), 적립 시작 한도 100%, 거치 도달 한도 50%, 감소 단위 5%p·6개월.

## 4. 실행 계획 (결정 뒤)

공통 규칙: 공식 변경은 동작 변경이다. 리팩토링 커밋과 섞지 않는다. 변경마다 "문헌 검증값을 기대값으로 한 테스트"를 먼저 쓰고(실패 확인) 고친다. 백테스트(`stats/domain/backtest`)가 같은 커널을 쓰므로 함께 바뀐다.

| # | 태스크 | 모델 | 완료 판정 |
|---|---|---|---|
| T1 | F1: `priceOffsetRate`·`currentRound` 자릿수 수정, 전·후반 판정을 회차 비교로. 테스트 기대값을 문헌 계산기 값(B3절: T=1 14.25%·57.13, T=10 7.50%·53.75, T=20 0%·50.00, T=21 −0.75%·49.63, T=40 −15%·42.50)으로 교체 | Opus | `./gradlew :trading-core:test --tests 'com.kista.tradingcore.matching.*' 2>&1 \| grep -E "FAILED\|BUILD"` |
| T2 | F3: 일반모드 LOC 가격 위치 변경. `canSkipOrderComputation` 등 leg·가격에 의존하는 판정이 깨지지 않는지 확인 | Opus | 같은 명령 + trading 서비스 테스트 |
| T3 | F4: 보유 0일 때 주문 구성 변경. cap 경로(`buildCappedBuyOrders`)와 보정 주문 부착이 새 구성에서도 맞는지 확인 | Opus | 같은 명령 |
| T4 | F6: 운영 DB 읽기 전용 조회로 `INFINITE_MOC_SELL` 발생 이력 확인 → 도달 경로 분석 → 교체 또는 삭제 | Opus | 조사 결과를 이 문서에 추기 |
| T5 | F7·F8: 코드 변경 없음. `trading-formulas.md`의 VR 절에 "실력공식 사용, 근거 `docs/reference/laor/vr-velog.md`"를 적고 `VrPosition.nextValue` 주석에 같은 근거 경로를 단다 | Sonnet | 문서 검토 |
| T6 | 문서: `trading-formulas.md`를 "문헌 규칙 / KISTA 변형과 이유 / KISTA 고유 요소" 3단으로 다시 쓴다. "변경 금지" 문구는 "변경 시 이 문서와 테스트를 함께 고친다"로 바꾼다. VR 기본값 표(유형별 G·pool 한도·램프 주기)는 공식이 아니라 운영 기본값 절로 분리하고 "운영 판단으로 바뀔 수 있음"을 명시한다. `findings/08` 6절의 문서·코드 불일치 8건을 반영한다. cap 1.05 재평가 서술과 memory `project_infinite_correction_followups`의 모순을 정리한다 | Sonnet | 문서 검토 |
| T7 | 배포 전 확인: 진행 중인 전략에 대해 변경 전후 다음 거래일 주문 미리보기를 나란히 뽑아 사용자에게 보여준다(운영 DB 읽기 전용 + 로컬 계산) | Opus | 사용자 확인 |

배포 시점: 매매 시간대 밖. T1~T4는 한 번에 배포한다(같은 전략의 주문가가 여러 번 바뀌지 않게. T4도 주문 코드 변경이다 — 7절 "T7 배포 승인").

## 5. 재심한 과거 결정

| 결정 | 재심 결과 |
|---|---|
| `trading-formulas.md` "변경 금지 SSOT" | 문구를 바꾼다. 금지 때문에 F1 같은 결함이 "문서화된 동작"으로 굳었다 |
| memory `project_infinite_sizing_reviewed`(매수금은 원장 기반 재계산, 변경 불필요) | 유지(F2). 근거를 수식으로 보강했다 |
| memory `project_infinite_correction_followups`(보정·cap 후속은 트리거 조건부) | 유지. cap 1.05는 문헌에 없는 KISTA 고유 요소이고 이번 대조 범위 밖이다 |
| 리버스모드 별지점 "변경 금지" | 유지(F10) |

## 6. 하지 말 것

- 사용자 결정 없이 공식을 바꾸지 않는다.
- F1을 고치면서 `amountScale` 사용처를 일괄 치환하지 않는다. 금액에는 맞는 자릿수다. 비율에 쓰인 곳만 고친다(`grep -rn "amountScale" matching/`으로 전수 확인 후 항목별 판정).
- 실계좌 통합 테스트로 검증하지 않는다.

## 7. 실행 기록 (S2, 2026-11-13)

### T4(F6) 도달 경로 분석 결과
일반모드 최종회차 분기(`InfiniteStrategy.buildLateStageOrders`의 `isFinalRound`)는 **도달 가능**하다. 리버스 플래그는 마감 리포트에서만 켜지므로, 계획 시점에 플래그가 꺼진 채 `isFinalRound`가 되는 경로가 셋 있다.
1. 보유를 가진 채 등록: `StrategyCreationPersister:78`이 개장 행 detail을 `reverse=false`로 저장한다. 보유 대비 예수금이 작으면 첫 계획부터 최종회차다.
2. 리버스 종료 직후: `InfinitePosition.nextReverseMode(true)`는 종가 회복만 보고 `isFinalRound`를 보지 않는다. 예수금이 여전히 1회분보다 작으면 다음 날 일반모드가 이 분기를 탄다.
3. 마감 리포트 뒤 계획 전 원장 변경: 인출(`CapitalLedgerService.withdraw`가 최신 행을 제자리 갱신)로 예수금이 줄면 플래그는 그대로인데 계획은 최종회차가 된다.
4. 종가 없는 마감 리포트: `nextReverseMode(false)`는 `prevClosePrice != null`을 요구해 종가가 null이면 플래그를 켜지 않는다. 다음 날 일반모드가 이 분기를 탄다.

운영 발생은 0건(2026-11-12 조회)이지만 경로가 있으므로 삭제하지 않고 **리버스 첫날 규칙으로 교체**했다: 수량 보유 ÷ (분할수/2)(`ReverseModePosition.calcMocSellQuantity` 재사용), 마감 MOC(`AT_CLOSE`, 리버스 첫날과 같은 접수 시점), leg는 출처 구분을 위해 `INFINITE_MOC_SELL` 유지, 최소 1주(보유 < 분할수/2이면 0주가 돼 주문 0건 → 후보가 빠져 마감 리포트가 돌지 않고 플래그가 영영 켜지지 않는다). 리버스 첫날(`ReverseInfiniteStrategy.buildFirstDayOrders`)의 같은 0주 공백은 기존 동작이라 손대지 않았다. 교체 뒤 다음 날 첫날 MOC가 한 번 더 나가는 부작용은 `questions.md` Q-04. **사용자 결정(2026-11-13): 그대로 둔다** — 운영 발생 0건이고 매도량은 교체 전보다 줄었다. 첫날 판정 보강(Q-04 ②)과 소량 보유 0주 공백은 이 지침서 범위 밖이다.

### T7 배포 승인
진행 중 INFINITE 2건의 변경 전후 주문 비교(`questions.md` Q-05)를 사용자가 확인하고 **배포를 승인했다(2026-11-13)**. 두 건 모두 수량·최종회차·리버스 진입 판정은 같고 LOC 가격만 바뀐다.
- 범위: T1~T4(`66213af3c`~`1050a42e3`)를 한 번에 배포한다. T4도 주문 코드 변경이라 함께 묶는다.
- 시점: 마감 리포트 뒤·22:00 개장 배치 전.
- 배포 직전 확인(읽기 전용 SELECT): 그 거래일의 INFINITE BUY 주문(PLANNED·SUBMITTING·PLACED)과 열린 AT_OPEN `INFINITE_MOC_SELL`이 0건. 0건이 아니면 배포하지 않는다(옛 가격 행이 하루 유지되거나 옛 MOC와 이중 주문이 난다).
- push는 사용자가 요청할 때 한다(승인은 내용에 대한 것이다).

## 8. 실행 전 보정 (2026-11-14 — 본문과 다르면 이 절이 우선)

공통 규칙은 `00-roadmap.md` 9절. 남은 것은 T7의 배포뿐이다. 2026-11-14 기준 `main`이 `origin/main`보다 12커밋 앞서 있어 S2는 아직 배포되지 않았다. 배포 승인은 받았다(Q-05). push는 사용자가 요청할 때 한다.

배포 직전에 돌릴 확인(읽기 전용, `ssh kista-server`). 둘 다 0건이어야 한다. `<거래일>`은 그날 개장 배치가 쓸 KST 거래일이다.

```sql
-- ① 그 거래일의 INFINITE BUY 주문 중 아직 살아 있는 것
SELECT o.id, o.order_leg, o.status, o.price, o.quantity
FROM trading.orders o
JOIN trading.strategy_cycle c ON c.id = o.strategy_cycle_id
JOIN trading.strategy s ON s.id = c.strategy_id
WHERE s.type = 'INFINITE' AND o.direction = 'BUY' AND o.trade_date = '<거래일>'
  AND o.status IN ('PLANNED', 'SUBMITTING', 'PLACED');

-- ② 열려 있는 개장 선접수 MOC 매도
SELECT o.id, o.trade_date, o.status, o.quantity
FROM trading.orders o
WHERE o.order_leg = 'INFINITE_MOC_SELL' AND o.timing = 'AT_OPEN'
  AND o.status IN ('PLANNED', 'SUBMITTING', 'PLACED');
```

컬럼 이름과 `order_leg` 값은 2026-11-14에 엔티티(`OrderEntity`, `StrategyCycleEntity`, `StrategyEntity`)와 `InfiniteStrategy.java:200`으로 확인했다. 그 뒤 스키마가 바뀌었으면 고쳐 쓴다.

0건이 아니면 그날은 배포하지 않는다. 걸린 주문을 취소하거나 지우지 않는다. 다음 거래일 마감 리포트가 끝난 뒤(KST 07:00 이후) 다시 확인한다. 마감 리포트 시각은 `docs/agents/scheduler-time-table.md`.

배포 뒤 첫 개장 배치에서 볼 것: Q-05의 비교표에 있는 두 전략의 LOC 가격이 "후" 열과 같은지(현재가에 따라 cap 값은 다를 수 있다), 수량이 "전"과 같은지. 다르면 로드맵 9-5의 1번.

Q-04(리버스 첫날 MOC가 이틀 연속 나갈 수 있음)는 그대로 두기로 정해졌다. 운영에서 실제로 일어나면(같은 전략에 `INFINITE_MOC_SELL`이 연속 두 거래일) 관리자 알림 없이 지나가므로, 배포 뒤 첫 주에 위 ②를 `status = 'FILLED'`로 바꿔 한 번 본다. → 결과(2026-12-28 로컬 확인, 아래 "실제 발생" 조건인 연속 두 거래일 `INFINITE_MOC_SELL`→`REVERSE_INFINITE_MOC_SELL` `FILLED`로 조회): 11-14 이후 해당 사례가 없었고 동작은 이미 그대로 두기로 정해 닫는다(`questions.md` Q-04).

### 원문 재대조에서 나온 태스크 (2026-11-15 — `findings/28-formulas-vs-laor.md`)

기준 문헌이 quantstack에서 라오어 원문(`docs/reference/laor/`)으로 바뀐 뒤 다시 대조했다. 1절 표의 판정 중 원문 기준으로 바뀐 것은 F5(별지점 쪽 먼저 — `2fe2fa152`로 반영, 판정 유지)와 F10의 세 항목이다: 예산 소진 MOC는 KISTA 고유가 아니라 원문 규칙이고, 종료 `≥`와 별지점 5행은 "허용 범위"가 아니라 불일치다. F6은 결론은 그대로이고 근거가 바뀐다("4.0이 쿼터손절을 대체했다"는 원문 본문에 없다. 원문 R p.1의 진입 규칙이 근거다).

T8·T9는 공식 변경이라 6절대로 사용자 결정 없이 하지 않는다. 결정이 나면 4절의 공통 규칙(원문 값을 기대값으로 한 테스트 먼저, 리팩토링과 분리)과 로드맵 9-4(전후 비교표, 매매 시간대 밖 배포)를 따른다. `2fe2fa152`는 이 절차 없이 배포됐다. 같은 일을 되풀이하지 않는다.

| # | 태스크 | 모델 | 완료 판정 |
|---|---|---|---|
| T8 | 리버스 별지점을 "현재 사이클 원장 5행"이 아니라 "직전 5거래일 종가"로 계산한다(findings/28 I-1). 지금은 사이클 초반에 5행 미만 평균이 되고 등록 개장 행이 한 행을 차지한다. 종가 출처는 공용 시세 일봉(14 T3 전환 뒤에는 Alpaca)이고 조회 실패 시 지금 방식으로 떨어지는지, 그날 리버스 주문을 내지 않는지를 먼저 정한다. `BacktestEngine.STAR_POINT_WINDOW` 경로는 이미 종가 5개라 운영만 바뀐다. 사용자 결정(2026-11-15): ① 바꾼다. 결정 전 권고는 ①이다 — 보유를 가진 채 재등록한 전략이 바로 리버스에 들어가는 운영 사례(`01a1dcd7`)가 있다 | Opus | `./gradlew :trading-core:test --tests 'com.kista.tradingcore.trading.application.service.CycleOrderComputer*' 2>&1 \| grep -E "FAILED\|BUILD"` + 리버스 진행 전략의 전후 비교표 |
| T9 | 리버스 종료 조건을 원문대로 `종가 > round2(평단 × (1 − 목표수익률))`로 바꾼다(`ReverseModePosition.shouldExit`, findings/28 I-5). 종가가 임계와 정확히 같은 날만 달라진다. 사용자 결정(2026-11-15): ① 바꾼다. 권고는 ①(원문 문장이 분명하고 바꾸면 돈이 덜 움직인다)이지만 급하지 않다. T8과 같은 배포에 싣는다 | Sonnet | `./gradlew :trading-core:test --tests 'com.kista.tradingcore.matching.*' 2>&1 \| grep -E "FAILED\|BUILD"` |
| T10 | 문서만. `trading-formulas.md`에 ① 1-1의 종목 문장에 "원문은 TQQQ·SOXL만 다룬다. USD·MAGX와 30분할은 같은 일반식을 적용한 KISTA 확장" ② 2-2에 "V′의 pool은 적립·인출 반영 전 예수금(`VrCycleRolloverService`)" ③ 1-3 "일반모드 최종회차" 행에 "원문은 재진입 시 첫날 MOC 1회, KISTA는 2회가 될 수 있다(Q-04에서 유지)"를 넣는다. `bash .github/scripts/check-doc-budget.sh`를 돌린다 | Sonnet | 문서 검토 |

**T8·T9·T10 실행 결과(2026-11-15, S18)**: 사용자 결정 ①①(2026-11-15).
- T9: `ReverseModePosition.shouldExit`를 `>`로 변경(`InfinitePosition.nextReverseMode` 주석 동기화). 테스트 `shouldExit_strictlyGreaterThanThreshold`. 기존 단언·백테스트 골든 변경 없음.
- T8: `CycleOrderComputer`가 `AlpacaMarketDataAdapter.dailyCandles(심볼, lastBefore(거래일−1, 5, RAW))` 종가 평균을 별지점으로 쓴다. 조회 예외·5개 미만이면 기존 원장 행 평균 + warn(`BrokerCallGuard.tryGet`). 미리보기 경로(readOnly 트랜잭션)도 같은 조회를 쓴다 — 전일종가 조회와 같은 기존 구조.
- 테스트(`CycleOrderComputerTest`): `starPoint_usesAlpacaDailyCloses`·`starPoint_fallsBackToLedgerOnFailure`·`starPoint_fallsBackToLedgerWhenFewerThanFive`·`starPoint_notQueriedOnFirstReverseDay`. 변이 확인(일봉 경로 비활성화) 시 첫 테스트 실패 확인.
- T10: `trading-formulas.md` 1-1·1-3·1-4·1-7·2-2 반영. 백테스트 골든 변경 없음.
- 리뷰 후속: 미확정 당일 봉 제외, 저장된 매도 leg 가격 재사용.

하지 않기로 한 것(다시 제안하지 않는다): 아래 단계 3건과 지정가 22:00 접수는 2026-11-15 소유자 결정으로 유지, 가격 cap 1.05는 백로그 P-04의 재평가 대상, 최소 1주 보장은 주문 0건 정지를 막는 장치라 유지, VR 기본값은 2026-11-12 사용자 확인으로 유지.

### 2026-12-14 보정(매매규칙 문서 대조)
- 3절 출처 위계: 무한매수법 기준은 quantstack이 아니라 카페 원문 요약(`laor/infinite-v4.md`)이다.
- F8 표 G 변경 주기: 2026-12-12 gStepWeeks 기본값을 52로 바꿔 글(1년마다 +1)과 같아졌다. 차이는 7건이다.
- Q-04 감시 조회 ②(`order_leg = 'INFINITE_MOC_SELL' AND timing = 'AT_OPEN'`)는 지금 0건만 돌려준다. 일반모드 최종회차 MOC는 마감 접수(AT_CLOSE)이고 리버스 첫날 MOC leg는 `REVERSE_INFINITE_MOC_SELL`이다. 실제 발생은 같은 전략에 `INFINITE_MOC_SELL`과 다음 거래일 `REVERSE_INFINITE_MOC_SELL`이 둘 다 `FILLED`인지로 본다.
