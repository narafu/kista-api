# 전략 상세 묶음 1 — D8 종료 라벨 · D9 VR 투자금 경로 통일

kista-ui S9(ui 10의 4·5)가 기다리는 서버 계약. 대조 원장 `docs/superpowers/fable-review/cross-repo.md` D8·D9.

## 의도

- D8: `ARCHIVED`는 되돌릴 수 없는 종료다. "보관됨"이라는 라벨은 해제가 가능한 것처럼 읽힌다. 동작에 맞는 이름으로 바꾸고 문구는 api가 정한다(ui는 메타 라벨을 따른다).
- D9: VR만 투자금 추가·인출이 재설정 요청에 섞여 있다. 다른 전략과 같은 엔드포인트·같은 액션 판정으로 통일해 ui가 전략 종류별로 분기하지 않게 한다.

## 비목표·반목표

- enum 상수명(`ARCHIVED`·`ARCHIVE`), `/archive` 경로, `ErrorCode` 상수는 바꾸지 않는다(DB·ui 계약).
- VR 투자금 조정의 원장 동작(미체결 주문 취소 + 새 버전 + 강제 롤오버, 시작 전이면 첫 사이클 제자리 갱신)은 바꾸지 않는다. 반목표: 경로를 옮기다 VR 원장 결과가 달라지는 것.
- 보관 해제 엔드포인트는 만들지 않는다.

## D8 — 확정 문구 (사용자 결정 2026-12-05)

| 위치 | 이전 | 이후 |
|---|---|---|
| `StrategyStatus.ARCHIVED` | 보관됨 | 종료됨(기록 보관) |
| `StrategyAction.ARCHIVE` | 보관 | 종료 |
| `StrategyAction.BlockReason.ARCHIVED` | 보관된 전략 | 종료된 전략 |

사용자에게 보이는 서버 문구(`detail`·IAE/ISE 리터럴, OpenAPI summary/description)의 "보관"도 "종료"로 맞춘다. 예: "보관된 전략은 변경할 수 없습니다." → "종료된 전략은 변경할 수 없습니다.", "보유 수량을 모두 매도한 뒤 보관할 수 있습니다." → "…종료할 수 있습니다." 코드 주석·로그·내부 이름은 그대로 둔다(빌더 판단: 범위 최소화).

## D9 — 접근

- (a) 채택: 기존 `capital-injection`/`capital-withdrawal`이 VR도 받는다. VR이면 서비스가 `VrReconfigureService`에 투자금 필드만 채운 `ReconfigureVrCommand`(설정 필드 전부 null = 현재 버전 상속)로 위임한다.
- (b) 기각: VR 전용 엔드포인트. 같은 행위가 경로 둘이 되어 통일 목적과 어긋난다.

## D9 — 계약

`POST /api/trading-cycles/{id}/capital-injection` (요청 변경 없음)
- `depositAmount`, `shares`, `sharePrice` — VR은 `shares`+`sharePrice`(주식 편입, 평단 가중평균, V += shares×현재가)와 `depositAmount`를 받는다. 기존 vr-config `injectShares`·`injectSharePrice`·`injectDeposit`와 1:1.

`POST /api/trading-cycles/{id}/capital-withdrawal`
- `amount`: 필수 → 선택. `shares`(정수, 양수, 선택) 추가 — VR 전용(vr-config `withdrawShares`와 1:1, 평단 유지).
- 둘 다 없으면 400 `fieldErrors[{field:"amount", detail:"인출 금액은 필수입니다."}]`(비VR의 기존 응답 모양 유지). 비VR에 `shares`가 오면 400(field `shares`).

응답: 두 엔드포인트 모두 기존처럼 `TradingCycleResponse`. VR은 시작 후면 새 사이클 기준 응답이 된다.

액션 판정(`StrategyAction.supports`·`StrategyActionJudgment`)
- `INJECT_CAPITAL`·`WITHDRAW_CAPITAL`이 VR을 지원한다. `RESET_VR`은 유지(설정 재설정 전용).
- VR `WITHDRAW_CAPITAL`의 `NO_WITHDRAWABLE_BALANCE`는 "장부 예수금 ≤ 0 이고 보유 0"일 때만(주식 인출이 가능하므로). 비VR은 지금 그대로.
- `NO_ACTIVE_CYCLE` 판정은 종류 무관 그대로.

## 동작 보존

VR 위임 경로는 vr-config 경로와 같은 `plan()`을 탄다. 즉 다음이 그대로다:
- 검증 순서(형태 검증 → 현재가 조회 → 인출식 최소자산 재검증) 뒤에만 주문 취소
- 시작 전/후 분기, RESET/롤오버 이력, `StrategyCapitalChangedEvent`·`NewCycleStartedEvent`
- 비VR 경로의 마감 리포트 창 거절은 VR에 새로 적용하지 않는다(vr-config에 없던 검사 — 동작 변경이라 범위 밖. 필요하면 별도 결정).

같은 요청에서 투자금 + 설정 변경을 한 번에 하던 조합은 새 경로로는 두 요청(두 번의 롤오버)이 된다. ui는 S9에서 두 화면으로 분리한다.

## expand/contract

- 이번 배포(expand): 새 경로 VR 수용 + `VrConfigRequest`의 `inject*`·`withdraw*` 5필드는 `@Schema(deprecated = true)`로 남기고 동작 유지.
- 다음 배포(contract): ui S9 배포 확인 뒤 5필드와 `ReconfigureVrCommand`의 대응 필드·`vr-config-validations`의 투자금 검증을 제거한다. 지금 지우면 Jackson이 모르는 필드를 무시해 옛 ui의 투자금이 400 없이 사라진다.

## 테스트로 고정

1. 동작 보존: 같은 포지션·현재가에서 capital-injection(VR)과 vr-config(inject 필드만) 경로가 `CycleSnapshotCreator`에 넘기는 `VrReconfiguration`이 같다(시작 전·후 각각, 인출 shares·deposit 포함).
2. 액션 판정: VR에 INJECT/WITHDRAW 포함, VR 인출 차단은 예수금 0 & 보유 0일 때만, 예수금 0 & 보유>0이면 허용.
3. 요청 검증: 인출 둘 다 없음 400(field amount), 비VR shares 400.
4. 메타 라벨 3개.
5. 바뀐 `detail` 문구를 단언하던 기존 테스트 갱신.

## 문서

- `trading-formulas.md` "운영 중 재설정": 투자금 추가·인출 경로를 capital-injection/withdrawal로 옮긴 것과 제거 일정.
- `flows.yml` `capital-injection` 흐름: VR 분기(위임·롤오버) 추가, vr-config 흐름의 투자금 설명 축소.
- `cross-repo.md` D8·D9: 완료 표시 + 확정 계약(엔드포인트, 요청 필드, 라벨 문구, contract 일정).
- 완료 뒤 kista-ui-d2 세션에 회신.

## 빌더에게 남긴 것

- VR 분기 위치(`CapitalLedgerService`·`CapitalWithdrawalService` 진입부에서 종류 확인 후 위임)와 `ReconfigureVrCommand` 투자금 전용 팩토리 이름.
- `detail` 문구 정확한 치환 목록(위 원칙대로).
