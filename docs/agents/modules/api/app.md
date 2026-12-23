## com.kista.api.app

Spring Modulith 앱셸 모듈(옛 `api.web`, 모듈 id `app`), `Type.CLOSED`, NamedInterface 0개. 아무 모듈도 web을 참조하지 않는 sink다 (가드: `HexagonalArchitectureTest.web_must_stay_pure_inbound_sink` — `web → ..application.service../..adapter.out..` 금지). **신규 파일이 단일 모듈만 소비하거나 모듈 의존이 없으면 app에 두지 말고 소유 모듈로 보낸다** — 여기엔 진짜 다중 모듈 fan-out과 순환 회피용 구현체만 둔다.

- `RootSecurityPolicy`(`SecurityRoutePolicy`): root 고유 라우트 규칙. `SecurityConfig`가 공통 규칙(internal/admin) 뒤에 적용하므로 이 정책이 admin/internal을 permitAll로 열 수 없다. 공개 읽기 3경로(`POST /api/client-errors`·`GET /api/market/**`·`/api/meta`)와 `POST /api/auth/logout`은 같은 매처 상수를 permitAll과 `anonymousFallbackMatchers()`(무효 토큰 익명 통과)가 공유한다. `/api/auth`는 로그인·갱신·로그아웃 POST만 공개로 적고, 로그인·갱신은 공유에서 뺀다(무효 토큰은 401 TOKEN_* body).
- `UserEventResubmitScheduler`는 앱셸이 아니라 `tradingcore.trading.adapter.in.schedule`에 있다(worker role, EPR 재발행 소유자 kista-worker에서만 돈다).
- `ApiExceptionReporter`가 애플리케이션 유일의 `ExceptionReporter`다(옛 trading-core `TradingExceptionReporter`는 합병으로 삭제).
- `MetaController`(`GET /api/meta`): enum 메타 단일 번들(fan-out). 외부 호출 금지. enum 라벨은 등록부 `MetaEnumRegistry`(새 enum은 한 줄 추가, 가드 `MetaEnumCoverageTest`), 런타임 값(`enabled`·`fields`·`approvalRequired`·`benchmarkEtf`·VR `vrRampDefaults`=`VrRampInput.defaultsFor`)은 `RuntimeConfigService`(ops `NamedInterface("api")`, 앱셸 의존 금지의 유일 예외)가 주고 실패하면 기본 정책으로 강등한다. 런타임 값이 섞여 `no-store`.
- `AdminSchedulerController`(`/kbland-*`·`/market-index-prices`·`/open`·`/close`)는 worker role 전용이라 kista-web엔 빈이 없다(핸들러가 없어 404, `@EngineEndpoint`의 503 `WRONG_ROLE`과 다르다). 트리거마다 ops `AdminActionPerformedEvent`("events")를 내 `SCHEDULER_TRIGGER` 감사 로그를 남긴다(접수 기록, `/open`·`/close` 거절은 `reasonCode` 포함).

### 예외 응답 자동 처리 (공용 advice)
- Controller에서 catch/rethrow 하지 않는다. advice는 프로세스당 `platform.web.ProblemDetailExceptionHandler` 하나이고(`ProblemDetailAutoConfiguration` 등록, `@WebMvcTest`에도 올라온다) 다른 `@RestControllerAdvice`를 만들지 않는다(catch-all이 둘이면 먼저 평가된 쪽이 모두 잡는다).
- **예외 매핑 SSOT**: 예외를 소유한 모듈의 `adapter/in/web/<Module>ProblemDetails`(`ProblemDetailMappingContributor`)가 `mappings()` 표(`Mapping(status, title, code, fixedDetail)`)로 기여한다. 표로 못 나타내는 응답(헤더·동적 title·오류 보고: `User.CooldownException` 429+`Retry-After`, `BrokerApiException` 503)만 `responders()`로 기여한다. 같은 예외를 두 곳이 기여하면 기동 실패. 현재 응답은 `ExceptionResponseTableTest`가 고정한다.
- 미매핑 500은 프로세스별 `ExceptionReporter` 빈이 `AppErrorRaisedEvent`로 보고한다. 슬라이스 테스트엔 이 빈이 없어 건너뛴다(단언하려면 `@Import`).
- 범용 예외 선택: 부재=`NoSuchElementException`(404, 고정 문구라 메시지에 진단용 id 허용), 상태=`IllegalStateException`, 입력=`IllegalArgumentException`(둘 다 400, 메시지 원문이 detail). IAE/ISE 리터럴은 "~니다."로 끝나야 한다 (가드: `ExceptionMessageFormatTest` — 기존 위반은 `exception-message-allowlist.txt`에 동결, 고치면 지운다).
- **ProblemDetail 계약**: `detail`은 사용자에게 그대로 보일 한국어 문구다. 내부 정보(URL·응답 바디·계좌번호·enum 원문·영어 프레임워크 메시지)는 싣지 말고 로그로 — 영어 프레임워크 예외는 `Mapping.fixedDetail`로 고정 문구를 쓴다. 필드 거절(Bean Validation·`FieldRejectedException`)은 `fieldProblem`: `detail` 요약 고정, 필드 문장은 `fieldErrors[{field, detail}]`(Spring 경로)에만.
- **기계 판독 `code`**: UI가 분기해야 하는 예외만 `ErrorCode`(`com.kista.shared.platform.web`)를 `Mapping`에 지정한다. 상수 이름 변경·삭제 금지(kista-ui 계약). 추가 절차: ① `ErrorCode` 상수 ② 소유 모듈 `*ProblemDetails`의 `Mapping` ③ 같은 예외 클래스가 여러 의미면 서브클래스 분리(`resolve()`가 계층 하위부터 탐색 — 예: `BrokerPermissionDeniedException`) ④ openapi 자동 반영(`ErrorCodeOpenApiCustomizer`, `shared.platform.web`) → kista-ui `gen:types`.
