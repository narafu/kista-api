## com.kista.tradingcore.notify

com.kista.tradingcore.notify/ ← Spring Modulith 모듈(CLOSED) — 매매 알림 리스너 6종과 SSE 발행기. **순수 리스너 sink(NamedInterface 없음, 외부 소비자 0)** — trading이 발행하는 이벤트 15종(DCA 회차 미주문 `DcaRoundSkippedEvent` 포함 — `TradingAlertNotifier`가 구독해 사용자 알림)(`trading.application.event`, `"events"` NamedInterface)·privacy `PrivacyAlertRaisedEvent`를 구독하고 trading 타입 단위 "api"(`TradingReport`·`TradeLegSummary`)를 읽을 뿐이라 trading은 이 모듈을 모른다(`trading → tradingcore.notify` 참조 0). 루트 notify 모듈이 아니라 trading-core 소속이며 모듈 ID는 `trading-notify`(api.notify의 `notify`와 겹치지 않게 — 한 애플리케이션 Modulith 모델). `ApiApplication`의 `scanBasePackages`(`com.kista.tradingcore`)에 포함된다
  adapter/out/gateway/ ← 리스너 6종(ApiKeyExpiryNotifier/TradingAlertNotifier/CycleLifecycleNotifier/OrderCancelFailureNotifier/TradingReportNotifier/PrivacyAlertNotifier)과 RedisTradeEventPublisher. 리스너는 유형·제목·HTML 본문만 정해 kernel `UserNotificationRequestedEvent`·`AdminNotificationRequestedEvent`를 발행하고, 발송은 api.notify가 같은 프로세스에서 동기로 한다. 문구의 문자열 인자는 `TelegramHttpClient.html`이 이스케이프하므로 원문을 넘긴다. 실시간 알림 wire는 `contract.notify.TradeEventMessage`/`TradeEventEnvelope`(root 구독측과 공유)

**사용자 봇 발송 규칙**: 수신자·유형별 수신 설정(`NotificationType`)·채널 판정은 api.notify `UserChannelNotifier` 한 곳이 하고 실패를 삼킨다 → `modules/api/notify.md`. 유형을 끄면 텔레그램·푸시가 함께 멈춘다(SSE는 계속). `MarketEventNotifier`만 발송 스레드를 줄이려고 미리 거른다.

**EPR 소유**: 한 컨텍스트의 `public.event_publication` 하나를 `kista-worker`만 재발행한다(`REPUBLISH_OUTSTANDING_EVENTS_ON_RESTART=true`, docker-compose.yml. `kista-web`은 false — 둘 다 true면 이중 claim). 매매 알림 리스너는 EPR 행을 남기지 않아 재발행되지 않는다(`decisions.md` "알림 리스너는 EPR로 재시도하지 않는다"). 길이 제한·429 재시도·실패 집계(`telegram.send.failures`)는 `TelegramHttpClient`가 맡는다. `trading.event_publication`은 3 role 시절 레거시다.

`ApiKeyExpiryNotifier`는 account `ApiKeyExpiringEvent`(`ApiKeyExpiryScheduler` 10:00 KST, D-30/D-7/D-0)를 구독하며, 수신 여부는 `API_KEY_ALERT` 설정이 정한다. 트랜잭션 밖 발행이라 `fallbackExecution = true`.
