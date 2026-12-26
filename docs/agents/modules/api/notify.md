## com.kista.api.notify

Spring Modulith 모듈(CLOSED) — Telegram/FCM **순수 아웃바운드 알림 게이트웨이**. 자체 서비스 없음, 다른 모듈 서비스·trading-core HTTP 호출 0 (가드: `HexagonalArchitectureTest.notify_must_stay_pure_outbound_gateway` — `..application.service..`·`org.springframework.web.client..` 의존 금지). NamedInterface 없음: 다른 모듈은 kernel의 발송 요청 이벤트만 발행하고 notify를 참조하지 않는다.

- **사용자 알림**: 업무 모듈 리스너(각 모듈의 `adapter/out/notify`)가 유형·제목·HTML 본문을 정해 `UserNotificationRequestedEvent`를 발행한다. `UserChannelNotifier`가 유일한 발송 통로다 — 수신자 조회 → 유형별 수신 설정 → 텔레그램·FCM. 조회까지 포함해 예외를 모두 삼키고 warn만 남겨 발행자(매매 흐름)로 번지지 않는다(유실 허용). 푸시 본문은 `TelegramHttpClient.toPlainText`로 바꾼다. 유형이 null이면(가입 승인·거절) 채널만 따른다. `FcmAdapter.send`는 package-private이다.
- **관리자 알림**: `AdminNotificationRequestedEvent`(종류 `AdminNotificationType`, 오류는 원문, 정보는 HTML)를 `AdminNotifier`가 받아 활성 관리자마다 정한 종류·수단으로 보낸다(`AdminNotificationSettingsPort`). 조회가 실패하면 마지막(기동 때도 읽음) 목록으로 텔레그램만 보낸다(푸시 기기도 DB에 있다). 푸시 본문은 1,000자로 자른다(4KB를 넘으면 FCM이 거절하고 `FcmAdapter`가 기기를 지운다). 오류는 발송 전 `AppErrorRaisedEvent`를 발행해 ops 리스너가 `app_error_logs`에 저장한다(`notify → ops` 의존 없음). notify 안 리스너(`SchedulerNotifier`·`UserDeletedNotifier`·`UserStatusNotifier`)는 `AdminNotifier`를 직접 부른다.
- 두 요청 이벤트는 동기 `@EventListener`라 EPR 행이 없다(재시도하지 않는 이유 → `decisions.md`). 트랜잭션 밖(커밋 뒤 리스너 등)에서만 발행한다.
- 허용되는 `notify → user` 의존: user 이벤트 구독(가입·승인·거절·재신청 알림, `UserSessionsEndedListener`는 커밋 뒤 그 사용자의 체결 스트림을 모두 닫는다 — 스트림이 kista-web 메모리에 있어 발행도 kista-web이어야 하고, 놓쳐도 5분 안에 끊겨 EPR 행을 남기지 않는다), `UserPort`/`UserSettingsPort`/`AdminNotificationSettingsPort`, `TelegramBotInfoPort`·`PushDevicePort` 구현. notify는 market·finance를 모른다. market 수집 실패는 `SchedulerNotifier`의 FAILED 알림으로 간다.
- `TradeSseEmitterRegistry`는 포트 없이 구체 클래스를 직접 주입한다(호출자 `TradeStreamController`·`RedisTradeEventSubscriber`·`UserSessionsEndedListener`가 같은 모듈). 패키지 세그먼트 `sse`를 유지해야 한다 (가드: `HexagonalArchitectureTest.sse_emitter_registry_must_not_be_used_in_application_layer`). SSE wire 타입은 `shared.contract`의 `TradeEventMessage`/`TradeEventEnvelope`이고 `TradeLegSummary`(sharedkernel)와 별개다.
- `SchedulerNotifier`는 trading-core 잡(`TRADING_JOBS`)의 시작·완료를 건너뛰고 실패만 알린다. 이름 목록은 `SchedulerNotifierTradingJobsTest`가 trading-core 소스와 대조한다. 매시 도는 `HOURLY_JOBS`도 같다. 그 밖의 잡은 시작을 알리지 않고 완료·실패·수동 건너뜀만 보낸다. 오류 본문은 `TelegramHttpClient`가 500자로 자른다(매매 알림 공용, 전체는 `app_error_logs`).
- 텔레그램은 발송 전용이다(인바운드 없음, `decisions.md`). 신규 가입 관리자 알림은 닉네임 없이 UID만 담은 버튼 없는 일반 메시지이고 승인·거절은 관리자 웹 화면에서 한다. 매매 알림 문구는 trading `TradingAlertNotifier`·`TradingReportNotifier`, account `ApiKeyExpiryNotifier`, privacy `PrivacyAlertNotifier`가 정한다.

### FCM 토큰·FID 저장 규칙
한 사용자가 같은 플랫폼 기기를 여러 개 가질 수 있어 등록할 때 다른 기기 것을 지우지 않는다. 같은 값이 이미 있으면 소유자만 바꾼다. 토큰에서 FID로 옮기는 중이라 둘 다에 보낸다(전환 조건 → `decisions.md` "FCM 토큰 경로").

### 텔레그램 전송 (`TelegramHttpClient`)
- 텔레그램 HTTP 전송은 `com.kista.shared.platform.telegram.TelegramHttpClient` 하나로 root와 trading-core가 공용한다. 새 텔레그램 API 호출은 이 클래스에 메서드를 추가하고 notify·user에 `RestClient`를 직접 쓰지 않는다. 사용자 botToken 호출이 필요하면 소유 모듈 포트(예: user `TelegramBotInfoPort`)를 `adapter/out/gateway` 어댑터(`TelegramBotInfoAdapter`)가 구현·위임한다.
- `RestClient` 빈이 여러 개라 빈 이름은 `telegramRestClient`/`telegramHttpClient`다. 주입은 필드명 `telegramRestClient` 또는 `TelegramHttpClient` 타입으로만 받는다(불일치 시 `NoUniqueBeanDefinitionException`).
