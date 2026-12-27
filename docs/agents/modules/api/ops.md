## com.kista.api.ops

Spring Modulith 모듈(CLOSED, id `ops`). 관리자 조회·정정·감사·오류 로그·런타임 설정. "api"는 `RuntimeConfigService` 하나(시그니처 타입 propagate), "events"는 `AdminActionPerformedEvent`와 `AuditAction`, 나머지 internal.

- 오류 로그(`app_error_logs`) 저장 입구는 `AppErrorRaisedListener`(트랜잭션 밖 발행이라 동기 `@EventListener`) 하나다. `AppErrorLogCleanupScheduler`가 매일 보존 기한이 지난 행을 지운다. 메시지·스택·메타의 로그인 토큰·봇 토큰은 저장 전에 `TokenRedactor`가 가린다.
- ops 밖 관리자 행위는 `AdminActionPerformedEvent`로 받아 `AdminActionAuditListener`(동기)가 `audit_logs`에 남긴다. 액션은 enum `AuditAction`(이름이 저장되니 개명·삭제 금지).
- ops는 trading-core 서비스·포트를 직접 주입한다. 응답·요청 record(`AccountSummaryResponse`·`OrderResponse`·`StrategyResponse`·`TradeCorrection*`·`Privacy*` 등)는 `ops/domain/model`이 소유하고 `from()`/`toCommand()`로 도메인과 변환한다. `AccountSummaryResponse`는 평문 비밀(appKey/secretKey 등)을 빼려고 5필드로 좁힌 응답이다.
- 엔진 경로: `AdminAccountController`·`AdminTradeController`·`AdminPrivacyTradeController`·`AdminSettingsController`·`AdminStockSplitController`는 `@EngineEndpoint`+Caddy `@trading`이라 worker가 서빙하고(클래스 단위, GET 포함) web으로 오면 503 `WRONG_ROLE`이다. 대시보드·사용자·관측 화면의 `AdminQueryService`는 web이 trading-core 포트로 엔진 데이터를 읽기만 한다(목록은 `fable-review/questions.md`).
- 관리자 계좌 목록 `GET /api/admin/accounts`는 `AdminAccountLedgerService`가 계좌·전략별 원장을 함께 싣는다. trading `AccountLedgerTotalsService.ledgersOf`로 읽고, 합계 기준은 사용자 계좌 상세 "전략 합산"과 같다(종료 전략 제외, 시세 실패면 평가금 null). 사용자별 계좌(`/api/admin/users/{userId}/accounts`)는 `ledger=null`이다.
- 주식분할 `/api/admin/stock-splits/**`의 쓰기는 `AdminStockSplitService`가 `StockSplitService`와 감사 기록을 한 트랜잭션으로 묶는다. `apply` 앞에서 사이클·포지션을 읽지 않는다(잠근 뒤에도 옛 값으로 판정한다). 전략별 조회는 증권사 HTTP가 있어 트랜잭션을 걸지 않는다. 반영 요청은 조회한 `before`·`closedTradeDates`를 되돌려 받아 다르면 400이다. 절차 → `docker-infra.md` "주식 분할·병합 런북".
- 가입 승인·거절은 `AdminUserController`(`PATCH /api/admin/users/{id}/status`) → `AdminService.approveUser/rejectUser`만이다.
- `AdminService`는 본인 강등·본인 삭제만 막고 user에 위임하며, 실제로 바뀐 경우만 감사 로그를 남긴다. 마지막 ACTIVE ADMIN 보호·역할 변경 대상(ACTIVE만)·거절 대상(PENDING만)은 `UserService`가 검사한다.
- 개장·마감 수동 트리거(`/api/admin/scheduler/{open,close}`, 접수 202·거절 200과 사유 → `workflow-batch.md`)는 `app.AdminSchedulerController`(`@ConditionalOnWorkerRole`)가 `TradingBatchScheduler`를 직접 호출한다 — web에는 빈이 없어 404다(`@EngineEndpoint`는 503).
- 감사·앱오류·런타임 설정 엔티티는 `@Table(schema="public")`를 유지한다.

### 런타임 설정 API 규칙
- record `RuntimeSettings` 한 벌이 도메인 값·응답·`admin_runtime_settings` jsonb(키 `runtime-settings`)를 겸한다. PUT 요청만 `AdminSettingsRequest`다(`decisions.md`).
- 공개 런타임 설정은 메타 번들 `GET /api/meta`가 `RuntimeConfigService`로 싣는다(`no-store`).
- `GET|PUT /api/admin/settings`는 ADMIN 전용, 응답은 `no-store`. 조회 실패는 그대로 오류다. PUT은 전체를 검증한 뒤 한 번에 교체한다(부분 갱신 없음).
- PUT은 모든 증권사·전략 키가 필요하다. 칸별 거절은 경로(`strategies[VR].fields.bandWidth` 등)를 담은 400 `fieldErrors`(`SettingsRejectedException`, `OpsProblemDetails`)로 모아 준다. MERITZ·DCA는 기본 비활성.
- 증권사·전략 생성 정책은 trading-core가 포트(구현 `RuntimeSettingsService`)로 읽어 집행한다 → `modules/tradingcore/trading.md` "런타임 매매 정책 적용".
- 응답은 `NON_NULL` 직렬화 — 전략 유형에 없는 field(예: PRIVACY의 `divisionCount`)는 생략한다.
- `approvalRequired`가 `true → false`로 바뀌면 그 시점의 모든 PENDING 사용자를 `UserService.approve()`로 활성화한다. 갱신과 감사 로그(전략 생성 옵션·벤치마크는 이전·이후 값 포함)는 한 트랜잭션이다.

### ADMIN 권한
- ADMIN seed는 `ADMIN_KAKAO_IDS`이고 로그인 때 승격한다(이미 ADMIN이면 그대로). `/api/admin/**`는 `hasRole("ADMIN")`이며(`status`가 `ACTIVE`가 아닌 ADMIN AT엔 `JwtAuthFilter`가 권한을 주지 않는다) 관리자 액션은 `audit_logs`에 영구 기록한다.
