# 05 단계 R — 모듈 재구성 계획 (2026-12-03)

근거: 지침서 `fable-review/guides/05-modules-and-processes.md` 6절, 14-4 "단계 R", 14-5, **16절(이 계획과 함께 추가한 보정 — 6·14절과 다르면 16절 우선)**. 로드맵 N2.

## 사용자 결정 (2026-12-03)

1. Gradle 서브프로젝트 단일화(원래 단계 G의 첫 항목)를 **R0으로 당겨 R 앞에 둔다**. G에는 UI 진입점 정리·문서 전면 갱신만 남는다.
2. 알림은 **단일 `notification` 모듈**로 합친다(R0 뒤라 가능). → 2026-12-10 재측정으로 R4에서는 불가(05 18절). ⑦ 뒤에 13 U5와 함께 병합한다(사용자 결정 2026-12-10, Q-38).
3. V25(`31b328ac9`, `trading.user_notify_profile` drop)는 **R보다 먼저 단독 배포**한다. R 커밋은 V25 배포 확인 뒤 main에 올린다(그 전엔 브랜치/worktree).
4. 13 U5(N16, 알림 발송 통로)·U7(N22, 런타임 설정 한 벌)은 R에 흡수하지 않고 **R 뒤에 따로** 한다. R은 동작 보존 리팩토링만.

## 14-5 전제 재측정 (X 완료 뒤, `31b328ac9` 기준)

| 전제 | 현재 | 처리 |
|---|---|---|
| kernel 42타입, 이벤트 4 + `SchedulerLifecycleEvent` | 41타입, 이벤트 3(`AppErrorRaised`·`UserDeleted`·`UserPushNotificationRequested`) + `SchedulerLifecycleEvent`. `Market`·`CryptoTradingRules`·`UserNotifyProfileChangedEvent` 없음 | 착수 때 재측정 |
| EPR 리스너 R 16·T 20 | `@TransactionalEventListener`/`@ApplicationModuleListener` 메서드 R 약 16·T 18 | R5 착수 때 메서드 단위 표(클래스·이벤트·EPR 행 생성 여부) — 아래 "R5 실행 기록" |
| 이벤트 클래스 34개 중 22개 `*.application.event` | 32개 중 27개 | R7 범위 |
| `PENDING_REMOVAL_CEILING` 82 | 59 (`HexagonalArchitectureTest:71`) | R6에서 포트 삭제마다 함께 내림 |
| 01 단계 B 선행 | UseCase 인터페이스 0 — 충족 | 01 단계 C 상태는 R6 착수 때 확인 |
| X8: `TradeEventEnvelope`·`Message` → notification `events` | web↔worker Pub/Sub 프로세스 경계 wire라 constraints상 `shared.contract`가 맞다 | contract 유지(16절) |
| ⑦ `com.kista.<module>` | 3-서브프로젝트 + `GradleModuleBoundaryTest`(자기 루트 패키지만, tc→api 금지)와 충돌 | R0로 해소 |
| `NotificationChannel`·`NotificationType` → user | tc가 참조(tc→api 금지) | R0로 해소 안 됨(패키지 루트 그대로) — kernel 유지, R4(notification 단일화)에서 재판정 |
| `StrategyTicker`·`OrderDirection`·`OrderType`·`Currency` | `shared.contract`(FIDA·TradeEventMessage)가 참조 | 이동 불가 — R0은 Gradle만 합쳤고 contract 가드가 kernel 참조만 허용, matching 가드도 같은 타입을 kernel에서만 허용(2026-12-05 실측). kernel 유지 |
| `UsTradeDates`(platform) → calendar | shared `KstTradeDates`가 참조 | 둘을 함께 옮긴다 |
| `TossPriceApi` 세션 판정 복제 | 이미 없음 | 할 일 없음 |
| Redis에 FQCN | 전부 `StringRedisTemplate` + 명시 `writeValueAsString`, `@class` 없음 | 안전 |
| decisions "`UserFcmCleanupListener`는 user 모듈" | 실제 `api/notify/adapter/out/gateway/` | R5에서 뺐다 — 05 18절(user 리스너는 user→notify 순환이라 ⑦ 뒤 13 U5). decisions 문구는 그때 고친다 |

decisions.md: 재제안 금지 — "notify는 순수 outbound", "Pub/Sub `@PostConstruct` 유지", "admin·web 셸 해체", "fida 별도 레포". 트리거 충족(재판정) — "admin 서비스 분리 구조 유지"(R3), "토스 체결 조회 날짜 US 세션일 + 1"(R2).

## 배포 단위

