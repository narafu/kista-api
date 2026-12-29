# 지침서 06. 배치 오케스트레이션 — 긴 메서드와 대기를 단계와 판정표로

> T4·T5·T7의 설계는 [06-t4-t7-design.md](06-t4-t7-design.md)가 우선한다(2026-12-23). D3은 대상 코드가 없어 폐기했다.

> **실행 세션은 먼저 맨 끝의 11절 "실행 전 보정"과 `00-roadmap.md` 9절(공통 규칙)을 읽는다.** 본문과 다르면 그쪽이 우선한다. (2026-11-14)

작성 2026-11-12 (Fable). 근거 측정: `findings/03-parallel-structures.md` C·D절과 비일관 5번, `findings/05-frozen-decisions.md` S-25·C-02·C-30. 직접 읽은 코드(조기 마감 커밋 `9e542baf7`~`d3d78b0b3` 반영 상태): `TradingCloseScheduler`(239줄), `TradingOpenScheduler`(111), `TradingBatchResumer`(144), `TradingService`(485), `DstInfo`(161), `SessionTradeDates`, `KstTradeDates`, `MarketSessionTimes`, `CryptoDcaRunner`·`CryptoDcaScheduler`·`CryptoDcaRoundExecutor`.

> **2026-11-14 갱신**: 코인 매매를 전부 삭제한다(`15-crypto-removal.md`). 2-6절, T6, D2의 "코인 틱 핑은 그대로"는 대상이 없다. `CLOSE_REPORT` 창 시작은 `closeAt + 20분`으로 바뀐다(`14-market-data-provider.md` D3 — 무료 통합 시세가 15분 지연). 접수 직전 현재가 재조회(`reloadPlacementPrices`)는 T2·T3 뒤에 지운다(14의 T7).

**이 지침서는 실제 주문 경로를 바꾼다. 세 레포 지침서 중 위험이 가장 크다.** 단계마다 운영 배포 후 2거래일을 관찰하고 다음으로 간다.

## 1. 현재 구조와 문제

### 1-1. "언제 무엇을 실행할지"가 일곱 곳에 있다

| 위치 | 갖고 있는 판단 |
|---|---|
| `TradingCloseScheduler` | 거래일별 예약 맵, 접수 창 3종(`ORDER_MARGIN` 30분, `PLACEMENT_MARGIN` 10분, `MANUAL_WINDOW` 90분), 단계(phase)에 따른 분기(`runAutomatic`), 하트비트 대체 핑, 정지 전략 합류 |
| `TradingOpenScheduler` | cron 22:00, `canRun`(거래일·시각 경과 판정), 휴장일 핑, `LocalTime.of(4, 30)` 2회 |
| `TradingBatchResumer` | 요일·시각으로 저녁/자정 이후 구분, 마감·개장 재개 여부를 **스케줄러와 따로** 다시 판정 |
| `TradingService` | 체크포인트 기록, 주문 시각·마감 시각·개장 시각까지 `sleep`, 인터럽트 문구, 조기 반환마다 DONE 기록 |
| `DstInfo` | 시각 모델 두 벌: DST 고정 시각표(`calculate`, `immediateOpen`, `forOpenBatch`)와 실제 세션 기반(`forCloseSession`). 마감 30분 전·10분 후 값이 여기에도 있다 |
| `KstTradeDates`(shared) | 거래일 경계 = 04:30 고정 |
| `SessionTradeDates` → `MarketSessionTimes.nextTradeDate` | 거래일 경계 = 그날 실제 마감 30분 전 |

- 같은 값이 여러 번 적혀 있다: 04:30이 5곳(`DstInfo`, `KstTradeDates`, `TradingBatchResumer`, `TradingOpenScheduler` 2회), 22:00이 2곳, 마감 30분 전이 3곳(`TradingCloseScheduler.ORDER_MARGIN`, `DstInfo.forCloseSession`, `MarketSessionTimes.TRADE_DATE_SWITCH_MARGIN`).
- **거래일 경계 규칙이 호출처마다 다르다.** 미리보기·수동 실행·VR 재설정·DCA 요약은 세션 기반(`SessionTradeDates.nextTradeDate`), 개장 배치·개장 스케줄러·재개는 04:30 고정(`DstInfo.nextTradeDate`). 조기 마감일(마감 KST 02:00~03:00)의 02:30~04:30 구간에서 두 규칙이 다른 거래일을 답한다.
- 개장 배치는 DST 시각표(`forOpenBatch`)로, 마감 배치는 실제 세션으로 돈다.

### 1-2. 배치가 스레드를 잡고 잔다

- 개장: cron 22:00 → (KIS DCA 개장 전 접수) → 개장 시각까지 30분 또는 90분 `sleep` → 계획·접수.
- 마감: 예약 콜백(마감 30분 전) → 계획·접수 → 마감 10분 후까지 약 40분 `sleep` → 리포트.
- 그 사이 배포가 있으면 인터럽트 → 관리자 알림 → 기동 후 `TradingBatchResumer`가 체크포인트를 보고 이어간다.

체크포인트(`STARTED → PLANNED → PLACING → PLACED → DONE`)가 이미 있으므로 배치는 사실상 시각으로 구동되는 상태 기계다. 그런데 구현은 "잠을 포함한 긴 메서드 하나"와 "재개용 경로"의 두 벌이다.

- 리포트: 정상 경로는 메모리의 `placedStates`를 쓰고(`reportAll`), 재개·정지 전략은 DB에서 다시 조립한다(`rebuildPlacedStates` → `reportRebuilt`). 같은 일을 하는 두 경로다.
- 락 TTL이 2~3시간인 것도 잠 때문이다.
- `TradingService.executeBatch(contexts)`(주문 시각 대기 포함 경로)는 스케줄러가 더 이상 부르지 않는 것으로 보인다. 스케줄러는 `executeBatchNow`와 `resumeCloseReport`만 호출한다. 남은 호출처는 `TradingExecutionFacade.executeBatch`뿐이다(실행 세션이 grep으로 확정).

### 1-3. 스케줄러 3개가 같은 골격을 각자 갖는다

`serialExecutor.run` → `schedulerLockService.tryRun/takeOver` → `jobRunner.run(label, buildAll, useCase::x)` → 완료 시 `heartbeatPort.pingX()` → 실패 시 `errorReportPort`. 세 클래스 합 494줄이고 의존이 12·11·6개다.

### 1-4. DCA 실행 파이프라인이 둘이다

- 주식 DCA: `TradingService` 공통 배치(개장·마감), 입력 수집은 `DcaPlanInputCollector`(194줄).
- 코인 DCA: 10분 틱 `CryptoDcaScheduler` → `CryptoDcaRunner`(125) → `CryptoOrderSynchronizer`(135) → `CryptoDcaRoundExecutor`(242) → `CryptoLedgerRecorder`(63). 컨텍스트 조립을 `BatchContextFactory`와 같은 규칙으로 따로 한다(`CryptoDcaRunner` 주석이 직접 밝힌다).

## 2. 목표 구조

**원칙 셋. ① 시각 판단은 순수 함수 하나가 한다. ② 배치는 자지 않는다: 단계마다 예약되고, 단계는 DB에서 상태를 읽어 시작한다. ③ 정상 실행과 재개는 같은 코드다.**

### 2-1. 단계 3개

| 단계 | 발화 시각 | 하는 일 | 끝나면 기록 |
|---|---|---|---|
| `OPEN_PLACE` | 세션 `openAt` | 대상 확정 → 가격·기준표 조회 → 계획·예산 배정 → AT_OPEN 접수 | OPEN: DONE |
| `CLOSE_PLACE` | `closeAt − 30분` | 대상 확정 → 조회 → AT_CLOSE 계획·배정 → 캡 보정 → 접수 | CLOSE: PLACED |
| `CLOSE_REPORT` | `closeAt + 10분` | 당일 접수 주문을 DB에서 읽어 체결 조회·원장 기록·알림(지금의 `rebuildPlacedStates` 경로) | CLOSE: DONE |

