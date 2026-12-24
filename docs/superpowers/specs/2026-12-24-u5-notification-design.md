# 13 U5 알림 정리와 알림 모듈 병합 설계 (2026-12-24)

기준 커밋은 `389441ef7`(`refactor/01-c-token-coordinator`, 배포 #29-1)이다. 지침서 13의 4절과 05의 18절을 구현 직전 수준으로 구체화한다. 두 문서와 다르면 이 문서가 우선한다. 경로의 `T/`는 `tradingcore/trading/application/service/`이다. 패키지 이름은 R7 전 기준이다.

상태: 6절의 결정은 2026-12-24에 모두 권고대로 확정됐다. S1은 브랜치 `fix/13-u5-notify-wording`에서 구현했다(배포 전). S2는 브랜치 `refactor/13-u5-notify-events`에서 구현했다(배포 전). S3는 브랜치 `refactor/13-u5-notify-single-channel`에서 구현했다(배포 전). S4는 브랜치 `refactor/13-u5-notify-listeners`에서 구현했다(배포 전). S5는 시작하지 않았다.

## 1. 지침서에서 바뀐 전제

| 지침서 13의 서술 | 지금 코드 | 영향 |
|---|---|---|
| `TradingErrorEvent` 38곳이 개발자용 문장을 사용자에게도 보낸다 | 34곳이고 사용자에게 가는 것은 2곳이다. 둘 다 사용자용 고정 문장이다 | 분류는 끝났다(2절). 내부 정보가 사용자에게 가는 문제는 이미 없다 |
| 리스너 선언이 세 가지다 | 매매·사용자 알림 리스너는 `@TransactionalEventListener(fallbackExecution = true)`로 통일됐다 | 할 일이 없다. `OrderCancelFailureNotifier`의 `phase = AFTER_COMMIT`은 기본값이라 지우기만 한다 |
| 알림 리스너도 EPR에 행을 남긴다 | `@DurableEventListener`만 남긴다(`decisions.md` "알림 리스너는 EPR로 재시도하지 않는다", 배포 #7-1) | 알림 이벤트·리스너의 이름과 위치를 바꿔도 새 고아 행이 생기지 않는다. #7-1 전에 쌓인 행만 배포 직전에 확인한다 |
| 관리자 알림을 `TradingErrorReporter` 한 통로로 모은다 | `decisions.md`가 `TradingErrorEvent(null, ...)` 반복 유지로 정했다(재검토 조건 없음) | 하지 않는다 |
| 사용자 문장은 notify 모듈에만 둔다 | 05의 6절 규칙 6은 업무 모듈이 무엇을 누구에게 보낼지 정한다고 했다. 가계부 리마인더가 이미 그렇게 옮겨졌다 | 05를 따른다. 문장은 발행 모듈의 리스너에 둔다 |
| 금액은 `Currency.format`("1,234.50 USD") | 사용자 문장용 `Currency.display`("$1,234.50")가 생겼고 화면 표기와 같다 | `display`를 쓴다 |
| 두 notify를 한 모듈로 합친다 | R7 뒤에도 엔진 → web 금지는 `ModuleGroups`로 남는다. `user`도 `trading :: api`에 의존한다 | 4절의 방식으로 병합한다 |

## 2. `TradingErrorEvent` 34곳 분류

| 위치 | 관리자 | 사용자 | 내용 |
|---|---|---|---|
| `T/OrderSubmitter` | 6 | 0 | 선점 실패, 접수 실패, 접수 결과 불명, DB 불일치, 취소 경합 |
| `T/VrCycleRolloverService` | 6 | 1 | 롤오버 데이터 누락, 종가 없음, 보류 |
| `T/TradingService` | 4 | 0 | 미반영 전략 제외, 리포트 대기·보류, 체크포인트 실패 |
| `T/TradingOrderExecutor` | 3 | 0 | 접수 중단, 부족 알림 실패 |
| `T/PrivacyBaseGuard` | 3 | 0 | 기준 매매표 이상, 점검 실패, 매도가 확인 |
| `T/TradingReporter` | 2 | 0 | 잔여 주문 취소 실패, 리포트 제외 |
| `T/DcaExecutionRecorder` | 2 | 0 | DCA 이력 불일치 |
| `T/support/TradingBatchGuard` | 1 | 1 | 단계 실패 |
| `T/TradingPriceFetcher`, `T/OrderSubmissionReconciler`, `T/UserTradingDataEraseService`, `T/support/TradingErrorReporter`, `T/support/TradingBatchShutdownCoordinator` | 각 1 | 0 | 시세 누락, 접수 결과 불명, 탈퇴 취소 실패, 예외 원문, 강제 종료 |
| 합계 | 32 | 2 | |

사용자 2곳에서 나가는 문장은 다음과 같다.
- `TradingBatchGuard.notifyUser` 직접 호출 3곳: 지난 체결 미반영, 현재가 없음, 보유 수량 감소로 매도 제외.
- `TradingBatchGuard.runSafely` 11곳: "{단계} 단계에서 오류가 발생했습니다. 관리자가 확인 중입니다."
- `VrCycleRolloverService.hold` 사유 2개: 인출 금액 초과, 다음 목표 평가금 0 이하.

## 3. 찾은 문제

1. **관리자 문구가 사실과 다르다.** `CycleRotationService`는 다음 시드가 1주 값보다 작으면 새 사이클을 열지 않고 전략을 멈춘다. 그런데 이때도 `adminSeedShortage`를 발행해 관리자에게 "축소된 배수로 사이클을 시작합니다"가 간다. 최소금액 미달로 실제로 시작하는 경우와 같은 이벤트를 쓰기 때문이다. 사용자 문구는 맞다.
2. **`InsufficientBalanceEvent`가 두 가지 일을 한다.** `userId`가 null이면 관리자용이고 아니면 사용자용이라, 쓰지 않는 필드를 0과 null로 채운다. `TradingErrorEvent`도 같은 방식이다.
3. **모든 사용자 오류의 제목이 "매매 오류 발생"이다.** 인출 금액을 조정해 달라는 안내처럼 오류가 아닌 것도 같은 제목으로 간다.
4. **기록·알림만 실패해도 사용자가 매매 오류를 받는다.** `TradingCandidatePlanner`의 "예수금 부족 알림"과 "DCA 회차 이력 기록" 단계가 실패하면 내부 단계 이름이 그대로 간다. DCA 이력 기록은 두 경우다. 주문을 저장한 뒤의 기록(`recordDcaOrdered`)이 실패해도 접수는 계속된다. 주문을 뺀 기록(`recordDcaDropped`)은 사용자 알림까지 함께 하므로, 실패하면 주문이 빠졌다는 사실이 전달되지 않는다.
5. **전략 이름과 금액 표기가 앱과 다르다.** 알림은 `INFINITE`, `$1234.50`이고 화면은 "무한매수법", "$1,234.50"이다. 종목과 전략의 순서도 문구마다 다르다.
6. **발송 규칙이 세 벌이다.** `TradingUserNotificationAdapter`, `UserChannelNotifier`, `CompositeUserNotificationAdapter`가 채널과 수신 설정을 각자 판정한다.
7. **매매 모듈이 사용자 봇 토큰을 들고 다닌다.** `TradingUserProfile`이 `BatchContext`에 실려 배치 전체를 지나가지만 매매 코드는 `userId`만 쓴다.
8. **수신자 조회 실패가 매매로 번질 수 있다.** 트랜잭션 밖에서 발행하면 리스너가 바로 실행되므로, 프로필 조회 예외가 발행한 쪽으로 돌아간다.
9. `CycleCompletedEvent`와 `CycleEndedEvent`는 필드 6개와 처리 결과가 같다. `MarketClosedEvent`(휴장)와 `MarketCloseEvent`(장 마감)는 이름으로 구분하기 어렵다.
10. `NotifyPort`는 공개 계약이지만 notify 밖 main 코드에서 쓰는 곳이 없다.

## 4. 목표 구조

### 4-1. 병합 방식

엔진 모듈은 web 묶음의 notify를 부를 수 없다. 검토한 방식은 세 가지다.

| 방식 | 판단 |
|---|---|
| **가. 발송 요청을 kernel 이벤트로 보낸다** | **채택.** 이미 있는 `UserPushNotificationRequestedEvent`를 넓힌 것이다. 가드, 테이블 소유, 모듈 순환을 건드리지 않는다 |
| 나. notify를 엔진 묶음으로 옮긴다 | 기각. `user` 의존을 포트로 뒤집어야 한다. `users`에 FK가 있는 푸시 토큰 테이블이 엔진 소유가 된다 |
| 다. 엔진에 발송 포트를 두고 web이 구현한다 | 기각. 단일 구현 포트가 새로 생기고, account·privacy·calendar가 포트를 둔 모듈에 의존해야 한다 |

```
업무 모듈(trading·account·privacy·calendar·finance)
  자기 이벤트 → 자기 리스너(adapter/out/notify)가 유형·제목·본문 결정
      → UserNotificationRequestedEvent(userId, type, title, html)
      → AdminNotificationRequestedEvent(error, message)
api.notify
  동기 @EventListener → 수신자 조회 → 수신 설정 → 텔레그램·푸시
```

### 4-2. 규칙

- **발송 통로는 `UserChannelNotifier` 하나다.** 수신자 조회까지 포함해 예외를 모두 삼키고 warn 로그를 남긴다. 유형별 수신 설정도 여기서만 본다.
- **메시지는 (제목, HTML 본문) 하나다.** 텔레그램은 그대로, 푸시는 `toPlainText`로 바꿔 보낸다.
- **이스케이프는 `TelegramHttpClient.html(template, args...)`이 맡는다.** 문자열 인자를 항상 이스케이프한다. 호출부는 원문을 넘긴다. DCA 상세와 개장 전 경고 줄처럼 여러 조각을 이은 값은 이스케이프하지 않은 채 이어서 인자 하나로 넘긴다. 미리 이스케이프하면 두 번 바뀐다.
- **표기는 "종목 전략라벨" 순서와 `Currency.USD.display`로 통일한다.** `ticker.name() + " " + type.getDescription()`이면 되므로 별도 포맷 클래스를 만들지 않는다.
- **`TradingErrorEvent`는 관리자 전용이 되어 `message`만 갖는다.** 사용자 2곳은 `TradingProblemEvent(userId, title, message)`를 발행한다.
- **`InsufficientBalanceEvent`는 사용자 전용으로 줄인다.** 관리자용은 `SeedShortageEvent(accountNickname, ticker, seed, started)`로 나눠 문제 1을 함께 고친다. `directionOrBuy()`는 EPR 행이 남지 않으므로 지운다.
- **`CycleEndedEvent`를 `CycleCompletedEvent`에 합친다.** `decisions.md`의 "합치지 않는다"(2026-11, 발행 흐름과 리스너 phase가 다름)는 뒤집는다. 지금은 두 리스너의 설정(`fallbackExecution = true`)과 처리가 같고, 한 종료 흐름에서 함께 발행되지 않아 중복 알림도 없다. `MarketClosedEvent`는 `MarketHolidayEvent`로 바꾼다.

### 4-3. 클래스 이동

| 지금(`tradingcore.notify`) | 이동 |
|---|---|
| `TradingAlertNotifier`, `CycleLifecycleNotifier`, `OrderCancelFailureNotifier` | `trading/adapter/out/notify`의 `TradingAlertNotifier` 하나로 합친다 |
| `TradingReportNotifier`, `RedisTradeEventPublisher` | `trading/adapter/out/notify`로 옮긴다. trading의 `allowedDependencies`에 `contract`를 더한다 |
| `ApiKeyExpiryNotifier` | `account/adapter/out/notify` |
| `PrivacyAlertNotifier` | `privacy/adapter/out/notify`. 롤백 뒤 리스너를 그대로 둔다 |
| `MarketCalendarChangeNotifier`(배포 #6-4) | `calendar/adapter/out/notify`. calendar의 `allowedDependencies`에 `kernel`을 더한다. S4 브랜치에는 이 클래스가 없어 main에 맞출 때 옮긴다 |
| `TradingUserNotificationAdapter`, `TradingNotifyAdapter`, `TradingUserProfiles`, `package-info` | 삭제한다. 문구는 각 리스너로 간다 |

`api.notify`에서는 `UserPushNotificationAdapter`, `UserNotificationPort`와 구현 분기, `NotifyPort`를 지운다. `CompositeUserNotificationAdapter`의 리스너 4개는 `user` 이벤트를 듣는 `UserStatusNotifier`로 남긴다. notify → user 의존은 순환이 아니므로 옮기지 않는다. finance도 `UserChannelNotifier` 직접 호출 대신 같은 이벤트를 발행한다. 그러면 notify의 공개 `api`가 비고 모든 모듈이 한 가지 방법만 쓴다.

`UserFcmCleanupListener`는 EPR 대상이므로 이름과 위치를 바꾸지 않는다. SSE 구독과 컨트롤러도 그대로 둔다.

## 5. 작업 순서

각 단계는 따로 커밋하고 앞 단계가 초록일 때만 다음으로 간다.

| 단계 | 내용 | 사용자에게 보이는 변화 | 배포 |
|---|---|---|---|
| S1 | `TelegramHttpClient.html`, 금액·전략 표기, 제목, 관리자 문구 수정. 제목과 관리자 문구를 나누려면 이벤트가 필요해 `TradingProblemEvent`·`SeedShortageEvent` 분리도 여기서 했다 | 있음(6절 D1~D4) | 단독 |
| S2 | `CycleEndedEvent` 합치기, `MarketClosedEvent` 이름 변경 | 없음 | S3와 함께 |
| S3 | kernel 이벤트 2개와 발송 통로 하나, 옛 어댑터 삭제 | D5에 따름 | S2와 함께 |
| S4 | 리스너를 발행 모듈로 옮기고 `trading-notify` 모듈 삭제 | 없음 | S5와 함께 |
| S5 | `TradingUserProfile`을 `userId`와 알림 설정으로 축소 | 없음 | S4와 함께 |

S5에서 알림 설정을 남기는 이유는 `MarketEventNotifier`가 발송 스레드를 줄이려고 미리 거르기 때문이다.

**시작 시점.** S2~S5는 모두 미리 구현했다. S4·S5는 #20~#29-1이 고치는 매매 파일을 넓게 건드리므로 앞 배포가 끝난 main에 맞춘 뒤 배포한다. S1은 #29-2 위에 쌓아 미리 구현했으므로 그 뒤에 배포한다. 마이그레이션, API 스펙 변경, 짝 ui는 없다.

### 검증

- S1: `NotificationMessageSnapshotTest`·`TradingUserNotificationAdapterTest`·`TradingNotifyAdapterTest`의 기대값으로 바뀐 문구를 고정한다. 특수문자가 든 닉네임이 한 번만 이스케이프되는지 본다.
- S1의 이벤트 분리: 새 이벤트마다 관리자·사용자 경로가 섞이지 않는지 본다. `SeedShortageEvent`는 멈춘 경우와 시작한 경우의 문구를 각각 고정한다.
- S2: 사이클 종료 알림이 배치와 수동 보정에서 각각 한 번만 가는지 본다.
- S3: 수신 설정을 끈 경우, 채널별 발송, 텔레그램만 실패, 푸시만 실패, 수신자 조회 실패를 `UserChannelNotifierTest`에 둔다. 조회 실패가 발행자에게 번지지 않는지는 실제 컨텍스트에서 확인한다.
- S4: 매매 알림이 두 번 가지 않는지와 `event_publication`에 행이 남지 않는지를 `EventPublicationRegistryTest`로 확인한다. S2에서 이 테스트의 이벤트를 `CycleCompletedEvent`로 바꿨다.
- 문서: `modules/tradingcore/notify.md` 삭제와 `CLAUDE.md` import 정리, `modules/api/notify.md`, `architecture.md` 모듈 표, `flows.yml`, `ModuleGroups`·`EngineModules`, `ModulithArchitectureTest` 모듈 목록.
- 배포 직전(S1 포함): `public.event_publication`에서 옛 알림 리스너의 미완료 행이 0인지 읽기 전용으로 확인한다. 남아 있으면 `docker-infra.md` 런북을 따른다.

### 알고 넘어가는 변화

- DCA 미주문 사유의 금액도 `$1,234.50`으로 바뀐다. 이 문장은 `dca_execution`에 저장되므로 배포 뒤 새로 생기는 회차 이력의 표기도 함께 바뀌고, 이미 저장된 이력은 그대로다.
- `app_error_logs`의 `caller`가 `TradingNotifyAdapter`에서 `TelegramAdapter`로 바뀐다. 주문 취소 실패의 `errorType`은 `IllegalStateException`에서 `RuntimeException`으로 바뀐다. 이 값으로 거르는 관리자 화면·경보는 없다(S3에서 확인). 이벤트를 거친 오류의 스택은 `com.kista` 프레임만 남긴다.
- 수신자 조회 실패를 notify가 삼키므로 `TradingOrderExecutor`의 "[잔고 부족 알림 실패]" 관리자 알림은 거의 나오지 않는다. notify의 warn 로그가 대신한다.

## 6. 사용자 결정 (2026-12-24 확정)

| 번호 | 질문 | 결정 |
|---|---|---|
| D1 | 금액을 `$1234.50`에서 `$1,234.50`으로 바꿀지 | 바꾼다. 화면 표기와 같아진다 |
| D2 | 전략을 `[INFINITE] SOXL`에서 `SOXL 무한매수법`으로 바꿀지 | 바꾼다. 화면의 라벨과 같아진다 |
| D3 | "매매 오류 발생" 제목을 나눌지 | 나눈다. 단계 실패는 그대로 두고, 주문을 내지 않은 안내는 "주문 건너뜀", VR 보류는 "사이클 전환 보류"로 한다 |
| D4 | DCA 이력 기록만 실패했을 때 사용자에게도 알릴지 | 주문이 정상 저장된 경우(`recordDcaOrdered`)는 관리자에게만 알린다. 주문이 빠진 경우(`recordDcaDropped`)는 "이번 DCA 주문 N건을 내지 않았습니다."를 한 번만 보낸다(일부 규칙만 빠진 날도 있어 건수를 적는다). "예수금 부족 알림" 단계는 S3 뒤 발송 실패가 번지지 않아 이 오류가 거의 나오지 않으므로 따로 고치지 않는다 |
| D5 | 가입 승인·거절 알림이 지금처럼 알림 채널 설정과 무관하게 연결된 수단 전부로 갈지 | 채널 설정을 따르게 한다. 기본 채널이 푸시라 텔레그램 봇을 연결하지 않은 가입자는 지금과 같고 예외 경로가 사라진다. 채널을 끈 사용자는 받지 않는다. 거절 문구 두 가지는 "가입 신청이 거절되었습니다."로 맞춘다 |

3절 1번의 관리자 문구 수정은 명백한 오류라 결정 없이 S1에 넣는다.

## 7. 후속 수정

- 증권사가 거절한 DCA 주문의 기록이 실패하면 관리자만 알고 남은 거절 주문의 기록도 건너뛰던 것을 브랜치 `fix/dca-reject-record-isolation`에서 고쳤다(배포 전). D4와 같이 기록은 건별로 격리하고, 기록하지 못한 건수를 사용자에게 한 번 알린다.

## 8. 하지 않는 것

- 알림 발송 이력 저장, 재시도 큐(12 A3, `decisions.md`).
- 관리자 문장의 enum·카탈로그화, `TradingErrorReporter`로 통일.
- 푸시 토큰 테이블 이동, SSE 구조 변경.
- 알림 유형(`NotificationType`)과 수신 설정 화면 변경.
