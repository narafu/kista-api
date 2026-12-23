# ui 세션 전달 지시문 — 스케줄러 수동 실행 화면, `marketSessions` 정리

작업 위치는 kista-ui다. 근거 설계는 [06-t4-t7-design.md](06-t4-t7-design.md) 4절·7절이다. 작업은 서로 독립된 두 건이고 배포 순서가 반대다. **A는 ui가 먼저, B는 api가 먼저다.**

## A. `marketSessions` 참조 삭제 (지금 해도 된다, ui 먼저)

api가 06 T5에서 메타 응답의 `marketSessions`(DIRECT·BLOCKED)를 지운다. 제품 코드에서 쓰는 곳은 찾지 못했다.

1. `marketSessions`를 다시 grep해 사용처가 `domains/meta/__fixtures__/testMeta.ts`와 생성 파일 `shared/lib/api-types.ts`뿐인지 확인한다. 제품 코드가 나오면 멈추고 보고한다.
2. 메타 응답을 런타임에 검증하는 코드(스키마·필수 키 목록)가 있으면 `marketSessions`가 없어도 통과하는지 확인한다.
3. 생성 타입에서 필수 필드라 fixture에서 지금 지우면 타입 오류가 난다. **fixture와 생성 타입은 api의 스펙이 바뀐 뒤 타입을 다시 만들 때 함께 지운다.** 그 전에는 1·2의 확인 결과만 api 세션에 알리면 된다.

`useMarketSessionQuery`가 쓰는 시장 세션 API는 이름만 비슷한 별개다. 건드리지 않는다.

## B. 스케줄러 수동 실행 버튼 (10 지침서 T13, api 배포 뒤)

**선행**: api `feat/admin-manual-run-response`가 운영에 나가고 `api-types.ts`를 다시 만든 뒤 시작한다. 지금의 api는 항상 본문 없는 202를 주므로 먼저 만들면 거절을 표시할 수 없다.

### api 계약 (확정, `feat/admin-manual-run-response`에 구현)

`POST /api/admin/scheduler/open`, `POST /api/admin/scheduler/close`. 요청 본문은 없다.

- 202: `{ "accepted": true, "reasonCode": null, "tradeDate": "2027-01-26", "windowStart": …, "windowEnd": … }`
- 200: `accepted: false`와 `reasonCode`. 오류가 아니므로 오류 토스트로 처리하지 않는다.
- `reasonCode`: `HOLIDAY`, `OUTSIDE_WINDOW`, `ALREADY_RUNNING`, `REPORT_PENDING`, `CALENDAR_UNAVAILABLE`
- 사유 문구는 `GET /api/meta`의 `manualRunRejectReasons`가 준다. 코드별 문구를 ui에 적지 않는다.
- `windowStart`·`windowEnd`는 `+09:00` 시각이다. `HOLIDAY`·`CALENDAR_UNAVAILABLE`이면 null이고, 이때 `tradeDate`는 오늘이다.
- 배포 직후 옛 api와 만나면 본문이 없을 수 있다. 본문이 없으면 접수됨으로 본다.

### 화면

- 위치: `app/(admin)/admin/trades`. "개장 실행", "마감 실행" 버튼 2개.
- `shared/ui/ConfirmDialog`를 쓰고 `typeToConfirm`으로 "개장 실행"·"마감 실행"을 직접 입력하게 한다. 실제 주문이 나가는 동작이다.
- 처리 중에는 다시 누를 수 없게 한다. 네트워크 오류가 나도 자동으로 재시도하지 않는다. 이미 접수됐을 수 있다.
- 접수됨 문구: **"실행을 시작했습니다. 주문은 거래 내역에서 확인하세요. 실패하면 관리자 텔레그램으로 알립니다."** 10 지침서의 "결과는 관리자 텔레그램으로 갑니다"는 쓰지 않는다. 성공 알림은 가지 않는다.
- 거절: 메타의 사유 문구를 보여 준다. `OUTSIDE_WINDOW`이면 `windowStart`~`windowEnd`를 KST로 함께 보여 준다.
- `accepted: true` 뒤에도 실행 직전 재판정에서 멈출 수 있다. 그래서 "완료"라고 쓰지 않는다.

### 테스트

접수됨, 거절 사유별 문구, 창 시각의 KST 표시, 타이핑 전 버튼 잠김, 처리 중 중복 클릭 차단, 본문 없는 202.

## 지킬 것

- kista-ui의 `CLAUDE.md`와 배포 일정 문서를 먼저 읽는다. 배포 일정에 줄을 넣는 것은 사용자 승인 뒤에만 한다.
- 다른 세션의 워크트리와 브랜치를 건드리지 않는다. push는 사용자가 요청할 때만 한다.