단위마다 별도 커밋 묶음·별도 배포·2거래일 관찰. web·worker는 같은 SHA로 함께. 모든 단위 공통: `flows.yml` `code:`·README·모듈 `CLAUDE.md`·`docs/agents/modules/*.md`·ArchUnit FQCN 문자열 갱신, 14-4 "단계 R" 기본값 적용.

| # | 단위 | 내용 | EPR 런북 |
|---|---|---|---|
| 0 | V25 단독 | `31b328ac9` + 문서 커밋 push·배포·확인(push는 사용자 요청 시) | 없음 |
| R0 ✅(2026-12-03 커밋, 배포 전) | Gradle 단일화 | `:trading-core`·`:shared` 소스를 루트 프로젝트로. trading-core 테스트 전용 `TradingApplication`·`application.yml`, testFixtures, `workingDir` 특례 삭제. `GradleModuleBoundaryTest`를 패키지 방향 규칙(tradingcore → api 금지, shared → 그 밖 금지)으로 재작성 — 규칙의 뜻 유지. CI `detect-deploy-scope.sh`·Dockerfile·`commands.md`·`testing.md` 경로 정리. 패키지명 불변 → FQCN 불변 | 없음 |
| R1 | kernel 해체(이벤트 제외) | `findings/10` I-1 원 소유: `UserRole`·`UserStatus` → user, 상태 enum·정책 record → trading, `BrokerSettings` → broker, `ReturnMetrics` → stats, `TimeZones`·`KstDays`·`KstDateRange`·`DateRangePreset` → platform.time, `AccountNumberMasker` → platform.text(18타입 이동, kernel 잔류 23타입). 실측으로 kernel 유지: Strategy 핵심·Dca*·Order*·`Currency`·`Quantities`·`Broker`(matching·contract 가드, Broker 필드 참조), `Notification*`(R4 재판정), `MarketSession`(R2 이월). 이유 → `modules/shared/kernel.md` | 없음(`@Enumerated`는 상수 이름만) |
| R2 | calendar | `marketcalendar` → `calendar`, `DstInfo`·`SessionTradeDates`·`UsTradeDates`·`KstTradeDates` 흡수. 시간 가드 허용 목록 FQCN, Toss "+1" 재판정 | 없음(리스너 없음) |
| R3 | admin·web 해체(리스너 제외) — **05 17절로 범위 축소: 관리자 컨트롤러·서비스는 ops로, 소유 모듈 이동은 ⑦ 이후 이월** | 관리자 컨트롤러는 소유 모듈 `Admin*Controller`(tc 쪽은 `@EngineEndpoint`·`CaddyRoutingTest`), 남는 것(런타임 설정·감사·오류 로그·텔레그램 webhook) → `ops`. `api.web` advice·보안 → platform, 조립(`MetaController` 등) → app. 빈 `trading-web` 삭제, `ExceptionResponseTableTest` 2벌 통합. **admin 패키지는 리스너 3개(`AppErrorRaisedListener`·`UserSeedPromotedAuditListener`·`AppErrorLogPersistenceAdapter`)만 남은 채 R5까지 유지** | 없음 |
| R4 | `tradingcore.notify` 단일 구현 포트 삭제 — **05 18절로 범위 축소: 모듈 병합은 ⑦ 뒤로 이월(Q-38)** | `TradingNotifyPort`·`TradingUserNotificationPort`·`TradingRealtimeNotificationPort`를 지우고 리스너가 같은 패키지의 어댑터를 직접 주입받는다. `PENDING_REMOVAL_CEILING` 59 → 53, 대기 항목 실측 56 → 53. `NotificationChannel`·`NotificationType`은 재판정 결과 kernel 유지. 리스너 FQCN·메서드·이벤트 타입 불변 | 없음 |
| R5 | ⚠ 이벤트·리스너 이동 | 남의 이벤트를 듣는 notifier → 발행 모듈, admin 리스너 → ops, `UserFcmCleanupListener` → user. 커밋에는 이동만. **착수 전 05 18절 확인 — user·매매 notifier는 발행 모듈로 옮기면 순환이라 R5에서 빼고 ⑦ 뒤 13 U5·모듈 병합과 함께 옮긴다(Q-38). R5는 market·benchmark·finance·admin 리스너만** | **대상**: `docker-infra.md` "배포 직전 EPR 정리 런북". 직전 `public`·`trading` 미완료 0, 남으면 리스너만 이동은 `listener_id` UPDATE, 하루 넘게 남으면 행 목록과 함께 사용자 결정 |
| R6 | 공개 범위 축소 + `allowedDependencies` | NamedInterface는 `api`·`events`만. 한 모듈씩, 깨진 참조는 호출 쪽이 `api` 서비스를 쓰게. CEILING 하향 | 없음 |
| R7 | ⚠ `com.kista.<module>` 루트 rename | 마지막, 한 커밋·한 배포. 15·N8·N9 등 큰 작업이 열려 있으면 미룬다 | **전량 대상**(이벤트 FQCN 전부 변경) |