- 단계 본문은 지금의 `TradingService` 코드에서 잠과 인터럽트 처리를 뺀 것이다. 계획기·실행기·리포터(`TradingCandidatePlanner`, `TradingOrderExecutor`, `TradingReporter` 등)는 그대로 쓴다.
- `CLOSE_REPORT`는 **항상** DB에서 다시 조립한다. 메모리 `placedStates` 경로(`reportAll`을 접수 직후 상태로 부르는 것)는 없앤다. 정지·보관 전략의 리포트도 같은 단계의 대상에 포함된다(지금의 `closeBatchStrategies`).
- 체크포인트의 `STARTED`·`PLANNED`는 "잠들기 전 어디까지 했나"를 위한 값이었다. 단계 모델에서는 `PLACING`(임계 구역 진입, 이중 접수 경고용), `PLACED`, `DONE`만 의미가 있다. 컬럼 값은 `VARCHAR`라 마이그레이션 없이 줄일 수 있지만, 한 배포 동안은 옛 값을 읽을 수 있게 둔다.
- 임계 구역(`runState.critical`)과 kista-trading의 stop-first·`stop_grace_period` ≥ 200s는 **그대로 필요하다**(접수 도중 종료 방지). 달라지는 것은 임계 구역 밖에서 배포해도 아무것도 끊기지 않는다는 점이다.

### 2-2. 판정표 (순수 함수)

```java
// calendar 모듈(지침서 05 단계 R) — Spring·DB·시계 의존 없음
record BatchStep(TradingBatchJob job, Kind kind, LocalDate tradeDate) { enum Kind { OPEN_PLACE, CLOSE_PLACE, CLOSE_REPORT } }

sealed interface Decision {
    record Run(boolean warnInterrupted) implements Decision {}   // warnInterrupted: 이전 phase가 PLACING
    record Reserve(Instant fireAt) implements Decision {}
    record Skip(String reason) implements Decision {}             // 휴장, 이미 완료
    record Missed(String alert) implements Decision {}            // 창 경과 — 관리자 알림
}

static Decision decide(BatchStep step, Optional<MarketSession> session, TradingBatchPhase phase, Instant now, Trigger trigger);
```

판정 규칙은 지금 코드의 동작을 옮긴 것이다. 새 규칙을 만들지 않는다.

| 단계 | 창 시작 | 창 끝 | 창 이전 | 창 안 | 창 이후 |
|---|---|---|---|---|---|
| `OPEN_PLACE` | `openAt` | `closeAt − 30분` | Reserve | Run | Missed "[개장 재개 누락]" |
| `CLOSE_PLACE` 자동 | `closeAt − 31분`(조기 발화 허용 1분) | `closeAt − 10분` | Reserve | Run | Missed "[재개 불가] 접수 마감 경과" |
| `CLOSE_PLACE` 수동 | `closeAt − 90분` | `closeAt − 10분` | Missed "[마감 접수 불가]" | Run | 같음 |
| `CLOSE_REPORT` | `closeAt + 10분`(14 D3 승인 시 `+ 20분`) | 그 거래일의 KST 자정 | Reserve | Run | Missed "[마감 리포트 누락] 거래일 경과" |

공통: 세션 없음 → Skip(휴장). phase가 그 단계의 완료 값 이상 → Skip. `CLOSE_REPORT`는 phase가 PLACED일 때만 Run. phase가 PLACING이면 `Run(warnInterrupted = true)`로 "[재개 경고] 접수 도중 중단 — 이중 접수 확인 필요" 알림을 낸다.

상수(30분·10분·90분·1분)는 이 클래스 한 곳에만 둔다.

### 2-3. 스케줄러 하나

```
TradingBatchScheduler (adapter/in/schedule, 약 120줄)
  @EventListener(ApplicationReadyEvent)  reconcile(alertIfMissed = true)   ← 지금의 TradingBatchResumer
  @Scheduled(매시 5분)                    reconcile(alertIfMissed = false)  ← 지금의 TradingCloseScheduler.reconcile
  runNow(step)                            관리자 수동 트리거

  reconcile: 오늘·내일 거래일의 단계 3개씩에 decide()를 적용
    Reserve → TaskScheduler 예약(같은 fireAt이면 그대로, 바뀌었으면 취소 후 재등록 — 지금 규칙 유지)
    Run     → serialExecutor → lock(tryRun, 기동 직후에는 takeOver) → jobRunner → 단계 실행
    Missed  → 관리자 알림(alertIfMissed일 때만)
```

- `TradingBatchResumer`의 요일·시각 분기는 사라진다. "지금 무엇을 해야 하나"는 (세션, phase, now)만으로 정해지기 때문이다. `@Profile("!local")`과 `@Order(LOWEST_PRECEDENCE)`(캘린더 기동 적재 뒤)는 유지한다.
- `TradingOpenScheduler`의 cron 22:00은 없어진다. 개장 단계도 캘린더의 `openAt`에 예약된다.
- 락 TTL은 단계 최대 소요 + 여유로 줄인다(15분에서 시작해 운영 로그의 단계 소요 시간을 보고 정한다).
- role: 지침서 05의 worker에서만 등록한다(`scheduler.enabled` → role 프로퍼티, 05 P4).

### 2-4. 시각 모델 하나

- 모든 시각은 캘린더의 `MarketSession(openAt, closeAt)`에서 나온다. `DstInfo`의 DST 고정 시각표(`calculate`, `immediateOpen`, `immediateClose`, `forOpenBatch`, `orderTime` 등)는 삭제한다.
- 거래일 경계는 `MarketSessionTimes.nextTradeDate`(세션 기반) 하나로 통일한다. `KstTradeDates`와 `DstInfo.nextTradeDate`를 지운다. 캘린더 미적재 시 fail-closed라는 성질 때문에 "취소·인출·보관"이 쓰는 `tradeDateCandidates`(오늘·내일 둘 다)는 유지한다.
- 수동 실행 차단 구간(`DstInfo.sessionAt`: 장마감 ~ 프리마켓 시작)도 세션에서 유도한다: 차단 = `[closeAt, 다음 세션 openAt − 5시간 30분)`. 평일 값은 지금과 같다(DST 05:00~17:00, 비DST 06:00~18:00 KST). 달라지는 것은 조기 마감일(차단이 실제 마감부터 시작)과 평일 휴장일(지금은 요일만 보고 DIRECT)이다. 둘 다 지금이 틀린 쪽이다.
- `TossPriceApi:161-199`의 세션 판정 복제는 지침서 04·05가 지운다. PROGRESS의 의심(조기 마감 미반영)은 그때 함께 해소된다.

### 2-5. 하트비트 한 곳

지금은 핑이 네 곳에서 나간다: 단계 완료, 휴장일(개장 스케줄러), 04:30 대체 핑(마감 스케줄러), 리포트 재개 완료. healthchecks.io 체크가 cron 일정(화~토 04:30 등)에 묶여 있어 "그 시각에 배치가 없는 날"을 코드가 메워 주는 구조다.

목표: **하루 한 번 "오늘 해야 할 단계 중 놓친 것이 없다"를 보낸다.** 매일 KST 07:30에 어제 저녁~오늘 아침 거래일의 단계 3개가 전부 DONE이거나 Skip(휴장)이면 핑을 보낸다. 판정은 2-2의 함수와 체크포인트 조회로 끝난다. 실패는 지금도 텔레그램 관리자 알림으로 즉시 나가므로, 하트비트는 "프로세스가 죽어 알림조차 못 보낸 경우"만 잡으면 된다.

이 변경은 healthchecks.io의 체크 일정을 "매일 07:30, grace 30분"으로 바꿔야 한다(**사용자 작업, D2**). 바꾸기 전에는 지금의 핑 위치를 유지한다.

### 2-6. DCA 파이프라인: 실행기는 둘로 두고 같은 부분만 합친다

**(2026-11-14 폐기 — 코인 실행기는 15에서 삭제한다. 아래는 기록용.)**

주식과 코인은 실행 모양이 다르다. 주식은 세션에 묶인 접수 → 마감 리포트이고, 코인은 24시간 시장에서 시장가 주문 → 폴링 동기화다. 실행기를 하나로 합치면 "세션이 있는가"를 묻는 분기가 실행기 안에 생긴다. **기각한다.**

합치는 것:

