## com.kista.api.notify

Spring Modulith 모듈(CLOSED) — Telegram/FCM **순수 아웃바운드 알림 게이트웨이**. 자체 서비스 없음, 다른 모듈 서비스·trading-core HTTP 호출 0 (가드: `HexagonalArchitectureTest.notify_must_stay_pure_outbound_gateway` — `..application.service..`·`org.springframework.web.client..` 의존 금지). 타입 단위 "api"는 `UserChannelNotifier`·`NotifyPort` 둘(시그니처 타입 propagate), 나머지 internal.

- `NotificationRecipient`는 notify가 실제로 읽는 필드만 담은 notify 소유 투영이다. notify 안에서 `User`/`UserSettings`는 gateway 어댑터에서만 import하고 변환은 `NotificationRecipients.from(User)` 한 곳이 맡는다.
- 알림 유형 무관 사용자 채널 라우팅은 `UserChannelNotifier`가 단일 지점이다 — 설정 게이트(`UserSettings.isNotificationEnabled`) 뒤 텔레그램·FCM leg를 각자 try/catch로 격리해 한쪽 실패가 다른 쪽·호출자로 전파되지 않는다. 새 알림 유형의 리스너는 이벤트를 발행한 모듈의 `adapter/out/notify`에 두고(05 R5, 6절 규칙 6 — 예: finance `FinanceReminderChannelNotifier`) (유형, 제목, 본문) 매핑만 해 여기에 위임하며 라우팅을 복제하지 않는다. FCM 라우팅 판정은 `UserPushNotificationAdapter`(`PushNotificationPort`)가 단일 지점이고 `FcmAdapter.send`는 package-private이다.
- `TelegramAdapter.notifyError`는 발송 전 `AppErrorRaisedEvent`를 발행해 ops 리스너가 `app_error_logs`에 저장하게 한다(trading-core `TradingNotifyAdapter.notifyError`와 동일 구조). 그래서 `notify → ops` 의존은 만들지 않는다.
- 허용되는 `notify → user` 의존: user 이벤트 구독(가입·승인·거절·재신청 알림, `UserSessionsEndedListener`는 커밋 뒤 그 사용자의 체결 스트림을 모두 닫는다 — 스트림이 kista-web 메모리에 있어 발행도 kista-web이어야 하고, 놓쳐도 5분 안에 끊겨 EPR 행을 남기지 않는다), `UserPort`/`UserSettingsPort`, `TelegramBotInfoPort` 구현. notify는 market·finance를 모른다 — finance 알림 리스너(`FinanceReminderChannelNotifier`)는 발행 모듈에 있고 `UserChannelNotifier`를 부른다. market 수집 실패는 `SchedulerNotifier`의 FAILED 알림으로 간다. user·매매 리스너는 순환이라 ⑦ 뒤 13 U5와 함께 옮긴다(05 18절, Q-38).
- `TradeSseEmitterRegistry`는 포트 없이 구체 클래스를 직접 주입한다(호출자 `TradeStreamController`·`RedisTradeEventSubscriber`·`UserSessionsEndedListener`가 같은 모듈). 패키지 세그먼트 `sse`를 유지해야 한다 (가드: `HexagonalArchitectureTest.sse_emitter_registry_must_not_be_used_in_application_layer`). SSE wire 타입은 `shared.contract`의 `TradeEventMessage`/`TradeEventEnvelope`이고 `TradeLegSummary`(sharedkernel)와 별개다.
- `PushNotificationRequestedListener`(동기 `@EventListener`): trading-core가 발행하는 `UserPushNotificationRequestedEvent`를 같은 프로세스에서 받아 `PushNotificationPort`로 FCM 발송한다. EPR 행을 남기지 않고 실패는 warn 후 삼킨다(푸시 유실 허용).
- `SchedulerNotifier`는 trading-core 잡(`TRADING_JOBS`)의 시작·완료를 건너뛰고 실패만 알린다. 이름 목록은 `SchedulerNotifierTradingJobsTest`가 trading-core 소스와 대조한다. 시작은 알리지 않고 완료·실패·수동 건너뜀만 보낸다. 오류 본문은 `TelegramHttpClient`가 500자로 자른다(매매 알림 공용, 전체는 `app_error_logs`).
- 텔레그램은 발송 전용이다(인바운드 없음, `decisions.md`). 신규 가입 관리자 알림은 닉네임 없이 UID만 담은 버튼 없는 일반 메시지이고 승인·거절은 관리자 웹 화면에서 한다. **매매 알림 리스너 8종은 `com.kista.tradingcore.notify` 소유** → `modules/tradingcore/notify.md`.

### FCM 토큰·FID 저장 규칙
한 사용자가 같은 플랫폼 기기를 여러 개 가질 수 있어 등록할 때 다른 기기 것을 지우지 않는다. 같은 값이 이미 있으면 소유자만 바꾼다. 토큰에서 FID로 옮기는 중이라 둘 다에 보낸다(전환 조건 → `decisions.md` "FCM 토큰 경로").

### 텔레그램 전송 (`TelegramHttpClient`)
- 텔레그램 HTTP 전송은 `com.kista.shared.platform.telegram.TelegramHttpClient` 하나로 root와 trading-core가 공용한다. 새 텔레그램 API 호출은 이 클래스에 메서드를 추가하고 notify·user에 `RestClient`를 직접 쓰지 않는다. 사용자 botToken 호출이 필요하면 소유 모듈 포트(예: user `TelegramBotInfoPort`)를 `adapter/out/gateway` 어댑터(`TelegramBotInfoAdapter`)가 구현·위임한다.
- `RestClient` 빈이 여러 개라 빈 이름은 `telegramRestClient`/`telegramHttpClient`다. 주입은 필드명 `telegramRestClient` 또는 `TelegramHttpClient` 타입으로만 받는다(불일치 시 `NoUniqueBeanDefinitionException`).
- 사용자 봇 알림 규칙은 `modules/tradingcore/notify.md` "사용자 봇 발송 규칙"과 `architecture.md` "웹 계층 공통".