## R5 실행 기록 (2026-12-12, 브랜치 `r5-listener-move` — main 미반영, push만)

r4 5커밋을 main 위로 cherry-pick한 뒤 R5 2커밋. 이벤트 클래스는 그대로, 리스너만 옮겼다.

| 옛 위치 | 새 위치 | 리스너 | EPR 행 | 정리 |
|---|---|---|---|---|
| `notify.adapter.out.gateway.AlertNotifier.onFearGreedFetchFailed` | `market.adapter.out.notify.FearGreedAlertNotifier` | TL(fallbackExecution) | 생김 | 알림 1건, `listener_id` UPDATE |
| `notify.adapter.out.gateway.AlertNotifier.onBenchmarkAlertRaised` | `benchmark.adapter.out.notify.BenchmarkAlertNotifier` | TL(fallbackExecution) | 생김 | 알림 1건, `listener_id` UPDATE |
| `admin.adapter.in.event.UserSeedPromotedAuditListener.on` | `ops.adapter.in.event.UserSeedPromotedAuditListener.on` | TL + `REQUIRES_NEW` | 생김 | 감사 행 INSERT라 비멱등 — 런북대로 DELETE(감사 1행 손실) 또는 사용자 결정 |
| `notify.adapter.out.gateway.FinanceReminderChannelNotifier` | `finance.adapter.out.notify` | 동기 `@EventListener` | 없음 | 없음 |
| `admin.adapter.in.event.AppErrorRaisedListener` | `ops.adapter.in.event` | 동기 `@EventListener` | 없음 | 없음 |

- `AlertNotifier`는 두 이름으로 나눴다(모듈마다 한 클래스, 빈 이름 충돌 회피). `UserChannelNotifier`는 타입 단위 `@NamedInterface("api")`(finance가 쓰는 유일한 notify 타입).
- 안 옮긴 것: `UserDeletedNotifier`·`CompositeUserNotificationAdapter`·`UserFcmCleanupListener`·tradingcore notifier(05 18절), `SchedulerNotifier`(발행자가 shared.platform).
- 배포 직전(사용자, 운영 DB): `public`·`trading` 두 테이블에서 `SELECT id, listener_id, publication_date FROM <schema>.event_publication WHERE completion_date IS NULL AND (listener_id LIKE 'com.kista.api.notify.adapter.out.gateway.AlertNotifier.%' OR listener_id LIKE 'com.kista.api.admin.%');` 0행이면 그대로 배포, 남으면 위 표대로 처리하고 완료 위장 금지. web·worker 둘 다 교체된 뒤 같은 쿼리를 다시 본다(`deploy/hooks/epr-orphans.sh`가 남은 고아를 막는다).

## R6 실행 기록 (2026-12-12, 브랜치 `refactor/r6-public-api-narrowing` — R5 위, main 미반영, push만)

- 01 단계 C 상태(착수 때 확인): 미착수. 단계 C는 02(N7) 뒤라 포트 삭제가 없다 → `PENDING_REMOVAL_CEILING` 53 그대로.
- 패키지 통째 공개 `domain`·`port`·`schedule`·`application`(broker)·`marketdata`(broker 타입 단위)를 지우고, 바깥이 실제로 쓰는 타입 72개에만 타입 단위 `@NamedInterface("api")`를 달았다. `event` 패키지는 `events`로 이름만 바꿨다. 시그니처·필드 타입은 propagate로 함께 공개된다.
- 바깥이 주입하는 포트(broker 9·trading 3·user 2·notify 1)는 호출 쪽을 서비스로 바꾸지 않고 포트에 `api`를 달았다. 포트를 걷는 일은 01 단계 C 몫(decisions.md "NamedInterface 공개 범위(R6)").
- matching은 정지 조건대로 `kernel` 통째 공개 유지(35타입, 전부 계산 입력·출력).
- 15개 CLOSED 모듈에 `allowedDependencies`(OPEN shared 모듈도 이름으로 적는다). 가드: `ModulithArchitectureTest`의 이름 검사·선언 검사 + Modulith `verify()`.
- 동작·빈·FQCN 변경 없음(어노테이션과 package-info뿐). EPR·운영 DB 영향 없음. 배포는 R5 뒤, web·worker 같은 SHA.

문서 항목(R 중 해당 단위에서): `AccountBudgetLock` 주석을 "엔진 단일 프로세스 전제(05 1-1)"로(14-5), 모듈 관계도 Modulith `Documenter` 전환은 G.

## R7 실행 기록 (2026-12-12 Duet `duet/refactor/r7-package-rename`, 2026-12-18 `deploy/1229-03` 위로 다시 올림 — main 미반영)

