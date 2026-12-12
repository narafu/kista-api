## 아키텍처

### Gradle 구조
Gradle 프로젝트 하나(루트 `:api`, bootJar 하나). 모든 소스가 `src/{main,test}` 아래 세 루트 패키지로 나뉜다 — `com.kista.api`(그 외), `com.kista.tradingcore`(매매 실행 — trading/matching/broker/account/privacy/calendar 등), `com.kista.shared`(kernel/contract/platform — outbound-zero 공용 어휘·wire 계약·인프라 leaf).
- 앱 클래스는 `ApiApplication` 하나다(한 애플리케이션 컨텍스트, `kista.role`로 kista-web·kista-worker). web·엔진 모듈 패키지를 목록으로 스캔하고 shared 빈은 `PlatformAutoConfiguration`이 올린다. tradingcore → api 컴파일 의존은 금지다. 모듈 간 wire 타입은 `com.kista.shared.contract`가 선언한다
- 묶음 방향은 `RootPackageBoundaryTest`가 강제한다(엔진 → web 금지, shared → web·엔진 금지, 모듈 밖 main 클래스는 `ApiApplication`만). 묶음은 모듈 목록 `EngineModules`·`ModuleGroups`(test)로 적는다 — 새 모듈은 여기와 `ApiApplication` 스캔 목록에 넣는다(05 R7). 모듈 경계는 Modulith·ArchUnit만 본다. 컨텍스트 로드는 `ApplicationContextLoadTest`
Hexagonal Architecture(Port & Adapter) + Spring Modulith 애그리게이트 모듈. 레이어 방향은 `HexagonalArchitectureTest`, 모듈 경계는 `ModulithArchitectureTest`(`ApplicationModules.of(ApiApplication.class).verify()`)가 빌드에서 강제한다.

### DB 스키마 5분리
소유 서비스별 5개 — root: `public`·`finance`·`kista_ref`, trading-core: `trading`·`trading_ref`. 신규 테이블은 소유 서비스 기준으로 Entity에 `@Table(schema=...)`를 명시한다(public도 — search_path 첫 스키마가 root는 `finance`, trading은 `trading`이라 생략하면 validate 실패). 다른 서비스 소유 스키마 테이블은 FK 포함 참조 금지. 소유 표·search_path → `flyway.md`.

### 모듈 한눈에 보기
모듈 상세는 각 모듈 디렉토리의 `CLAUDE.md`가 자동 로드한다. 여러 모듈을 함께 다룰 때는 `docs/agents/modules/<루트>/<ID>.md`를 직접 Read.

```
# 한 애플리케이션(ApiApplication) — api 7 + trading-core 8 + shared 3 = 18     NamedInterface
api.finance     가계부                                  api/events
api.notify      Telegram/FCM 아웃바운드 게이트웨이       api
api.market      공포탐욕지수                             events
api.benchmark   주택/ETF 벤치마크 비교                   api/events
api.ops         관리자 조회·정정·런타임 설정·감사     api
api.user        가입·승인·프로필·JWT 인증                api/events
api.app         크로스모듈 fan-out 앱셸                  (없음)
shared.kernel   공유 enum·이벤트(OPEN)
shared.contract 프로세스 경계 wire record(OPEN)
shared.platform 공용 인프라 leaf(OPEN)

# trading-core 패키지(com.kista.tradingcore, 같은 애플리케이션) — trading-core 8   (모듈 ID)
matching        주문생성 커널(순수 계산)                 kernel
broker          증권사 연동(메리츠·토스·Mock 등)   api
trading         주문·사이클 실행·전략 설정               api/events
stats           통계·백테스트·포트폴리오 조회            api
notify          매매 알림 리스너·게이트웨이              (없음) — ID trading-notify
calendar        미국 시장 휴장일·세션·거래일 계산        api
privacy         FIDA 기준 매매표 SSOT                    api/events
account         계좌 자격증명·브로커 연결                api/events
```
shared 외 모듈은 전부 CLOSED. 모듈 문서 경로는 `modules/api/<ID>.md`·`modules/shared/<ID>.md`·`modules/tradingcore/<ID>.md`.

### Spring Modulith 모듈 구성
모듈 모델은 하나다(`ApplicationModules.of(ApiApplication.class)`, `@Modulithic(additionalPackages = {"com.kista.shared", "com.kista.tradingcore"})`). 감지 전략은 `explicitly-annotated`라 **새 모듈은 `package-info`의 `@ApplicationModule(id = ...)`를 반드시 지정**하고 ID는 전체에서 고유해야 한다(trading-core 알림은 `trading-notify`). 문서에서는 패키지 기준 `api.notify`/`tradingcore.notify`처럼 쓴다.

모듈 간 참조는 상대 모듈의 NamedInterface `api`(타입 단위, 시그니처 타입은 propagate)·`events`(`application.event`)만 거친다(예외: matching `kernel`, decisions.md R6). CLOSED 모듈은 `allowedDependencies`에 의존 대상을 모두 적는다(가드 `ModulithArchitectureTest`). 한 컨텍스트라 EPR 이벤트가 모듈 사이로 그대로 전달된다(`public.event_publication`). `trade.event` Pub/Sub만 web·worker 사이 Redis 전달로 남는다. root→trading-core는 직접 호출(내부 HTTP 없음), 반대 방향은 trading-core 포트+root 구현(포트 역전). worker 전용 root 컨트롤러는 `@EngineEndpoint`+Caddy `@trading`.

### 웹 계층 공통
- 컨트롤러는 `@AuthenticationPrincipal UUID userId`로 주입한다. `SecurityContextHolder` 수동 호출 금지
- 소유권 검증 패턴 → `modules/tradingcore/trading.md` "소유권 검증", JPA Auditing → `modules/shared/platform.md` "JPA Auditing"
- 텔레그램은 사용자 봇만 쓰고 계좌별 설정이 없다. 발송 규칙 → `modules/tradingcore/notify.md`