1. 컨텍스트 조립: `CryptoDcaRunner.buildContext`를 지우고 `BatchContextFactory`에 시장 필터(주식/코인)를 받는 메서드를 둔다. 실패 전략을 알림 후 제외하는 규칙이 이미 같다.
2. 규칙 입력 수집: `DcaPlanInputCollector`와 `CryptoDcaRoundExecutor.targets`·`closes`가 하는 일(실행 대상 규칙 고르기, 당일 이력 확인, 종가 열·지표 조회)의 대조표를 먼저 만든다. 같은 부분은 지침서 03의 `DcaKind` 쪽 한 곳으로 모으고, 시세 출처(브로커 시세 포트 / 거래소 포트)만 인자로 받는다. 대조 결과 겹침이 50줄 미만이면 합치지 않고 그 이유를 이 문서에 적는다.
3. 하루 1회 알림 제한(`CryptoDcaRunner.reportOncePerDay`, 메모리 맵): 그대로 둔다. 코인 틱에만 필요한 것이다.

업비트 삭제(지침서 04) 뒤 확인: `CryptoOrderSynchronizer.settle`의 "부분 체결 후 CANCEL이어도 FILLED 확정"(C-30)은 업비트 시장가 매수의 자투리 때문에 넣은 규칙이다. 바이낸스에서도 필요한지 스펙(`findings/12-binance-api-fit.md`)으로 확인하고, 필요 없으면 지운다.

### 기각한 대안

- **Spring Batch·Quartz 도입**: 단계 3개와 예약 6건(오늘·내일)이 전부다. 잡 저장소·재시작 의미론을 들여올 규모가 아니고, 체크포인트 테이블이 이미 그 역할을 한다.
- **cron을 유지하고 세션 시각만 보정**: 조기 마감 커밋이 마감 쪽에서 이미 cron을 버렸다. 개장만 cron으로 남으면 시각 모델 두 벌이 계속된다.
- **잠을 유지하고 재개 경로만 정리**: 정상·재개 두 벌이 남고 배포 때마다 인터럽트 알림이 난다.
- **개장·마감 리포트를 이벤트(Redis·EPR)로 연결**: 시각이 구동하는 흐름이다. 이벤트는 "앞 단계가 끝나면"을 표현하지 "10분 뒤"를 표현하지 못한다.

## 3. 사용자 결정이 필요한 것

| # | 내용 | 권고 |
|---|---|---|
| D1 | 개장 배치의 대상 전략 확정 시각. 지금은 22:00(cron 발화 때 `findAllActive`)이라 22:00~개장 사이에 등록·재개한 전략은 그날 밤 AT_OPEN 주문이 없다(`DstInfo.openBatchMissedAt`이 UI에 알림). 단계 모델에서는 `openAt`에 확정하는 것이 자연스럽다 | **`openAt`으로 옮긴다.** 사용자에게 유리한 방향의 동작 변경이다. `openBatchMissedAt`의 기준도 `openAt`으로 바꾼다. 22:00 유지를 원하면 `OPEN_PLACE`가 "22:00 시점 ACTIVE였던 전략"을 알 방법이 필요해 스냅샷 저장이 추가된다 |
| D2 | 하트비트를 하루 1회로(2-5). healthchecks.io 체크 일정 변경 필요 | 진행. 체크 3개(개장·마감·코인) 중 개장·마감을 하나로 합친다. 코인 틱 핑은 그대로 **(2026-11-14: 코인 체크는 15에서 삭제. 체크는 하나가 된다.)** |
| D3 | 조기 마감일·평일 휴장일의 수동 실행 차단 구간이 달라진다(2-4) | 진행. 지금 동작이 틀린 쪽 |

D1·D3은 실행을 막지 않는다. 결정 전에는 22:00 스냅샷 없이 `openAt` 확정으로 구현하되 배포 전에 사용자 확인을 받는다.

## 4. 재심한 과거 결정