손으로 만든 rename 커밋은 모든 브랜치와 거의 모든 파일에서 충돌한다. 그래서 R7을 셋으로 나눴다.

1. **준비 커밋(동작 불변, 먼저 병합 가능)**: 루트 접두사로 엔진·web·shared를 가르던 코드를 모듈 목록으로 바꿨다. `EngineModules`(main, `RoleRoutingGuard`가 씀)·`ModuleGroups`(test), `RootPackageBoundaryTest`·`HexagonalArchitectureTest`·Caddy·아키맵·루트 문자열을 쓰던 테스트 5개. `ApiApplication` 스캔·자동구성 패키지·`@ConfigurationPropertiesScan`을 모듈 목록으로(가드 `ApplicationScanScopeTest`), `ClockConfig`를 app 모듈로. 새 모듈을 만들면 `EngineModules` 또는 `ModuleGroups`와 `ApiApplication` 목록에 넣는다(`ModulithArchitectureTest`·`ApplicationScanScopeTest`가 빠지면 실패).
2. **스크립트** `scripts/r7/package-rename.sh`: `git mv` + 코드·설정·배포 스크립트·에이전트 문서의 FQCN·경로 치환 + `ApiApplication`을 `com.kista`로·`@Modulithic` additionalPackages 제거·`KistaTestApplication` 삭제. `docs/superpowers`(이력)·Flyway 마이그레이션은 건드리지 않는다. 코드에 옛 루트가 남으면 실패, 문서에 남으면 목록만 찍는다. macOS 기본 bash 3.2와 BSD grep에서도 돈다(연관 배열·`mapfile`·`grep -Z`를 쓰지 않는다).
3. **시험 실행**(브랜치를 남기지 않는다): 2026-12-12 R6 위(리눅스)에서 test 3711·integration 63·bootJar·`.github` bats 39 통과. 2026-12-18 `deploy/1229-03` 위에서 macOS `/bin/bash` 3.2로 다시 돌려 아키텍처 가드·`ApplicationContextLoadTest` 통과, 문서 잔여 2곳(`testing.md`·`.claude/agents/test-writer.md`의 `KistaTestApplication`).

준비 커밋의 모듈 목록 중복(`ApiApplication` 3벌 + `EngineModules`·`ModuleGroups`)은 유지한다. 어노테이션 값은 배열 상수를 받지 않아 목록을 한 곳으로 모을 수 없고, 제외 필터(`@ComponentScan` REGEX)로 바꾸면 R7 커밋에 판정 로직 변경이 섞이거나(⑦ 뒤에만 가능) ⑦ 전에는 `com.kista` 스캔이 테스트 부트스트랩까지 끌어온다. 빠짐은 `ApplicationScanScopeTest`·`ModulithArchitectureTest`가 잡는다.

매핑: `com.kista.{api,tradingcore,shared}.<모듈>` → `com.kista.<모듈>`, 예외 `tradingcore.notify` → `tradingnotify`(web `notify`와 이름이 겹친다, 모듈 ID `trading-notify` 그대로 — 두 notify 병합은 ⑦ 뒤 13 U5, Q-38), 테스트 지원 → `support.{engine,web,shared}`, 모듈 문서 `docs/agents/modules/<루트>/<ID>.md` → `modules/<ID>.md`. 모듈 ID·allowedDependencies·NamedInterface는 그대로(explicitly-annotated). 이 매핑(`tradingnotify`·`support.{engine,web,shared}`·`com.kista.ApiApplication`)은 사용자 확인(2026-12-13).

R7 배포 절차: (1) 05 6절 정지 조건 확인 — 15·N8(03)·N9(06 T3~T7)가 열려 있으면 미룬다 (2) 그때의 main에서 깨끗한 트리로 스크립트 실행 → 문서 남은 줄 손질 → test·integration·bootJar → 한 커밋 (3) 열린 브랜치는 R7 커밋 뒤 각자 같은 스크립트를 돌려 맞춘다(스크립트는 이미 옮긴 루트가 없으면 멈추므로 브랜치에서는 리베이스 뒤 새 파일만 손질) (4) 배포 직전 `public`·`trading` EPR 미완료 0(`docker-infra.md` 런북, `deploy/hooks/epr-orphans.sh`가 남은 row를 막는다) (5) web·worker 같은 SHA, 한 번에.

## 실행

- 구현은 `superpowers:subagent-driven-development`, R0부터 새 세션에서.
- 단위마다 태스크별 리뷰 → 커밋 → 사용자 push 요청 → 배포 → 2거래일 관찰 → 다음 단위.
- 진행 상황은 로드맵 N2 칸에 적는다. 끝나면 이 파일은 삭제하고 남길 결정은 `decisions.md`로.
