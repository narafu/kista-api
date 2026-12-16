## com.kista.api.ops (`:api`)

Spring Modulith 모듈(CLOSED, id `ops`) — 옛 `api.admin`. 관리자 조회·정정·감사·오류 로그·런타임 설정·텔레그램 봇. 리스너 2개는 R5까지 `api.admin`에 남는다. "domain"·"port" NamedInterface, service·adapter internal.

- 오류 로그(`app_error_logs`) 저장 입구는 `api.admin`의 `AppErrorRaisedListener`(동기 `@EventListener`: 발행 지점이 트랜잭션 밖이라 AFTER_COMMIT은 이벤트를 버린다) 하나다 — trading-core 발행분도 같은 애플리케이션이라 직접 받는다(옛 `stream:app.error`는 삭제).
- ops는 trading-core 서비스·포트를 직접 주입한다(내부 HTTP·`*HttpAdapter` 없음). 응답·요청 record(`AccountSummaryResponse`·`OrderResponse`·`StrategyResponse`·`TradeCorrection*`·`Privacy*` 등)는 `ops/domain/model`이 소유하고 `from()`/`toCommand()`로 도메인과 변환한다. `AccountSummaryResponse`는 id/userId/accountNo/broker/createdAt 5필드로 의도적으로 좁힌 응답이다(appKey/secretKey 등 평문 비밀 제외). trading-core 예외는 그대로 올라와 각 모듈 `*ProblemDetails`가 매핑한다(옛 `Admin*` 표지 예외 삭제).
- 엔진 경로: `AdminAccountController`·`AdminTradeController`·`AdminPrivacyTradeController`·`AdminSettingsController`는 `@EngineEndpoint`+Caddy `@trading`이라 worker가 서빙하고 web으로 오면 503 `WRONG_ROLE`이다. `GET /api/admin/settings`도 클래스 단위라 worker 경로다(배포 창에 web 직행 요청은 503). 대시보드·사용자·관측 화면의 `AdminQueryService`는 web이 trading-core 포트로 엔진 데이터를 읽기만 한다(05 9절 읽기 전용 기본값, 목록은 `fable-review/questions.md`).
- 관리자 계좌 목록 `GET /api/admin/accounts`는 `AdminAccountLedgerService`가 페이지 계좌의 전략과 원장(계좌 예수금·평가금 합, 전략별 보유수량·평단가·예수금·평가금)을 함께 싣는다. 원장은 trading `AccountLedgerTotalsService.ledgersOf`(NamedInterface `api`)로 읽어 계좌 수와 무관하게 전략 1번·최신 사이클/원장 2번·시세 1번만 부른다. 합계는 사용자 계좌 상세 "전략 합산"과 같은 기준(종료 전략 제외, 시세 실패면 평가금 null)이다. 사용자별 계좌(`/api/admin/users/{userId}/accounts`, 거래 필터 드롭다운용)는 원장을 싣지 않는다(`ledger=null`).
- `AdminService.changeRole`은 자기 강등과 마지막 ADMIN 강등을 막고(`UserPort.countByRole`) `UserService.changeRole`에 위임하며 감사 로그만 남긴다. 저장·AT 무효화(`BlacklistPort`)는 user가 캡슐화한다.
- 개장·마감 수동 트리거(`/api/admin/scheduler/{open,close}`, 202)는 `app.AdminSchedulerController`(`/kbland-*`와 같은 컨트롤러, `@ConditionalOnWorkerRole`)가 `TradingOpenScheduler`·`TradingCloseScheduler`를 직접 호출한다 — web에는 빈이 없다(503 `WRONG_ROLE`).
- 감사·앱오류·런타임 설정 엔티티는 플랫폼 공통 테이블이라 `@Table(schema="public")`를 유지한다.

### 런타임 설정 API 규칙
- 공개 런타임 설정은 메타 번들 `GET /api/meta`가 `RuntimeConfigService`로 싣는다(`no-store`, 정책은 `TradingPolicyService`를 직접 읽는다 — 옛 defaults 강등은 HTTP 장애용이라 단계 X에서 삭제). 옛 `GET /api/runtime-config`는 ui 전환 뒤 삭제했다.
- `GET|PUT /api/admin/settings`는 ADMIN 전용, 응답 모두 `no-store`. 조회는 엄격하다(실패가 그대로 오류로 드러난다). PUT은 전체 설정을 검증한 뒤 한 번에 교체하며 부분 갱신 API가 아니다.
- 갱신 순서는 `TradingPolicyService` 교체 → root 저장 → 감사 로그다(같은 프로세스 직접 호출이지만 DB 트랜잭션으로 묶지 않는다). 후자가 실패하면 정책만 바뀌지만 PUT이 멱등이라 재시도하면 수렴한다.
- PUT의 brokers는 부분 맵을 허용한다(생략한 증권사 키는 현재 값 유지 — 신규 증권사를 모르는 구 관리자 화면 호환). MERITZ·DCA는 기본 비활성.
- 증권사 활성화·전략 생성 정책의 **적용 규칙**은 정책 소유자인 trading-core가 집행한다 → `modules/tradingcore/trading.md` "런타임 매매 정책 적용". ops는 `TradingPolicyService`로 조회·교체만 한다.
- 응답은 `NON_NULL` 직렬화 — 전략 유형에 적용되지 않는 field(예: PRIVACY의 `divisionCount`)는 null이 아니라 생략한다.
- `approvalRequired`가 `true → false`로 바뀌면 그 시점의 모든 PENDING 사용자를 `UserService.approve()`로 활성화한다. 갱신은 `RUNTIME_SETTINGS_UPDATE` 감사 로그를 남긴다.

### ADMIN 권한
- ADMIN seed는 `ADMIN_KAKAO_IDS`이고 로그인 시 idempotent하게 promote한다. `/api/admin/**`는 `hasRole("ADMIN")`이며 관리자 액션은 `audit_logs`에 영구 기록한다.

### 텔레그램 봇 명령 채널 (`adapter.in.telegram`)
- 알림 발송이 아니라 인바운드 관리자 명령(`/status`·`/history`·`/help`, 신규가입 인라인 버튼 `approve:{userId}`/`reject:{userId}`)이라 notify가 아니라 ops가 소유한다. 전송 쪽 규칙(`TelegramHttpClient`)은 `notify.md`.
- `POST /telegram/webhook`은 permitAll, 경로 불변. 관리자 채팅방(`telegram.chat-id`) 외 chatId는 무시한다.
- 승인·거절은 `approveUserByTelegram/rejectUserByTelegram`이 감사 로그를 쓴다(chatId에 연결된 ADMIN이 없으면 `admin_id=null` + payload `actor=TELEGRAM_BOT`). 이미 ACTIVE면 `User.AlreadyActiveException`을 잡아 안내 답장한다(중복 클릭에도 webhook 200).