| 결정 | 출처 | 재심 결과 |
|---|---|---|
| S-25 거래일 경계 04:30 고정(장 마감 이동·DST별 분기 기각) | `scheduler-time-table.md:63-69` | **이미 뒤집혀 있다.** 조기 마감 커밋이 세션 기반 경계를 넣었고 04:30 고정은 개장 쪽에만 남았다. 세션 기반으로 통일한다. 당시 기각 이유("바꿀 곳이 많다")는 2-4의 한 함수로 해소된다 |
| C-02 세션 계산 복제 유지 | backlog L583-585 | 뒤집는다(05에서 이미 판정). calendar 모듈로 |
| S-11 "매매 helper 세분화" 유지 | memory `project_2026_07_11_full_review.md` | **유지.** 캡퍼(`BuyOrderPriceCapper`)는 계획기와 실행기가 함께 쓰고, 계획기·실행기·리포터는 `TradingService`만 부른다(2026-12-29 호출처 확인 — 처음 적은 "4갈래가 공유"는 틀렸다. decisions.md 같은 항목의 정정은 #24-2·#24-3). 단 `TradingExecutionFacade`(순수 위임)는 지침서 01 단계 D에서 지운다. 인라인 여부는 `decisions.md` "매매 helper 세분화 유지"를 따른다 |
| C-01·S-26 `TradingService:79,158`의 `LocalDate.now(KST)` 유지(체크포인트 키) | backlog L586-588 | 소멸. 단계가 `tradeDate`를 인자로 받는다 |
| C-37 재개 알림이 `e.getMessage()` 기반 | backlog L605 | 판정표의 `Missed.alert` 문구로 대체. 문구는 지금 것을 유지 |
| S-42 재발행 스케줄러 shared 추출 보류 | memory `project_review_refactor_2026_10_31.md` | 지침서 05가 EPR 한 벌로 정리하면서 소멸 |

## 5. 예상 감량과 위험

- main: 스케줄러 3개 494줄 → 약 150줄(스케줄러 120 + 실행 래퍼). `TradingService` 485줄 → 약 300줄(잠·인터럽트·이중 리포트 경로·조기 반환 체크포인트 제거, 단계 3개로 분리). `DstInfo` 161줄 → 삭제, 판정표 약 90줄 신설. `KstTradeDates` 삭제. 코인 컨텍스트 조립 약 50줄. **순감 약 600~750줄(추정).**
- test: `TradingCloseSchedulerTest`·`TradingOpenSchedulerTest`·`TradingBatchResumerTest`·`DstInfoTest`의 시각 시나리오가 판정표의 표 기반 테스트 하나로 모인다. `TradingServiceTest`(2,418줄)에서 잠 우회용 `DstInfo` 주입과 인터럽트 시나리오가 빠진다. 추정 1,000줄 이상 감소.
- 위험 1 (가장 큼): **리포트 경로 교체.** 정상 경로와 재조립 경로의 차이가 알려진 것 2건이다 — 재조립 경로는 기준표 screen을 적용하지 않고, 로테이션 최소금액 알림이 다르다(`TradingService` 주석). T2에서 차이를 전수 조사하고, 정상 경로에만 있던 동작은 재조립 경로로 옮긴 뒤 교체한다.
- 위험 2: 계획과 접수 사이에 메모리로 넘기던 상태(`CycleState`의 position·vrPosition·startPrice)는 `CLOSE_PLACE` 한 단계 안이라 유지된다. 개장도 같다. 단계 경계를 넘는 메모리 상태는 접수 → 리포트뿐이다.
- 위험 3: 예약 누락. 지금도 매시 `reconcile`과 기동 시 재개가 받치고 있다. 그대로 유지하고 하트비트(2-5)가 최종 방어다.
- 위험 4: KIS DCA 개장 전 접수(`placePreOpenDcaOrders`)가 남아 있으면 개장 단계가 둘로 갈린다. **지침서 04 단계 B(개장 경매 경로 삭제)가 선행**이다. (2026-11-15 04 단계 B 완료 — 경로 삭제됨, 위험 해소)
- 위험 5: 락. `takeOver`는 "이전 프로세스의 잔여 락 인수"다. 단일 worker 전제(05)에서만 안전하다. 전제가 바뀌면 이 지침서의 락 사용을 다시 본다.

## 6. 동작 보존용 선행 테스트

1. **판정표 테스트를 먼저 쓴다.** 기존 `TradingCloseSchedulerTest`·`TradingOpenSchedulerTest`·`TradingBatchResumerTest`의 시나리오(예약 시각 경과, 창 밖 수동 실행, PLACING 재개 경고, PLACED 리포트 재개, 거래일 불일치, 휴장일, 조기 마감일, 캘린더 갱신으로 마감 시각 변경)를 전부 (세션, phase, now, trigger) → Decision 행으로 옮긴다. 기존 테스트 하나당 행 하나가 대응해야 하고, 대응표를 PR 설명에 붙인다.
2. **리포트 동등성 IT**(`*IT`, 실 DB): 같은 접수 상태에서 정상 경로(`reportAll`)와 재조립 경로(`reportRebuilt`)가 만드는 `cycle_position`·`orders` 상태·발행 이벤트가 같은지 종류별(INFINITE 일반·리버스, VR 롤오버 있는 날, PRIVACY, 주식 DCA, 정지 전략)로 비교한다. 다르면 그 차이가 T2의 작업 목록이다.
3. **단계 멱등 IT**: 각 단계를 연속 두 번 실행해 주문·원장이 한 번만 반영되는지. `CLOSE_PLACE` 도중 예외 후 재실행 시 슬롯 멱등이 유지되는지. → 전용 IT는 따로 두지 않는다. 원장 중복 저장은 DB 유일 제약이 막고, 리포트 1회 반영은 #20이 더하는 `TradingBatchRestartIT`가 본다. 예외 뒤 재실행 자체는 IT로 확인하지 않는다(2026-12-29 사용자 결정, `decisions.md`).
4. 변이 확인: 판정표의 창 경계 하나를 틀리게 해 실패하는지, 리포트 대상 조회에서 정지 전략을 빼 실패하는지.

## 7. 태스크

공통 완료 판정: `./gradlew :trading-core:test --tests 'com.kista.tradingcore.trading.*' --tests 'com.kista.tradingcore.marketcalendar.*' 2>&1 | grep -E "FAILED|BUILD"` 통과, 해당 `*IT`는 `./gradlew integration 2>&1 | grep -E "FAILED|BUILD"`, 아키텍처 테스트 양쪽 통과. 배포는 매매 시간대 밖(KST 07:00~16:00).

| # | 내용 | 모델 | 배포·관찰 |
|---|---|---|---|
| T1 | 판정표(`BatchStep`, `Decision`, `decide`)와 6절 1번 테스트. 기존 코드는 아직 건드리지 않는다 | Opus | 없음 |
| T2 | 리포트 동등성 IT(6절 2번) → 차이를 재조립 경로로 흡수 → 마감 배치를 `CLOSE_PLACE`와 `CLOSE_REPORT`로 분리. 리포트는 스케줄러가 `closeAt + 10분`에 예약. 죽은 경로 `executeBatch(contexts)` 삭제 | Opus | 배포 후 2거래일. 리포트 시각·내용·알림을 전날과 대조 |
| T3 | (04 단계 B 뒤) 개장 배치를 `OPEN_PLACE` 단계로. cron 22:00 → `openAt` 예약. D1 확인 | Opus | 2거래일. AT_OPEN 주문 접수 시각·건수 대조 |
| T4 | 스케줄러 3개를 `TradingBatchScheduler` 하나로. `TradingBatchResumer` 삭제. 기존 스케줄러 테스트는 T1의 표가 대체하는지 대응표로 확인한 뒤 삭제 | Opus | 2거래일 + 장중이 아닌 시각에 배포 재기동 1회, 접수 후~리포트 전 재기동 1회를 **의도적으로** 해 본다 |
| T5 | 시각 모델 통일: `DstInfo`·`KstTradeDates` 삭제, 수동 실행 차단 구간을 세션 기반으로(D3), `TradingCycleResponse`의 `openBatchMissedAt` 기준 변경 | Opus | 1거래일 |
| T6 | **(2026-11-14 삭제 — 15)** 코인: `BatchContextFactory` 공용화, 입력 수집 대조표와 통합 여부 결정(2-6), C-30 확인 | Opus 판정, Sonnet 적용 | 코인 틱 1일 |
| T7 | 뒷정리: 체크포인트 값 `STARTED`·`PLANNED` 제거, 락 TTL 조정, 호출처 1곳이 된 헬퍼 인라인, 하트비트 하루 1회(D2 결정 뒤). | Sonnet | 1거래일 |
| T8 | 문서: `workflow-batch.md`·`scheduler-time-table.md`를 2-1·2-2의 표로 다시 쓰고(각 30줄 이하), `flows.yml`의 개장·마감 흐름과 `lifecycles`의 배치 phase 전이를 고친다. `docker-infra.md`의 재개 서술 | Sonnet | 없음 |

T2~T5는 각각 별도 커밋·별도 배포다. 한 배포에 두 태스크를 싣지 않는다.

## 8. 하지 말 것

- 계획·캡·예산 배정·접수·체결 기록의 **내용**을 바꾸지 않는다. 바꾸는 것은 "언제, 어떤 상태에서 시작하나"뿐이다.
- 임계 구역(`runState.critical`)과 `stop_grace_period`를 줄이지 않는다.
- 판정표에 지금 코드에 없는 규칙을 넣지 않는다(D1·D3 제외).
- 알림 문구를 바꾸지 않는다. 운영자가 문구로 상황을 구분한다.
- 단계 본문에 `Thread.sleep`·`runState.sleep`을 다시 넣지 않는다. 기다려야 하면 예약한다.
- 코인 실행기와 주식 배치를 한 클래스로 합치지 않는다.
- 미국장 정규 시간(KST 22:30~06:00)에 배포하지 않는다.

## 9. 중단 조건 (사용자에게 보고하고 멈춘다)

- 리포트 동등성 IT에서 원장 금액·보유 수량이 다르게 나오는데 원인을 설명할 수 없을 때.
- 배포 후 관찰에서 주문 건수·접수 시각·리포트 내용이 전날 패턴과 다를 때.
- `[재개 경고]`·`[마감 예약 누락]` 알림이 의도한 재기동 실험 밖에서 날 때.

## 10. 다른 지침서와의 관계

- 04(브로커): 단계 B(개장 경매 경로)가 T3의 선행. 업비트 삭제가 T6의 C-30 확인보다 먼저.
- 03(전략 축): `DcaKind`와 `afterPositionSaved`를 쓴다. 03 → 06 순서. T1·T2는 03 없이 시작할 수 있다.
- 05(통합): 스케줄러는 worker role에만. calendar 모듈(단계 R ②)이 판정표와 세션 타입의 집이다. R보다 먼저 하면 판정표를 `marketcalendar`에 두고 R에서 옮긴다. 단계 M(통합 전환)과 이 지침서의 T2~T4를 같은 주에 하지 않는다.
- 01(헥사고날): `TradingExecutionFacade`·`TradingExecutionUseCase` 제거가 먼저면 치환 범위가 준다.
- 07(테스트): `TradingServiceTest` 압축은 이 지침서 뒤.
- kista-infra: healthchecks 체크 일정(D2). 배포 파이프라인 변경은 없다.

## 11. 실행 전 보정 (2026-11-14 — 본문과 다르면 이 절이 우선)

공통 규칙은 `00-roadmap.md` 9절. 측정 원본은 `findings/23`. 사용자 결정 D1~D3은 전부 권고대로 확정됐다(`PROGRESS.md`). T6(코인)은 없다. `CLOSE_REPORT` 창의 시작은 14 T3이 `closeAt + 20분`으로 바꾼다. 06 T2는 `+10분`으로 만들고 14 T3이 상수 하나를 고치게 한다.

전제 정정:

- 22:00은 세 곳이다: `TradingOpenScheduler:32`(`CRON_TIME`), `:46`(cron 문자열), `DstInfo:121`(`OPEN_BATCH_FIRE_TIME`).
- `TradingService.executeBatch(contexts)`는 죽은 경로가 맞다(main 호출은 `TradingExecutionFacade:32,47`뿐이고 그 facade를 부르는 곳이 없다). 오버로드가 둘이다(`TradingService:63,75`).
- 락 TTL의 지금 값은 `TradingOpenScheduler:30`·`TradingCloseScheduler:55`의 `LOCK_TTL`에서 읽는다.
- T8의 "각 30줄 이하"는 목표다. 지금 `scheduler-time-table.md`는 71줄, `workflow-batch.md`는 34줄이다. 표 두 개로 다시 썼는데 30줄을 넘으면 넘긴 채로 둔다.
- `TossPriceApi`의 세션 판정 복제는 `:154-171`이고 14 T5가 파일째 지운다.

같은 커밋에서 고칠 가드:

- **T3**: `ArchitectureMapTest:31-36`이 `TradingOpenScheduler#run`의 실행 시각 `["22:00"]`을 단언한다. cron을 없애는 커밋에서 이 단언을 새 예약 방식에 맞게 고친다.
- **T2~T5**: `flows.yml`의 `code:` 참조(`TradingOpenScheduler#run`, `TradingCloseScheduler#schedule`·`#pingHeartbeatSlot`·`#runNow`, `TradingBatchResumer#recoverClose`·`#resumeOpen`, `DstInfo#waitUntil*`·`#openBatchMissedAt`, `TradingService#waitFor`)를 **지우거나 이름을 바꾸는 그 커밋에서** 고친다. T8로 미루면 중간 커밋의 `ArchitectureMapTest`가 깨진다. T8에는 흐름의 서술(`desc`·`cond`)과 `lifecycles`만 남긴다.
- **T4**: `GradleModuleBoundaryTest:74`와 `SchedulerDisabledContextTest`, `TradingSchedulerInternalController`가 부르는 `runNow` 두 개.
- T1의 판정표를 marketcalendar에 두면 그 타입이 marketcalendar의 공개 패키지(`domain`)에 있어야 trading이 쓸 수 있다.

T4의 재기동 실험과 8절의 배포 금지 시간이 겹친다. 이렇게 푼다:

- "장중이 아닌 시각의 재기동 1회"는 평소 배포로 충족한다.
- "접수 후~리포트 전 재기동 1회"는 미국장 정규 시간 안이라 8절의 예외다. **사용자가 날짜와 시각을 승인한 때에만** 한다. 승인이 없으면 하지 않고, 같은 상황을 만드는 IT(접수까지 끝난 체크포인트에서 `CLOSE_REPORT`만 다시 실행해 리포트가 한 번만 나가는지)로 대신한 뒤 T4의 완료 기록에 "운영 재기동 실험 미실시"를 적는다.

중단 조건의 대체 경로(9절에 더한다):

- 리포트 동등성 IT에서 원장이 다르다: T2의 분리를 커밋하지 않는다. 차이가 "정상 경로에만 있던 동작"(screen 적용, 로테이션 최소금액 알림)이면 본문대로 재조립 경로로 옮기고 다시 잰다. 설명되지 않는 차이면 T2를 멈추고 T1의 판정표만 남긴다. T3 이후는 T2에 기대므로 함께 멈춘다.
- 배포 뒤 관찰에서 주문 건수·접수 시각·리포트 내용이 전날과 다르다, 경고 알림이 실험 밖에서 난다: 사용자에게 이전 커밋으로 되돌리는 배포를 요청한다. 체크포인트 값 `STARTED`·`PLANNED`를 T7 전까지 읽을 수 있게 두는 이유가 이것이다. T7(옛 값 제거)은 T2~T5의 관찰이 전부 끝난 뒤에만 한다.

배포: T2~T5는 주문의 시각이 바뀌는 변경이다. 태스크마다 배포 전 확인표(로드맵 9-4)를 붙인다: 다음 거래일의 단계별 예정 시각(지금 대 변경 뒤), 진행 중 전략의 주문 비교. D2의 healthchecks.io 일정 변경은 사용자 작업이고, 바뀌기 전에는 핑 위치를 그대로 둔다.

## 12. T1 실행 기록 (2026-11-15)

판정표는 `trading-core`의 `trading.domain.model.TradingBatchStep`(`Kind`·`Trigger`·`Decision`·`decide`), 표 테스트는 `TradingBatchStepTest`(68행)다. 기존 main 코드는 바꾸지 않았고 아직 어느 스케줄러도 이 표를 쓰지 않는다. 상수(30·10·90·1분)는 T2~T4가 스케줄러를 표로 옮길 때까지 `TradingCloseScheduler`와 두 곳에 있다.

본문 2-2와 다르게 만든 것(전부 "지금 코드에 없는 규칙을 넣지 않는다"를 따른 결과다):

| 항목 | 본문 | 실제 | 근거 |
|---|---|---|---|
| 위치 | calendar 모듈 | `trading.domain.model` | 표가 `TradingBatchPhase`·`TradingBatchJob`(trading)을 읽는다. marketcalendar에 두면 의존이 거꾸로 선다. 05 단계 R에서 옮길지 다시 본다 |
| `Missed` | `alert`만 | `alert` + `warnInterrupted` | PLACING에서 끊기고 창도 지난 경우 지금은 경고와 불가 알림이 둘 다 나간다(`TradingBatchResumer.recoverClose`) |
| 수동 실행과 phase | 완료 값 이상이면 Skip | 수동은 phase를 보지 않는다 | `TradingCloseScheduler.runNow`는 DONE 뒤에도 다시 돈다(슬롯 멱등, `STARTED`가 DONE을 덮어쓴다) |
| 수동 개장 | 표에 없음 | 휴장·시각과 무관하게 Run | `TradingOpenScheduler.runNow`에 판정이 없다. 차단 구간은 T5(D3)가 넣는다 |
| `OPEN_PLACE` 창 끝 | `closeAt − 30분` | `min(closeAt − 30분, 거래일 04:30 KST)` | `TradingOpenScheduler.canRun`의 04:30 거래일 경계. 비DST에서 04:30~05:30이 달라진다. T5가 상수 `OPEN_TRADE_DATE_CUTOFF`를 지운다 |

T3·T4가 표를 붙일 때 확인할 차이(표가 지금 동작과 다른 답을 주는 곳):

- cron 22:00 발화(`TradingOpenScheduler.run`)는 phase를 보지 않아 수동 실행이 DONE을 남긴 뒤에도 다시 돈다. 표는 자동 + DONE을 Skip한다(재개기와 마감 쪽은 이미 그렇다).
- 개장 전 자동 판정은 Reserve(`openAt`)다. 지금은 22:00에 시작해 개장까지 잔다. 접수 시각은 같다.
- 기동 시 개장 창이 지났고 OPEN이 DONE이 아니면 재개기는 조용히 넘어가고 `canRun`은 알린다. 표는 Missed를 돌려주고 알릴지는 호출자(`alertIfMissed`)가 정한다.
- 자동 마감의 `[closeAt − 31분, closeAt − 30분)` 1분은 표가 호출 경로를 가리지 않고 Run이다. 지금 조기 발화 허용은 예약 콜백(`canPlace`의 `AUTOMATIC_WINDOW`)에만 있고, 재개기(`recoverClose`)와 예약 등록(`register`)은 `now < closeAt − 30분`이면 예약한다. 기동 재개가 이 1분에 걸리면 접수가 최대 60초 빨라진다.
- 리포트의 거래일 경과 문구는 스케줄러 것(`[마감 리포트 누락] 거래일 경과 — …`)을 썼다. 재개기의 지금 문구는 `[재개 불가] trading-close 리포트 거래일 불일치 — …`다.
- 자동 마감의 창 경과 문구는 재개기 것(`[재개 불가] trading-close 접수 마감 경과 …`)을 썼다. 예약 콜백이 늦게 발화한 경우의 지금 문구는 `[마감 접수 불가] …`다. `[재개 경고]` 문구는 표에 없고(`warnInterrupted`만) 호출자가 고른다.

기존 테스트 대응: `TradingBatchStepTest`의 각 행 이름이 옮겨 온 테스트 메서드 이름이다(`TradingBatchResumerTest` 17개, `TradingCloseSchedulerTest` 11개, `TradingOpenSchedulerTest` 2개와 테스트가 없던 수동 개장 `runNow`, 나머지 25행은 창 경계). 판정이 아니라 실행 골격이라 옮기지 않은 것: 락 획득 실패, 인터럽트 플래그 복원, 실행 예외 보고, 세션 조회 예외(`missingSession_…`, `schedule_missingData…`), 예약 중복·취소(`reservations` 맵), 대상 전략 조립(`run_adds…`, `run_includes…`, `run_noActive…`), 하트비트 4건(`heartbeatSlot_*`, 휴장일 핑). 이들은 T4에서 새 스케줄러 테스트로 간다. 변이 확인: `PLACEMENT_MARGIN`을 11분으로 바꾸면 2행이 실패한다.

## 13. 실행 전 2차 보정 (2026-12-06 — 11절·본문과 다르면 이 절이 우선)

11절은 05 단계 M·R과 14 T3 전에 쓴 것이다. 지금 코드(main `5a07aa4db`) 기준으로 고친다.

- **리포트 시각은 이미 `closeAt + 20분`이다.** 14 T3이 06 T2보다 먼저 끝났다. `TradingBatchStep.REPORT_DELAY`(20분)와 `TradingCloseScheduler.REPORT_RETRY_AFTER`(40분, 리포트 +20분 + 확정 종가 재조회 +10분)가 있다. T2는 `CLOSE_REPORT`를 `REPORT_DELAY`로 예약하고 `+10분`을 새로 만들지 않는다. 11절의 "06 T2는 `+10분`으로 만들고 14 T3이 상수 하나를 고친다"는 폐기한다.
- **명령·패키지 이름**: Gradle 프로젝트가 하나다. 7절 공통 완료 판정은 `./gradlew test --tests 'com.kista.tradingcore.trading.*' --tests 'com.kista.tradingcore.calendar.*' 2>&1 | grep -E "FAILED|BUILD"`, 아키텍처는 `./gradlew test --tests 'com.kista.api.architecture.*'`. `marketcalendar`는 `tradingcore.calendar`다(`DstInfo`·`KstTradeDates`는 `calendar.domain.model`). `GradleModuleBoundaryTest`는 없다(T4 가드 목록에서 뺀다 — 패키지 방향은 `RootPackageBoundaryTest`).
- **줄 번호(2026-12-06)**: `TradingService.executeBatch` 오버로드 `:68`·`:80`. 죽은 경로는 `TradingExecutionFacade.executeBatch(contexts)`(`:28-29`)뿐이고, `executeBatchNow`(`:43-44`)는 `TradingCloseScheduler:225`가 부르는 살아 있는 경로다. 22:00은 `TradingOpenScheduler:33`(`CRON_TIME`)·`:48`(cron)·`DstInfo:114`(`OPEN_BATCH_FIRE_TIME`). 락 TTL은 `TradingOpenScheduler:31`(2시간)·`TradingCloseScheduler:58`(3시간). `ArchitectureMapTest`의 22:00 단언은 `:34`.
- **배포 순서**: T2는 `n12-t4`(12-08 관찰 뒤)·`r3` 브랜치 배포 뒤에 단독으로 배포한다. 관찰 창(2거래일)이 다른 배포와 겹치면 9절 중단 조건을 판정할 수 없다. 그때까지 T2는 별도 브랜치에 둔다.

## 14. T2 실행 기록 (2026-12-06, 브랜치 `06-t2` — 2026-12-12 `2583b7901`로 배포)

마감 배치를 `CLOSE_PLACE`(`TradingService.placeClose` — 계획·접수, PLACED까지)와 `CLOSE_REPORT`(`TradingService.reportClose` — 항상 DB 재조립)로 나눴다. `TradingCloseScheduler`가 접수 예약(마감 −30분)과 따로 리포트 예약(`registerReport`, 판정표 `TradingBatchStep` CLOSE_REPORT의 `Reserve.fireAt` = 마감 +20분)을 둔다. 죽은 경로 `TradingExecutionFacade.executeBatch(contexts)`·`TradingService.executeBatch` 두 오버로드·`resumeCloseReport`·마감용 `DstInfo` 메서드(`waitUntilOrderTime`·`waitUntilPostClose`·`forCloseSession`·`withImmediateOrder`·`immediateClose`)를 지웠다. `executeBatchNow`는 이름을 두고 접수 전용이 됐다. CLOSE_PLACE는 판정표를 붙이지 않았다(`canPlace` 유지 — 12절의 "재개 경로 1분 조기 접수" 차이는 T4 몫).

### 동등성 IT 결과 (`CloseReportEquivalenceIT`, 시나리오 9개)

옛 코드에서 같은 접수 상태로 정상 경로(A)와 재조립 경로(B)를 비교했다. 원장 금액·보유 수량 차이 중 설명할 수 없는 것은 없었다. A의 결과를 골든으로 박고, 분리 뒤 `placeClose → reportClose`에 같은 골든을 건다(2회 연속 통과).

| 차이 | 옛 A(정상) | 옛 B(재조립) | T2 처리 |
|---|---|---|---|
| (a) PRIVACY 기준표가 장전 가드에 걸린 날의 로테이션 | 가드 뒤 기준표(null)로 최소금액 계산 → 알림 없음 | 가드 없이 다시 조회 → `InsufficientBalanceEvent` | 리포트가 `PrivacyBaseGuard.usable`로 알림 없이 같은 판단 — A와 같음 |
| (b) 확정 종가 첫 조회 누락 | 10분 sleep 뒤 그 종목만 재조회 | 1회 조회, 바로 보류 알림 | 예약 실행은 보류만 하고 10분 뒤 1회 재시도 예약(알림은 재시도에서도 없을 때) — A와 같음. 차이: 종가가 있는 종목은 +20분에 먼저 리포트한다(A는 함께 +30분) |
| (c) 장 마감 알림 | 활성 접수가 있으면 1회 | 마감 전 재개일 때만 | 예약 실행 + 활성 대상이 있을 때 1회. 재시도·재개는 보내지 않는다 |
| (d) 접수 예외(runSafely 격리)로 placedStates에서 빠진 전략 | 리포트 안 함 → 선접수 체결이 원장에 안 들어가고 잔여 PLACED 취소도 안 함(체크포인트는 DONE이라 재개도 없음) | 당일 접수분을 다시 모아 리포트 | B로 통일 — **기존 결함 해소**(손실 방향 아님, 실패 경로에서만) |

IT가 덮지 않는 재조립 경로 고유 차이(실패·드문 경로, 손실 방향 아님 — U4 기준으로 기록만): 리포트 대상이 planAll 결과가 아니라 "당일 전략 주문이 있거나 VR"이라 계획 실패 전략도 리포트된다. 리포트 주문 목록이 "방금 접수 + 같은 사이클 PLACED"가 아니라 상태 무관 당일 접수분이다(장중 사용자 취소 주문의 부분 체결은 두 경로 모두 `findCancelledByCycleAndDate`로 반영). 계획 결과 0건 + 정지 전략 있음인 날에는 AT_OPEN 주문이 있는 활성 전략도 리포트·마감 알림 대상이 된다.

### 스케줄러 동작 변화

- 자동 접수 예약이 PLACED를 보면 아무것도 안 한다(옛: 리포트로 진입). 수동 `runNow`가 PLACED를 보면 "[마감 접수 불가] 접수 완료 후 리포트 대기 중" 알림 후 거부(옛: 락이 리포트까지 잡혀 있어 이 상태가 없었다). DONE 뒤 수동 재실행은 그대로 허용.
- 하트비트: 접수 단계가 DONE으로 끝난 날(리포트할 것 없음)은 접수 완료 때, 그 밖에는 리포트 완료 때 `pingClose`. 04:30 슬롯 핑은 그대로.
- 재기동: PLACED이고 마감 +20분 전이면 알림 없이 리포트만 예약(옛: "[재개] … 리포트 재개" 알림 후 sleep). +20분 뒤면 옛처럼 알림 후 락 인수 리포트.
- 리포트 예약이 조기 발화(`Reserve`)하면 같은 시각에 다시 예약한다.
- 예약 리포트의 잡 이름은 "마감 리포트"(재시도·재개는 옛 "마감 리포트 재개")다. `SchedulerNotifier.TRADING_JOBS`에 더해 매매 잡 시작·완료 알림을 내지 않는 동작을 유지한다.
- 락 TTL(3시간)·`REPORT_RETRY_AFTER`(40분) 매시 보정은 그대로(T7).

### 배포 전 확인표 (로드맵 9-4)

배포 순서: `n12-t4`(12-08 관찰 뒤) → `r3` → T2 단독. 두 브랜치와 겹치는 파일은 `r3`의 `trading/adapter/in/schedule/package-info.java` 주석 한 줄뿐이다 — rebase 뒤 `CloseReportEquivalenceIT`와 trading 테스트를 다시 돌린다. 배포는 KST 07:00~16:00, 관찰 2거래일이 다른 배포와 겹치지 않게.

다음 거래일 단계별 예정 시각(12월 비DST, KST):

| 단계 | 지금 | 변경 뒤 |
|---|---|---|
| 개장 | 22:00 발화 → 23:30 접수 | 같음(T3 몫) |
| 마감 접수 | 05:30 예약 발화 → 즉시 접수 | 05:30 예약 발화 → 즉시 접수(PLACED에서 끝) |
| 장 마감 알림·체결 리포트 | 같은 실행이 06:20까지 sleep 뒤 | 06:20 별도 예약(CLOSE_REPORT) |
| 종가 누락 재조회 | 06:30(sleep) | 06:30 예약 |
| 체크포인트 DONE | ≈06:20 | ≈06:20 |
| 조기 마감일 2026-12-24(ET) = KST 12-25 03:00 마감 | 접수 02:30, 리포트 03:20 | 같음 — 관찰 창에 들면 이 날을 따로 확인 |

진행 중 전략(운영 2026-12-06 조회: DCA QLD, INFINITE USD `01a1dcd7`, PRIVACY SOXL 2건, VR TQQQ ACTIVE 1·PAUSED 1)의 다음 거래일 주문: **변경 전후 같다.** 접수 단계 코드(`loadPriceContext`·`screen`·`planAll`·`reloadPlacementPrices`·`placeOrders`)와 호출 순서·시각이 그대로이고, `placeAll`에서 지운 것은 리포트에만 쓰던 선접수 주문 병합뿐이다. 그래서 Q-05식 커널 비교 대신 이 근거와 동등성 IT로 갈음한다.

배포 직전 SELECT(`ssh kista-server` → `docker exec kista-postgres psql -U kista -d kistadb`)와 기대값:

```sql
-- 1. 끝나지 않은 배치 체크포인트 0건 (PLACED·PLACING이 남아 있으면 그날 배포하지 않는다)
select job_name, trade_date, phase from trading.trading_batch_run where phase <> 'DONE' and trade_date >= (now() at time zone 'Asia/Seoul')::date - 3;
-- 2. 접수 결과 불명 주문 0건
select count(*) from trading.orders where status = 'SUBMITTING';
-- 3. 미완료 EPR 0건 (이벤트·리스너 FQCN 변경 없음 — 확인만)
select count(*) from public.event_publication where completion_date is null;
```

배포 뒤 관찰(2거래일): 접수 05:30·리포트 06:20 로그(`마감 리포트 — 대상 N건`), 장 마감 알림 1회, 리포트 텔레그램이 전날과 같은 전략·건수, `trading_batch_run` CLOSE가 06:20대 DONE, healthchecks 마감 핑 정상, `[재개 경고]`·`[마감 예약 누락]`·`[마감 접수 불가]` 알림 0건.

### 사용자 승인 (2026-12-06)

실행 세션의 권고대로 확정했다.

1. 동등성 IT (d)는 옛 정상 경로 결함값 대신 재조립 결과를 기대값으로 둔다(9-5 "기대값을 고치지 않는다"의 예외 — 기존 결함 해소, 남은 PLACED 주문 취소 요청이 새로 나간다).
2. 9-4의 "변경 전 커밋 별도 빌드 커널 비교"는 생략한다. 접수 단계 코드·시각 불변 근거와 동등성 IT로 갈음한다.
3. 8절 "알림 문구 유지"의 예외로 받아들인다: 새 알림 `[마감 접수 불가] 접수 완료 후 리포트 대기 중`, 마감 +20분 전 재기동 시 `[재개] … 리포트 재개` 알림 생략, 종가 누락일에 종가 있는 종목은 +20분 리포트.
4. IT 밖의 재조립 경로 고유 차이(계획 실패 전략도 리포트 등)는 위 기록으로 두고 따로 고치지 않는다.

## 15. T3 실행 기록 (2026-12-17, 브랜치 `duet/feat/06-t3-open-place` — 2026-12-23 07:31 `688391a54`로 배포)

개장 배치를 `OPEN_PLACE` 단계로 옮겼다. 22:00 cron(`TradingOpenScheduler.run`·`CRON_TIME`)과 개장 대기(`DstInfo.waitUntilMarketOpen`·`TradingService.waitFor`)를 지우고, `TradingOpenScheduler`가 거래일마다 `openAt`(`us_market_sessions.open_at`)에 `TaskScheduler`로 1회 예약한다(T2 마감 예약과 같은 구조). 예약은 매시 :05 `reconcile`과 기동 재개(`TradingBatchResumer` → `register`)가 오늘·내일 거래일분을 건다. 발화 콜백은 다음 마감 예약을 먼저 등록하고(옛 22:00 cron이 하던 일) 판정표를 다시 본 뒤 락을 잡는다. 락을 잡은 뒤 실행 직전에도 한 번 더 판정한다. `TradingService.placeOpen(contexts, tradeDate)`는 거래일을 인자로 받고, 계획·접수 본문(`runOpenPlace`)은 그대로다. D1대로 대상 전략은 개장 시각에 확정하고 `DstInfo.openBatchMissedAt`도 개장 시각(DST 22:30·비DST 23:30)으로 옮겼다 — 화면 안내가 T5까지 틀리지 않게 T3에서 함께 옮긴다. `ArchitectureMapTest`의 22:00 단언은 같은 커밋에서 `reconcile`(매시 :05)·22:00 개장 잡 없음으로 고쳤다(11절).

### 스케줄러 동작 변화

- 자동 실행은 DONE이면 건너뛴다(12절 — 옛 cron은 수동 실행 뒤에도 다시 돌았다).
- 개장 전 기동은 알림 없이 예약만 한다(옛: 22:00~개장 사이 기동은 "[재개]" 알림 후 개장까지 sleep). 창 안 기동은 옛처럼 "[재개]"(PLACING이면 "[재개 경고]") 알림 후 재실행, 창이 지난 기동은 조용히 넘긴다.
- 예약 발화가 창(개장 ~ min(마감 30분 전, 거래일 04:30 KST))을 지났으면 `[개장 재개 누락] 거래일 또는 시각 경과 — {거래일}`을 관리자에게 보낸다(판정표 문구 그대로). 조기 발화(`Reserve`)면 그 시각(최소 1초 뒤)에 다시 예약한다.
- 새 관리자 알림(실패 경로만): `개장 예약 실패 (거래일 X)`(기동 재개 경로만 — 매시 :05 `reconcile` 실패는 같은 :05 마감 보정이 이미 알려 로그만 남긴다), `개장 예약 실행 인터럽트/실패 (거래일 X)`, `[개장 예약 누락] 락 획득 실패 — 거래일 X`(예약 발화 때 락을 못 잡았는데 OPEN이 DONE이 아닐 때 — 마감 예약 콜백과 같은 규칙. 예: 개장 전 2시간 안 수동 실행이 실패해 락이 TTL까지 남은 경우). 세션 조회 실패는 옛 문구 `개장 세션 조회 실패 — X` 그대로.
- 대기가 없어져 사용자 "미접수" 알림(`BatchInterruptedEvent`) 발행처가 사라졌다. 이벤트·리스너·알림 어댑터는 `fix/notify-delivery`에서 지웠다(T7에서 할 일 없음). 배포 직전 미완료 EPR 행 0건은 `pre-apply.sh`가 확인한다.
- 기동 재개는 다음 거래일 마감 예약을 시각과 무관하게 맞춘다(옛: 월~금 22:00 이후만). 같은 거래일 중복 예약은 무시되고, 매시 마감 `reconcile`이 이미 내일분을 걸던 것과 같다.
- 시세(현재가)·PRIVACY 기준표·DCA 공포탐욕 판정 입력을 22:00이 아니라 개장 시각에 읽는다. 계획 규칙·상한·예산·접수 내용은 그대로이고 입력 시각만 30~90분 늦다. 접수 직전 현재가 재조회(`reloadPlacementPrices`)와의 중복은 14 T7 몫으로 남겼다.
- 백테스트 `FearGreedSessions`는 22:00 기준을 유지한다(운영 입력 시각과 달라진다 — 필요하면 따로 맞춘다).
- 하트비트: 22:35 슬롯 규칙은 그대로다. 완료 핑은 이제 개장 시각(22:30·23:30) 뒤라 healthchecks 슬롯(22:30) 몫으로 세인다. DST 날은 22:35 슬롯도 DONE을 보고 한 번 더 핑한다(무해).
- 락 TTL 2시간은 그대로라 덮는 구간이 개장 ~ 개장+2시간으로 옮겨졌다(T7). `trading-windows`의 개장 창(21:50~23:40)은 넓게 두었다 — 개장 ±10분을 계속 덮는다.

### 배포 전 확인표 (로드맵 9-4)

선행: **T2 2거래일 관찰 통과 기록이 로드맵에 아직 없다** — 기록 뒤 배포. 이 브랜치는 `duet/feat/cycle-reinvest-rate`(12-23 오전 배포 예정) 위에 쌓았으므로 그 배포 뒤 main에 맞춰 다시 테스트한다. 03 재작업(`duet/refactor/03-strategy-axis`)과 `TradingService`(개장 메서드)·`TradingExecutionFacade`가 겹친다. 배포는 KST 07:00~16:00 단독, 관찰 2거래일이 다른 배포와 겹치지 않게. 12-24(ET) 조기 마감(KST 12-25 03:00 마감)과 12-25 휴장이 관찰 창에 들 수 있다 — 휴장일은 예약이 생기지 않아야 하고(22:35 슬롯 핑), 조기 마감일 개장은 정규 개장 시각이다.

다음 거래일 단계별 예정 시각(12월 비DST, KST):

| 단계 | 지금 | 변경 뒤 |
|---|---|---|
| 대상 확정·시세 조회·계획 | 22:00 | 23:30(개장 예약 발화) |
| 개장 알림·AT_OPEN 접수 | 23:30(sleep 뒤) | 23:30 즉시 |
| 다음 마감 예약 등록 | 22:00 | 23:30(매시 마감 보정이 이미 걸어 둠) |
| 체크포인트 OPEN DONE | ≈23:30 | ≈23:30 |

진행 중 전략의 다음 거래일 AT_OPEN 주문: 계획 코드(`loadPriceContext`·`screen`·`planAndPlaceAtOpen`)와 호출 순서는 그대로이고 입력 시각만 바뀐다. 그래서 수량·가격은 개장 시각 현재가 기준이라 22:00 계획과 조금 다를 수 있다(D1로 받아들인 차이). 관찰에서 접수 시각·건수를 전날과 대조한다.

배포 직전 SELECT(14절과 같은 방법)와 기대값:

```sql
-- 1. 끝나지 않은 배치 체크포인트 0건 (OPEN·CLOSE 모두)
select job_name, trade_date, phase from trading.trading_batch_run where phase <> 'DONE' and trade_date >= (now() at time zone 'Asia/Seoul')::date - 3;
-- 2. 접수 결과 불명 주문 0건
select count(*) from trading.orders where status = 'SUBMITTING';
-- 3. 미완료 EPR 0건 (BatchInterruptedEvent 발행만 사라짐, FQCN 변경 없음 — 확인만)
select count(*) from public.event_publication where completion_date is null;
```

배포 뒤 관찰(2거래일): 기동 로그에 개장 예약(오늘·내일) 등록, 22:00대 개장 실행 로그 없음, 개장 시각에 `장 개시 스케쥴러` 시작·개장 알림 1회·AT_OPEN 접수 건수가 전날과 같은 전략·건수, `trading_batch_run` OPEN이 개장 시각대 DONE, 다음 마감 예약 정상, healthchecks 개장 핑 정상, `[개장 재개 누락]`·`[개장 예약 누락]`·`개장 예약 실패`·`[재개 경고]` 알림 0건. T7 대비로 `select count(*) from public.event_publication where completion_date is null and event_type like '%BatchInterruptedEvent';`가 0건인지 본다.

### 사용자 확인 결과 (2026-12-17)

1. 8절 "알림 문구 유지"의 예외: 새 관리자 알림 두 문구(위), 개장 전 기동 "[재개]" 알림 생략, 사용자 "미접수" 알림 소멸. → **받아들인다.**
2. 계획 입력(시세·기준표·공포탐욕)을 개장 시각에 읽는 차이(D1의 결과). → 이미 정한 D1의 결과라 따로 묻지 않고 차이만 알렸다.
3. 사용자 부족 경고 문구의 "개장 배치(22:00) 전에"(`TradingUserNotificationAdapter`) → **"개장 전에 예수금·보유 수량 확인 바랍니다."로 바꿨다.**
4. 수동 개장 실행이 DONE을 남기면 그날 밤 자동 개장(예약 발화·기동 재개)을 건너뛴다. 일부 전략이 실패해도 체크포인트는 DONE이고, 수동 실행 뒤 등록한 전략은 그날 AT_OPEN 주문이 없는데 `todayOpenBatchMissed`도 false다. 마감 배치도 같은 규칙(DONE이면 자동 건너뜀)이고 개장 전 수동 실행은 드문 관리자 작업이라, 리뷰 의견은 그대로 두는 쪽이다 — 배포 전 사용자가 정한다. → **그대로 둔다(DONE이면 자동 개장을 건너뜀).**
5. 새 관리자 알림 `[개장 예약 누락] 락 획득 실패 — 거래일 X`(위 동작 변화 참고). → **받아들인다.**

## 16. T4·T5·T7 실행 기록 (2026-12-29 정리)

설계와 구현의 차이는 [06-t4-t7-design.md](06-t4-t7-design.md)가 갖는다. 여기는 무엇을 어느 브랜치가 했는지만 적는다. 배포 시각과 상태는 `docs/deploy-queue` 브랜치의 `DEPLOY_QUEUE.md`가 원본이다.

- **T4** (브랜치 `refactor/06-t4-batch-scheduler`, `64c46a250`, 일정 #20): 스케줄러 3개를 `TradingBatchScheduler` 하나로 합쳤다. 예약·기동 재개·수동 실행이 판정표 `TradingBatchStep`의 답만 실행하고, 판정표에 M3(리포트를 기다리는 날 수동 마감 거절)을 더했다. 운영 재기동 실험은 하지 않고 `TradingBatchRestartIT`로 대신했다(11절). 1~3절 설계와 다른 점은 이 브랜치가 설계 문서 8절에 더하는 "T4 구현 결과"에 있다.
- **T5** (브랜치 `refactor/06-t5-session-time-model`, `0af096e41`, 일정 #23): `DstInfo`·`KstTradeDates`·`MarketSession`을 지웠다. 등록 응답 `todayOpenBatchMissed`는 시작일 밤 세션의 실제 개장 시각으로 판정한다(세션을 못 읽으면 false). 휴장일 거래일 경계 04:30은 `MarketSessionTimes`로, 개장 창 끝은 `TradingBatchStep`으로 옮겼고 값은 같다. 메타 `marketSessions`를 지웠다(kista-ui는 먼저 지웠다). D3은 대상이 없어 폐기했다. 설계는 설계 문서 4절이고 따로 "구현 결과" 절은 없다 — 이 줄과 커밋 본문이 기록이다.
- **T7** (브랜치 `refactor/06-t7-cleanup`, `563e69fa0`, 일정 #24. 후속 #24-2 `f3580ca9a`는 `PLANNED` 상수 삭제와 판정표 문서, #24-3 `dd6864a41`은 helper 결정 근거): 접수 락도 끝나면 바로 풀고 TTL을 30분(임시값)으로 줄였다. 하트비트는 하루 1회(07:35 KST), `PLANNED`는 쓰지 않는다. 호출처 1곳 헬퍼 인라인은 하지 않았다(4절 S-11). 5·6절 설계와 다른 점은 이 브랜치가 설계 문서 6절에 더하는 "T7 구현 결과"에 있다. 락 TTL을 운영 로그의 접수·리포트 소요 시간으로 확정하는 일이 #24 배포 전에 남아 있다.
