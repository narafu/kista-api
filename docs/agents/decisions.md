# 결정 기록 — 유지·기각·트리거 보류

구조 변경·리팩토링을 제안하기 전에 대상 클래스·주제어로 이 파일을 grep한다. 여기 있는 항목은 다시 제안하지 않는다. 재검토 조건이 적힌 항목은 그 조건이 성립했을 때만 다시 본다.

- 자동 로드하지 않는다. 규칙(지금 지켜야 하는 것)은 `constraints.md`와 모듈 문서가 갖고, 여기는 "하지 않기로 한 것과 그 이유"만 둔다.
- 2026-11-14 작성. 출처: 옛 코드 품질 원장의 유지 목록, 옛 own-type 허용 원장, memory `project_*` 5개, Fable 전면 검토(`docs/superpowers/fable-review/`)의 재심 표와 사용자 결정. 재심에서 "뒤집는다"·"소멸"로 판정된 결정은 넣지 않았다. 그 결정은 해당 지침서가 실행한다.
- 지침서(`docs/superpowers/fable-review/guides/NN`)가 실행되어 항목의 대상이 사라지면 그 커밋에서 항목도 지운다.
- 형식: `### 결정 한 줄` 다음 줄에 `이유 … 재검토 조건 … (날짜, 근거)`.

## 1. 구조·모듈

### 엔진(매매 실행)은 단일 프로세스로 둔다
이유: 배치 재개가 잔여 락을 인수하고, `AccountBudgetLock`은 JVM 락이다. 겹침 기동은 이중 실행이다. 재검토 조건: 없음. 05 통합 뒤에도 worker 단일 인스턴스로 승계한다. (2026-11, fable 05 11절)

### DB 스키마 5분리 유지, 물리 DB 분리는 하지 않는다
이유: 소유 서비스 경계는 스키마로 충분하다. 물리 분리(옛 4b-2 보류)는 사용자 결정 D2로 폐기했다. 재검토 조건: 없음. (2026-11-12, fable 05 D2)

### trading 스키마도 expand/contract를 지킨다
이유: 통합 뒤 롤링 배포 중 옛 코드가 새 스키마를 읽는다. `check-migrations.sh`가 강제한다(이미 적용된 파일은 `TRADING_CHECK_AFTER`로 제외). 재검토 조건: 없음. (2026-11-12, fable 05 D3)

### 삭제된 전략의 주문은 계좌 범위 조회에 남긴다
일별 체결·사용자 주문 목록·예산 합계·매도 예약 합계(`OrderJpaRepository`)는 `strategy.deleted_at`으로 거르지 않는다. 이유: 체결은 실거래라 증권사 내역과 맞아야 하고, 접수 주문은 증권사에 살아 있어 빼면 과매수·과매도 쪽으로 틀린다. 고정: `DeletedStrategyVisibilityDbTest` pin_*. UI는 날짜·통화별 집계만 그려 구분 표시가 필요 없다(kista-ui 확인). 재검토 조건: UI가 daily-trades 항목을 행으로 그리게 되면 `ItemDto`에 `strategyId`·nullable `strategyName`(삭제 시 null) 추가. (2026-12-06, fable 11 N12)

### Spring Modulith `explicitly-annotated`와 고정 모듈 ID 유지
이유: 모듈 ID가 문서·아키텍처 맵·가드에 박혀 있다. 재검토 조건: 없음. 05 통합 뒤 모델은 1개다. (2026-11, fable 05 11절)

### NamedInterface 공개 범위(R6): CLOSED 모듈은 `api`·`events`만, matching만 `kernel` 통째
CLOSED 모듈의 NamedInterface는 타입 단위 `api`(바깥이 쓰는 타입에만 달고 시그니처·필드 타입은 propagate로 함께 공개)와 패키지 단위 `events`(`application.event`)만 쓴다. 패키지 통째 공개(`domain`·`port`·`schedule`·`application`·`marketdata`)는 없앴고, 모든 CLOSED 모듈이 `allowedDependencies`를 선언한다(가드: `ModulithArchitectureTest`).
- 바깥이 주입하는 `*Port`는 호출 쪽을 서비스로 바꾸지 않고 포트 타입에 `api`를 달았다. 포트를 걷어내고 호출 쪽을 서비스로 돌리는 일은 01 단계 C(02 N7 뒤)가 한다. 그때까지 `PENDING_REMOVAL_CEILING`은 그대로다.
- matching은 순수 계산 커널이라 `domain.model`·`domain.strategy`를 `kernel` 이름으로 통째 공개한다. trading·stats·market·privacy가 35개 타입을 쓰고 전부가 계산 입력·출력이라 하나씩 고를 이득이 없다(05 6절 정지 조건).

이유: 공개 범위를 이름 두 개로 좁혀야 새 참조가 생길 때마다 공개 결정을 타입 단위로 하게 된다. 재검토 조건: 01 단계 C 착수 때 포트 `api`를 서비스로 바꿀지 다시 본다. (2026-12-12, fable 05 R6)

### 브로커 기능은 broker 밖에 `*Port`로만 노출하고 `adapter/out`은 비공개
이유: 브로커 포트에는 실제 다형성이 있다(메리츠·토스·Mock). 재검토 조건: 없음. (2026-11, fable 01·04)

### `MarketCalendarPort` 유지(단일 구현)
이유: 모듈 밖에 adapter/out 구현을 노출하지 않기 위해 유지한다. 구현 `MarketCalendarStore`는 `calendar.adapter.out.persistence`에 있고 trading·broker·matching·stats·market이 캘린더를 읽는다. 포트를 지우면 이 모듈들이 adapter를 직접 참조한다(01 단계 C 4번). 가드 제외: `HexagonalArchitectureTest.KEPT_SINGLE_IMPL_PORTS`. 재검토 조건: 바깥이 주입할 calendar 읽기 서비스(application)가 생기면 다시 본다. (2026-12-17, fable 02 N7 T2 리뷰)

### 브로커 capability 포트는 유지한다
이유: 증권사마다 지원 기능이 다르다. 포트를 묶는 인터페이스와 순수 위임 facade만 04 단계 E가 record 묶음으로 바꾼다. 재검토 조건: 없음. (2026-07 유지 확정, 2026-11 fable 04 5절)

### `CycleOrderStrategy` 이중 계층(순수 계산기 + 어댑터) 유지
이유: 계산기는 공식 SSOT(`trading-formulas.md`)다. 어댑터는 입력 변환·cap·예산 축소를 맡는다. 합치면 공식 파일에 운영 관심사가 섞인다. DCA만 계산기가 어댑터 안에 있는 것도 그대로 둔다. 재검토 조건: 없음. (2026-07 유지 확정, 2026-11 fable 03 재심 유지)

### 매매 helper(계획기·실행기·캡퍼·리포터) 세분화 유지
이유: 배치·미리보기·DCA 수집 3갈래가 공유한다. 재검토 조건: 06 단계 모델 적용 뒤 호출처가 1곳이 된 헬퍼는 인라인한다(06 T7). (2026-07 유지 확정, 2026-11 fable 06 재심 유지)

### admin 서비스 분리 구조 유지
이유: R3에서 admin을 ops로 옮겼다. 관리자 엔드포인트·View는 데이터 소유 모듈로 옮기지 않는다(05 R③, 02 T4). 막는 이유가 user↔ops 순환(감사 로그·`ApprovalPolicyPort`)이라 R7로 풀리지 않는다(05 17절). 재검토 조건: 감사 로그 자리·승인 포트 방향 설계. (2026-07 유지, 2026-12-05 재판정, 2026-12-29 재판정)

### Redis Pub/Sub 구독자의 `@PostConstruct` 등록 유지
이유: Pub/Sub은 백로그가 없어 기동 중 메시지는 어떤 방식이든 유실된다. 컨테이너 시작 전 리스너 등록은 무해하다. 대상: `RedisTradeEventSubscriber`. 재검토 조건: 없음. (2026-10-31, 2026-11 fable 05 재심 유지)

### 벤치마크 비교 캐시는 TTL로만 수렴(무효화하지 않는다)
이유: 비교 결과는 체결뿐 아니라 투자금 추가·인출, 시드 수정, VR 재설정, 수동 체결 보정, 전략 삭제로도 바뀌는데, 이 이벤트들은 worker 프로세스 안에서만 발행된다. 체결(`trade.event`)만 골라 지우던 구독자는 나머지 변경을 놓쳐 정확하지 않았고, 모두 web까지 전달하려면 Pub/Sub 채널이 하나 더 필요하다. 통계 비교 화면이라 10분 지연은 허용한다. 재검토 조건: 사용자가 반영 지연을 문제 삼거나 자본 변경 이벤트가 web까지 전달되는 경로가 생길 때. (2026-12-20, 벤치마크 메뉴 검토 L11)

### 관리자 ETF 벤치마크 허용 목록은 화면 노출 목록이고 API가 강제하지 않는다
이유: 허용 목록은 ops 런타임 설정(`BenchmarkSettings`)이고 ops가 이미 benchmark를 의존한다. benchmark가 비교 요청마다 그 설정을 확인하면 benchmark→ops 의존이 생겨 순환이 된다. 목록 밖 심볼(`EtfBenchmarkSymbol` 안의 값)로 직접 호출해도 시세 조회일 뿐이라 막을 이유가 약하다. 재검토 조건: 허용 목록이 비용·라이선스 제한이 되어 실제로 막아야 할 때(그때는 설정을 kernel/platform 쪽 포트로 내린다). (2026-12-20, 벤치마크 메뉴 검토 L10)

### `UserFcmCleanupListener`는 user 모듈에 둔다
이유: notify는 순수 outbound여야 한다. 재검토 조건: 없음. (2026-10-31)

### feargreed 어댑터 중복(root ↔ trading-core) 유지
이유: trading-core는 root를 호출할 수 없다. DCA FEAR_GREED 조건은 최신 점수 1건을 fail-open으로 즉시 읽어야 한다. 재검토 조건: 05 통합(단계 M·X)으로 프로세스 경계가 없어질 때. (2026-10-31)

### 예외 핸들러 오류 보고, `FcmAdapter.addAllTokens` 통합 보류
이유: 2026-10-31 보류로 확정했다. 예외 advice 자체는 S5 P1에서 platform `ProblemDetailExceptionHandler` 하나로 합쳤고, 오류 보고는 프로세스별 `ExceptionReporter`다. 재검토 조건: 05 통합 뒤 프로세스가 하나가 될 때. (2026-10-31)

### FCM 토큰 경로는 FID 전환이 끝날 때까지 유지
이유: Firebase가 등록 토큰을 deprecated로 바꿔 FID(설치 ID)로 옮긴다. 기기마다 ui를 열어야 바뀌므로 `/api/fcm/tokens`·`fcm_device_tokens`·`addAllTokens`를 함께 둔다. FID는 `fcm_installations`에 따로 저장한다(한 테이블에 섞으면 롤백한 옛 이미지가 FID를 무효 토큰으로 보고 지운다).
- 배포 순서: api를 관찰한 뒤 ui. ui가 FID를 등록한 뒤 api를 되돌리면 옛 이미지는 FID에 보내지 않으므로 ui도 함께 되돌린다.
- ui는 옛 토큰을 알면 등록할 때마다 `replacedToken`으로 보낸다. 옛 ui가 토큰을 다시 등록해도 다음 등록에서 정리된다.
재검토 조건: `fcm_device_tokens`에 쓰는 기기가 거의 없을 때. 코드를 먼저 지우고 테이블은 다음 배포에서 지운다. (2026-12-23)

### Prometheus·Grafana 스택 유지
이유: 2026-07 검토에서 변경 불필요로 확정했다. 재검토 조건: 없음. (2026-07)

### 테스트 DB는 docker-compose 로컬 PostgreSQL, `*IT`는 `kistadb_it`
이유: Testcontainers보다 빠르고 CI와 같다. 바꿀 이유가 측정에서 나오지 않았다. 재검토 조건: 없음. (2026-11, fable 07 재심 유지)

### `@WebMvcTest`·DB 상속 테스트의 `SAME_THREAD` 제거는 기각
이유: 병렬 실행 시 mock 오염이 실제로 일어났다. 재검토 조건: 없음. (2026-07 기각, 2026-11 fable 07 재심 유지)

### 테스트 FQCN을 import로 일괄 전환하지 않는다
이유: 기능상 이득이 없다. 파일을 건드릴 때만 바꾼다. 재검토 조건: 없음. (2026-11-08 CQ-56, fable 07 재심 유지)

### 미사용 import 빌드 가드는 두지 않는다
이유: 플러그인을 새로 들여야 한다. 1,100여 파일 중 21개였고 타입 이동 잔재라 재발 근거가 없다. 재검토 조건: 이관과 무관한 재발이 감사에서 확인될 때. (2026-11-08 CQ-42)

### `build.gradle.kts`는 테스트 설정만 바뀌어도 web·worker 배포로 판정한다(`detect-deploy-scope.sh`)
이유: 이 파일에는 의존성·컴파일 옵션·bootJar 설정이 함께 있어서 경로만으로는 jar 영향 여부를 가릴 수 없다. 배포를 놓치면 옛 jar가 운영에 남지만, 불필요한 배포는 같은 코드를 한 번 더 배포할 뿐이다. 2026-12-16 테스트 `inputs.file` 한 줄 변경(trading-windows)으로 두 컨테이너가 재생성됐지만 이상은 없었다. 재검토 조건: 없음. (2026-12-16)

### 텔레그램 인바운드(웹훅·봇 명령·가입 승인 버튼)는 두지 않는다
이유: 사용자 결정. 텔레그램은 알림 발송(관리자 봇·사용자 봇)과 사용자별 봇 등록(`getMe` 검증)만 쓴다. 가입 승인·거절은 관리자 웹 화면(`PATCH /api/admin/users/{id}/status`)만 하고, 포트폴리오·거래 내역 조회는 앱 화면으로 한다. 인바운드가 없으면 공개 permitAll 경로와 웹훅 인증 비밀값도 필요 없다. 재검토 조건: 사용자가 다시 요청할 때. (2026-12-19)

### `docs/architecture-map.md`는 지우지 않는다
이유: 12월에도 계속 고쳐지고 `CLAUDE.md`가 전체 그림으로 가리킨다. 배포 구성·외부 연동은 생성물(`flows.yml` 맵, Modulith 문서)로 대체되지 않는다. 09의 삭제 계획을 철회한다(L3 절 삭제는 그대로). 재검토 조건: 없음. (2026-12-29 사용자 결정, fable 09)

### 전략 종류 훅 `afterPositionSaved`는 만들지 않는다
대상: 03 2-2의 `StrategyKind.afterPositionSaved`. 이유: VR 롤오버 판정과 INFINITE 리버스모드 기록은 `CyclePositionPersistor`가 capability 플래그로 이미 가른다. 훅으로 옮기면 트랜잭션 안의 호출 순서를 다시 검증해야 하는데 얻는 것이 없다. 재검토 조건: 포지션 저장 뒤 종류별 처리가 셋 이상으로 늘 때. (2026-12-29 사용자 결정, fable 전수 확인)

### 전략 상세 도메인 이름은 `Strategy*Detail`로 둔다
대상: 03 2-2의 `InfiniteConfig`·`VrConfig`·`VrCycleState`. 이유: 지금 이름(`StrategyInfiniteDetail`·`StrategyVrDetail`·`StrategyCycleVrDetail`)을 바꾸면 #28·#43의 상세 테이블 정리와 부딪히고 동작은 같다. 재검토 조건: 없음. (2026-12-29 사용자 결정, fable 전수 확인)

### 관리자 컨트롤러의 사용자 전체 메모리 조인은 SQL View로 바꾸지 않는다
대상: `AdminTradeController`·`AdminObservabilityController`·`AdminAccountController`의 `UserSummaries` 조인(13 2절 문제 3). 이유: 관리자 화면 전용이고 사용자 수가 적어 비용이 작다. View로 바꾸면 user↔ops 경계를 다시 건드린다("admin 서비스 분리 구조 유지"). 재검토 조건: 사용자가 수백 명을 넘을 때. (2026-12-29 사용자 결정, fable 전수 확인)

### 배치 단계 멱등 전용 IT는 두지 않는다
대상: 06 6절 3. 이유: 같은 슬롯의 원장 중복 저장은 DB 유일 제약이 막고, `LedgerUniqueConstraintIT`는 그 제약만 본다. 리포트 1회 반영은 #20(1-13)이 더하는 `TradingBatchRestartIT`가 본다. `CLOSE_PLACE` 도중 예외 뒤 재실행 자체는 IT로 확인하지 않는다. 재검토 조건: 단계 재실행 경로가 바뀔 때. (2026-12-29 사용자 결정, fable 전수 확인)

## 2. 코드 수준 — 중복·추출·형식

### MapStruct 도입 거부, 매핑은 수동
이유: 어댑터 매핑에 해시 인자(`AccountEntity`)와 부모-자식 조립(DCA)이 있다. 엔티티 메서드와 `toDomain/toEntity`가 병존하는 것도 같은 이유로 유지한다. 재검토 조건: 없음. (2026-10-31)

### `hasher.hash()`를 도메인으로 옮기지 않는다
이유: HMAC 비밀키는 인프라 소관이다. AES는 `AttributeConverter`, `*_hash` 계산은 어댑터에 둔다. 재검토 조건: 없음. (2026-10-31)

### Null 체크 전사 적용 기각
이유: 스캔 아티팩트로 판명됐다. record 필드는 nullable + 주석, 포트·전략의 skip은 `Optional`로 표현한다. 재검토 조건: 없음. (2026-07)

### `with*()` 패턴 변경 기각
이유: 2026-07 검토에서 기각했다. 재검토 조건: 없음. (2026-07)

### 긴 파라미터는 같은 타입 인접 2쌍 이상인 곳만 record로 묶는다
이유: 기준 적용 결과 7곳이었다. 이 기준보다 앞서 생긴 8~10인자 메서드(`BuyOrderPriceCapper.capIfNeeded`, `DcaExecutionRecorder.recordSkipped`·`buildPreview` 등)도 재제안하지 않는다. 재검토 조건: 없음. `CycleOrderComputer.compute()`만 예외로 03에서 `PlanRequest`로 묶었다. (2026-10-31, 2026-11-08·09 감사)

### 2곳 중복은 추출하지 않는다(목록)
이유: 추출 기준(3곳 이상 + 같은 이유로 변경)에 미달한다. 대상은 아래와 같다.
- 가격 문자열 포맷: `MeritzOrderApi`, 증권사 wire 포맷
- 라이브·백테스트 별지점 평균: `InfiniteKind`·`InfiniteBacktestKind`. 공식이므로 바꿀 때 양쪽을 함께 본다
- 평단 필수 규칙: `BootstrapPosition`·`BacktestKind`
- "사용자를 찾을 수 없습니다": `BatchContextFactory`
- `validateWithdrawalSufficiency` 호출 2곳(인자·시점이 다르다)
- 평단 가중평균 3곳(`AccountBalance`·`CapitalInjectionService`·`CapitalLedgerService`): 체결 대 투입, VR 0주 null로 의미가 다르고 공식에 닿는다
- `EquityPoint`/`BacktestPoint`(stats). `BacktestPoint`는 프론트 차트 재사용

재검토 조건: 같은 이유로 바뀌는 세 번째 사례가 생길 때. (2026-11-01~10 감사)

### `DcaCycleOrderStrategy.withLimits` 9필드 복사 유지
이유: 파일 안 헬퍼 한 곳이고 호출처도 이 파일뿐이다. 재검토 조건: 03 전략 축 재편 때. (2026-11)

### `CycleCompletedEvent`·`CycleEndedEvent`를 합치지 않는다
이유: 발행 흐름과 리스너 phase가 다르고 동시에 발행되지 않는다. 재검토 조건: 없음. (2026-11)

### 총자산 계산 5곳 유지
이유: 의미가 다르다(종가/평단 폴백, scale 유무, 평가액 기준, 종료금액 계약). `VrCycleRolloverService`의 계산은 공식이다. 재검토 조건: 없음. (2026-11)

### 수량 내림 FLOOR 대 DOWN, `InfinitePosition`의 scale 없는 divide 유지
이유: 양수 입력에서 결과가 같다. 공식 코드라 표기 통일의 이득이 비용보다 작다. 재검토 조건: 공식 변경 때 함께 본다. (2026-11)

### stats 서비스(`StatsSummaryService`·`EquityCurveService`·`CyclePerformanceService`, U4 전 `TradingStatsService`) 통화 일반화 유지, KRW 반올림 테스트 미복원
이유: 서비스에 통화별 분기가 없다. `broker().getCurrency()`와 `Currency.round()`로 일반화돼 있다. 코인 삭제(15 단계 A) 뒤에는 KRW 계좌를 만들 수 없어, 지운 KRW 반올림 테스트 5건(krwSummary_*·krwEquityCurve_pointsScale0·krwCycles_*)의 입력을 만들 수 없다. 재검토 조건: USD가 아닌 통화를 쓰는 증권사가 추가될 때 그 통화로 반올림 테스트를 다시 쓴다. (2026-11-20)

### 통계 유효 사이클은 곡선·지수가 한 규칙(`EffectiveCycleRule`)을 쓰고, 종료 뒤 처리는 계산별로 둔다
규칙: 시작일이 지난 가장 나중 사이클이 대표하고, 그 사이클 스냅샷이 아직 없으면 앞 사이클 값을 이어 쓴다(findings/25 5절 권고, 사용자 결정). 지수는 연속 교체의 바로 앞 사이클만 이어 쓰고 교체·진입 흐름을 새 사이클 값을 처음 쓰는 날로 옮기며, 공백 뒤 재시작한 사이클은 첫 스냅샷 전까지 그 전략만 뺀다. 이유: 후속 없는 종료일 구성(곡선은 종료일 포함, 지수는 종료 흐름)과 공백 기간(곡선은 앞 사이클 유지, 지수는 종료·진입 흐름)은 두 계산의 모델 차이라 일수익률이 같다. 재검토 조건: 화면에서 곡선과 지수의 종료일 값이 다르다는 문의가 생길 때. (2026-12-18, U4)

### 비율 scale 1/4/6 혼재 유지(`StatsSummaryService`·`CyclePerformanceService`)
이유: 용도가 다르다. 중간 계산은 6, 결과는 4, 기간 평균은 1이다. 재검토 조건: 없음. (2026-11)

### 브로커 응답 숫자 파서 3벌 유지
이유: 빈 값의 의미가 증권사 wire마다 다르다(ZERO, null, 예외). 재검토 조건: 없음. (2026-10-31)

### 증권사별 인증 catch·백오프·인터럽트 처리 공통화 기각
이유: 인터럽트 시 동작이 각 클라이언트의 재시도 계약(주문 중복 위험)에 묶여 있다. 재검토 조건: 없음. KIS 삭제(04 단계 A) 뒤 남은 벌수로 다시 세지 않는다. (2026-07 기각)

### RestClient 설정 빈 여러 개 유지
이유: `HttpClientTimeouts`로 이미 공용화했다. 남은 차이는 주석에 근거가 있다. 재검토 조건: 없음. (2026-11)

### web 응답 Mapper 클래스와 DTO `from()` 병존 유지
이유: `Order`→DTO 3종은 필드가 다르다. contract 매핑과 사용자 응답 DTO는 계약이 다르다. 재검토 조건: 02 영속·DTO 축소에서 다시 판정한다. (2026-11)

### `String accountNo` 원시값 유지
이유: 포트·어댑터 경계의 wire 값이다. 애그리게이트 내부는 `BrokerAccountRef`가 묶는다. 재검토 조건: 없음. (2026-11)

### `TradingErrorEvent(null, ...)` 반복 유지
이유: 생성자 한 줄이라 헬퍼를 둘 이득이 없다. `e.getMessage()`만 보내는 알림(`VrCycleRolloverService`)도 그대로 둔다. 재검토 조건: 없음. (2026-11)

### 잠금·종목·정책 단위 로그의 비표준 접두사 유지
이유: 범위 안에 쓸 수 있는 strategyId·accountId·orderId·userId가 없다. 잠금 하나가 여러 전략을 덮는다. 재검토 조건: 없음. (2026-11-08 CQ-07)

### 알림·예외 문구 속 `orderId=`, `FinanceAccountService`의 `accountId`는 접두사로 바꾸지 않는다
이유: 금융 accountId와 trading accountId를 혼동하지 않게 하기 위해서다. 재검토 조건: 없음. (cc6db1e64)

### `BrokerCallGuard` 밖 raw catch 유지(이벤트·분기·재시도가 있는 곳)
이유: `constraints.md`가 허용하는 예외(이벤트 발행·분기 처리)다. `TradingPreviewService` 등의 재시도·부분 실패 맵·다음 틱 재시도 분기도 여기에 해당한다. 재검토 조건: 없음. (2026-11)

### `CancelledOrderFillRecorder` 바깥 try/catch 유지
이유: 도달 불가가 아니다(`ifPresent` 람다 안의 `OrderFill` 생성 예외). 지우면 한 그룹의 실패가 다른 그룹까지 멈춘다. 재검토 조건: 없음. (2026-11-08 CQ-56)

### `findPlannedOrPlaced*` 포트 이름 유지(SUBMITTING 포함)
이유: 전반 개명의 이득이 비용보다 작다. 주석으로 의미를 정정했다. 재검토 조건: 02에서 Store가 구체 클래스가 될 때. (2026-11-08 CQ-56)

### not-found ISE를 `NoSuchElementException`으로 일괄 교체하지 않는다
이유: ISE는 400, NSEE는 404라 상태코드가 바뀐다. 타입은 두고 메시지만 한국어 고정 문구로 둔다. 재검토 조건: 10 T7 오류 문구 정리 때 응답 표와 함께 본다. (2026-11-08)

### `StrategyService.adminStatusChangeOwner`의 ARCHIVED 이중 검사 유지
이유: 선검사를 지우면 ARCHIVED→ARCHIVED 요청이 400에서 200 no-op으로 바뀐다. `case ARCHIVED`는 default 없는 switch의 컴파일 가드다. 재검토 조건: 없음. (2026-11-08, 단계 X로 내부 컨트롤러에서 이 서비스 메서드로 이동)

### 수정 요청에 `@Valid`를 붙이지 않는 곳 유지
대상: `TradingCycleController` update, `AccountController` 이름 변경. 이유: `@NotNull type`, `@Pattern` 계좌번호는 등록 전용 제약이다. 별명은 서비스가 검증한다. 재검토 조건: 없음. (2026-11)

### DTO compact constructor의 IAE 유지(`DcaConfigRequest`·`DcaRuleRequest`)
이유: `[field: message]` 대신 사용자 문구로 400을 낸다. 재검토 조건: 없음. (2026-11)

### persistence SUM null→0 유지
이유: SUM은 매퍼가 아니라 집계 쿼리 결과 처리다. 재검토 조건: 없음. (2026-11, `UserNotifyProfilePersistenceAdapter`의 `occurredAt` 폴백은 단계 X에서 복제본과 함께 삭제)

### 조회 경로 `.orElse(DEFAULT_DIVISION_COUNT)` 폴백, 시드 미리보기 `divisionCount` `defaultValue="20"` 유지
이유: 폴백은 null 기본값이 아니라 버전 상세 행 누락에 대한 방어다. 예외로 바꾸면 매매가 멈춘다. 미리보기 기본값은 등록 resolver로 흐르지 않는 미리보기 전용 쿼리 파라미터다. 재검토 조건: 없음. (2026-11-07 CQ-12)

### 엔티티 저장 패턴 두 갈래(`findOrCreate` 대 `new` + `setId`) 유지
이유: 지금 호출처가 모두 id=null 신규 저장이라 merge 덮어쓰기가 없다. 재검토 조건: `StrategyCycle` 등에 update 경로가 생길 때. (2026-11-08)

### 주식 전용 `*Usd` 필드명 유지
대상: 미리보기, `MarginPort.getUsdBuyableAmount`, `TradeLegSummary.amountUsd`, `TradingReport.totalBoughtUsd/totalSoldUsd` 등. 이유: wire 키라 개명하면 UI 파일 다수가 바뀐다. 이벤트 필드는 EPR 직렬화 대상이라 개명하려면 `@JsonAlias`가 필요하다. 재검토 조건: 없음. (2026-11-10, fable 10 재심 유지.)

### 소유권 검증 중복 제거 기각, 응답 코드 400/404/403 구분 유지
이유: 소유권 검증은 이미 중앙화돼 있다. 내부 토큰 경로는 userId가 바디로 들어오므로 입력 오류 400이 맞다. 재검토 조건: 없음. (2026-07 기각, 2026-11 fable 10 재심 유지)

### 내부 API 소유권 미검증 결정은 소멸했다
단계 X(2026-11-29)가 내부 API를 지워 root가 trading-core 서비스를 직접 호출한다. 관리자 경로는 `/api/admin/**` ADMIN 권한이 소유권을 대신한다. stats 요약·곡선·사이클 성과 서비스는 userId 범위 조회라 남의 accountId는 빈 결과다. 남은 `/api/internal/fida-orders`는 FIDA 외부 호출이라 사용자 소유권이 없다.

### `TradingPreviewService`의 `TradingAccount.from(account).brokerRef().broker()` 우회 유지
이유: trading application.service는 `Account` 애그리게이트를 직접 쓸 수 없다(가드 `trading_batch_path_must_not_carry_account_aggregate`). 투영을 경유하는 것이 정답이다. 재검토 조건: 없음. (2026-11-09 CQ-64)

### 등록 응답은 `StrategyService.assemble` 조회 경로로 통일
이유: kista-ui를 확인했고 UI 수정이 필요 없다. 재검토 조건: 없음. (2026-10-31)

### `ErrorCode` 상수 이름 변경·삭제 금지
이유: kista-ui 계약이다. 예외: `BROKER_IP_NOT_ALLOWED`·`BROKER_WITHDRAWAL_ENABLED`는 삭제했다. 재검토 조건: 없음. (2026-11 fable 10 재심 유지)

### `DataIntegrityViolationException`을 공용 예외 매핑(GENERIC)에 넣지 않는다
DB 제약 위반은 미매핑 500 + 오류 보고로 둔다. 이유: 예상한 위반은 소유 모듈이 이미 도메인 예외로 바꾼다(예산 겹침·카테고리 이름·계좌번호 중복 → 409, 가계부 길이·금액·날짜는 요청 검증 400). 남는 위반(FK·NOT NULL·길이 초과)은 검증 누락이라는 코드 결함이고, 일괄 409·400으로 덮으면 오류 보고가 사라지고 원인(제약 이름·SQL)이 숨는다. 고유 위반 하나를 둘로 쪼갠 매핑도 제약 이름 파싱이 필요해 모듈 경계를 넘는다. 재검토 조건: 모듈마다 같은 변환 코드가 3곳 넘게 같은 이유로 늘어날 때. (2026-12-21, 가계부 검토)

### stats 서비스의 `to` null→today 인라인 유지
이유: CQ-04에서 호출부에 남기기로 했다. CQ-17의 Clock 주입과 충돌하지 않게 하기 위해서다. 재검토 조건: 없음. (2026-11)

### stats 외부 어댑터의 빈 응답은 빈 결과로 처리
이유: 소비처가 모두 `tryGet`이고 다음 단계가 빈 값을 실패로 바꾼다. 재검토 조건: 없음. (2026-11-08)

### 날짜 계산 예외(KST 기준 변환이 아닌 것) 유지
대상과 이유:
- `TradingBatchResumer`의 화~토 당일 마감 복구 조건: 요일 조합 판정이라 `nextTradeDate`와 계산이 다르다(04:30 경계 개장 판정은 06 T3에서 판정표로 옮겨 없어졌다)
- `CycleSnapshotCreator`의 `LocalDate.now(KST)`: 주석이 `r.today()`(다음 거래일)와 다름을 밝힌다
- `DcaSummaryAssembler.plusDays(1)`: KST 안의 다음 실행 후보일 계산이다
- 어댑터·컨트롤러의 조회 창 `minusDays`/`plusDays`: 단순 조회 창이다

재검토 조건: 06 단계 모델·시각 모델(T3~T5)이 이 코드를 다시 쓸 때. (2026-11)

### 체결 조회 `getExecutions`는 종목마다 부른다(계좌·일자당 1회로 합치지 않는다)
대상: `TradingReporter`, `CancelledOrderFillRecorder`. 이유: 마감 리포트 경로라 호출을 줄여 얻는 이득이 작고, 합치면 주문 경로를 건드린다. 재검토 조건: 없음. (2026-12-29 사용자 결정, fable 04 3절)

### stats `InvestmentPoint.periodReturn` 유지
이유: 일별 수익률 테스트(`InvestmentIndexCalculatorTest`)가 읽는다. 재검토 조건: 없음. (2026-12-29 사용자 결정)

### 02 T9 정리 후보 4쌍은 지금 합치지 않는다
대상: 02 T9 가드(`DtoDuplicationGuardTest`, #38-8 2-22에 들어온다) 허용 목록의 "정리 후보" 4쌍. 이유와 재검토 조건은 쌍마다 다르다. (2026-12-29 사용자 결정, fable 전수 확인)
- `CapitalInjectionRequest`↔`InjectCapitalCommand`, `CapitalWithdrawalRequest`↔`WithdrawCapitalCommand`: 요청이 검증(`@Digits`)과 스펙 설명을 더하고, 합치면 스펙 스키마 이름이 바뀐다. 재검토 조건: 투자금 추가·인출 요청의 스펙을 바꿀 때.
- `ConsentRequirement`↔`ConsentResponse`: 약관 동의(#37, 1-17)가 아직 운영에 없어 지금 합치면 #37과 부딪힌다. 재검토 조건: #37 배포 뒤. 그때는 이 이유가 사라진다.
- `OwnedStrategy`↔`SelectionChain.Selection`: 둘 다 `trading.application.service.support`의 내부 record라 스펙과 무관하고, 검증(사용자 소유권 대 관리자 선택 체인)만 다르다. 재검토 조건: 두 선택 경로가 같은 검증을 쓰게 될 때.

### 가계부 계좌·카테고리 `findActive*` 쌍과 컨트롤러 보강은 그대로 둔다
대상: 13 1절 문제 3·4(`FinanceAccountStore`·카테고리 Store의 `findByIdOrThrow`/`findActiveByIdOrThrow`, `AssetSnapshotController`·`FinanceGroupController`의 한 건씩 보강). 이유: 02 T3가 확인한 대로 조회가 native 쿼리라 View로 옮겨 얻는 것이 없다. 재검토 조건: 가계부 목록 조회를 View로 옮길 때. (2026-12-29 사용자 결정, fable 전수 확인)

### 토스 매수가능금액은 USD·KRW를 한 번씩 부른다(중복 호출이 아니다)
대상: 04 "줄일 것"의 토스 매수가능금액 중복 호출. 이유: 같은 호출을 두 번 하는 것이 아니라 통화별로 한 번씩 부르고, 원화 예수금이 KRW 값을 쓴다. 재검토 조건: 없음. (2026-12-29 사용자 결정)

## 3. 매매·도메인 정책

### INFINITE 1회 매수금 산정은 바꾸지 않는다(자산비 동적화 재제안 금지)
이유: `unitAmount = (예수금 + 평단 × 보유) / divisionCount`를 매 계획마다 최신 `cycle_position`에서 다시 계산하므로 입출금·실현손익이 이미 반영된다. 시장가 평가 기준은 기각했다. T, priceOffsetRate, 최종회차, 역모드 진입이 가격에 흔들리고, 고점 근처의 미실현 이익이 매수를 부풀린다. 재검토 조건: 없음. (2026-11-11, fable 08 F2 재심 유지)

### INFINITE cap 배수 1.05 유지
이유: 1.05는 정량 근거가 없는 운영 판단값이고 문헌에 없는 KISTA 고유 요소다. 2026-10-25 재평가(36일 중 cap 가격 미체결 1일, 1.10은 체결액 약 4%p 감소)는 "보정 leg가 붙은 날 = cap 발동일" 식별법이 무효라 근거로 쓰지 않고 관찰로만 남긴다(`trading-formulas.md` 1-6). 재검토 조건: 4절 cap 재평가 트리거(식별법을 새로 정한 뒤). (2026-10-25, 근거 정정 2026-12-14)

### 리버스모드 쿼터매수 BUY에도 cap을 적용한다
이유: cap의 목적은 증권사 LOC 괴리(15~20%)로 인한 거부를 막는 것이다. 리버스 쿼터는 급락 구간이라 괴리가 더 크다(사용자 확인). 가격만 cap으로 낮추고, 수량은 쿼터 예산 ÷ cap이다. 재검토 조건: 없음. (2026-11)

### 같은 계좌 접수는 "앞선 전략 우선"
이유: 계좌 안 접수는 계좌당 태스크 1개가 `Strategy.PLACEMENT_ORDER`(유형 선언순 P → 무한매수법 → VR → DCA → 등록순) 순서로 차례로 처리하고, 각 전략은 자기 주문(base·보정)을 다 접수한 뒤 다음 전략으로 넘어간다(개장 접수도 같은 순서). 그래서 예수금이 모자라면 앞선 INFINITE의 보정 주문이 뒤 전략(VR·DCA·다음 INFINITE)의 base보다 먼저 예수금을 묶을 수 있다. 사용자가 이를 의도된 동작으로 받아들였다 — 전략 중요도를 enum 선언순 하나로 고정하는 것이 목적이다. 재검토 조건: 4절 "base 먼저, 보정 나중" 접수 트리거. (2026-12-16, feat/strategy-broker-order 리뷰)

### INFINITE 보정 주문 3건은 일반모드 BUY마다 상시 부착
이유: 보정 합계가 원장 예수금을 넘으면 뒤쪽(03→02→01)부터 제거하고 base는 바꾸지 않는다. 재검토 조건: 4절 계좌 단위 접수 트리거. (2026-11)

### 리버스모드 별지점은 최근 5거래일 종가 평균
이유: 문헌 규칙이다(`trading-formulas.md` 1-7). 재검토 조건: 없음. (2026-11-15 저장된 원장 5행에서 직전 5거래일 일봉 종가로 변경 — fable 08 F10의 "저장된 5행 유지" 결론을 대체)

### PRIVACY는 cap을 넘어도 수량을 다시 계산하지 않는다
이유: cap을 넘은 BUY는 주문가만 `currentPrice × 1.05`로 바꾸고 수량은 FIDA 원본을 따른다. AT_CLOSE 주문의 open 경로 cap은 대칭성 때문에 두는 실질 no-op이다. 재검토 조건: 없음. (2026-11)

### PRIVACY 기준표 조회는 거래일 정확 일치(`findTodayTrade`), 미리보기만 `>=`
이유: 운영 PRIVACY 78개 거래일 모두 D-1 기준표가 있어 결과가 같다. 미래 기준표를 끌어오지 않기 위해서다. 보유 초과·부족분 처리는 의도된 동작이다. 재검토 조건: 없음. (2026-11)

### VR 사이클 `capsIndividualOrders()` 기본값 false
이유: 사다리 전체를 취소하고 다시 저장하는 방식을 유지한다. 재검토 조건: 없음. (2026-11)

### VR·DCA는 보유가 0이어도 사이클을 유지한다(`endsCycleOnLiquidation()=false`)
이유: 청산만으로 사이클을 닫지 않는다. INFINITE·PRIVACY는 기본값(`true`)이라 청산하면 사이클이 끝난다. 재검토 조건: 없음. (2026-11)

### VR 매도 사다리는 마지막 단도 1주만 판다
이유: 20단 가격에서도 19~20주만 팔면 평가금이 상단으로 돌아온다. 예전처럼 마지막 단에 잔여 전량을 걸면 보유가 많을수록 1단과 가까운 가격(229주면 +9%)에서 전량이 팔렸다. 대가: 하루에 20단보다 더 오르면 초과분은 다음 날부터 판다. 재검토 조건: 없음. (2026-12-22, 사용자 결정)

### VR 보유 0주 첫 매수는 V=0이거나 예산이 하단에 못 미칠 때만 예산 전액이다
이유: 전액 LOC 매수는 사다리로 1주도 못 사는 상태를 푸는 장치다. 예산이 하단 이상이면 사다리(캡 적용 뒤 하루 최대 19주)를 쓴다. 경계에서 매수량이 크게 달라지는 것은 알고 유지한다. 재검토 조건: 없음. (2026-12-22, 사용자 결정)

### VR 롤오버: V′ ≤ 0이면 보류(사이클 유지, 알림), V=0·보유 0이면 `nextValue()` 그대로
이유: 자연 성장을 따른다. "V 강제 0 유지" 가드는 폐기했다. 보류 알림은 시작·사유 변경 때만 보내고 사유를 `strategy_cycle_vr.rollover_hold_reason`에 저장한다 — 메모리 보관은 재기동마다 다시 울리고, 롤오버일 당일만 알리면 종가 누락 뒤 시작된 보류를 놓친다. 대신 첫날 발송이 실패하면(텔레그램 429 등) 사유가 바뀔 때까지 다시 알리지 않는다(2026-12-22, 사용자 결정). 재검토 조건: 없음. (2026-11)

### VR `gStepWeeks=0`·`pStepWeeks=0` 허용(램프 비활성)
이유: 램프 자체를 끄는 값이다. 나머지 파라미터 검증은 생략한다. 재검토 조건: 없음. (2026-11)

### VR 시작 전 재설정은 첫 사이클을 제자리에서 갱신한다
이유: 거부하지 않고 허용하되 새 사이클을 만들지 않는다. startDate가 역전된 사이클이 생기지 않는다. 시작 뒤 재설정은 사이클을 만들지 않고 새 버전만 발급해 다음 롤오버부터 반영한다(2026-12-12 변경, 예전엔 강제 롤오버로 옛·새 사이클 모두 오늘(KST)이었다). 재검토 조건: 없음. (2026-11-08 CQ-44)

### VR 실력공식·기본값은 KISTA 현행 유지
이유: 실력공식은 소유자 글(`velog.io/@narafu/VR`, 원저작 라오어 카페 인용)과 코드(`VrPosition`)가 일치한다. 기본값은 소유자 글과 7건 다르지만(2026-12-12 G 변경 주기가 글과 같아져 8건에서 줄었다) 사용자가 코드 값이 맞다고 확인했다. 기본값은 운영 판단 값이라 "변경 금지"로 다루지 않는다. 재검토 조건: 기본값은 운영 판단으로 언제든. (2026-11-12, 사용자 결정 F7·F8)

### 원장↔증권사 보유 수량 자동 대사는 만들지 않는다
이유: 사용자가 같은 계좌에서 직접 매매할 수 있어 차이가 정상이다. 감지는 미리보기 `accountHoldingsCheck` 경고로 충분하다. 시스템 밖 거래·입금으로 생긴 괴리는 관리자 수동 보정으로만 반영한다(`TradingReporter` 주석). 재검토 조건: 없음. (2026-11-07 사용자 결정, CQ-39)

### 잔고 급변 가드·브로커 서킷브레이커는 만들지 않는다
이유: 사용자 확정. 재검토 조건: 없음. (2026-07-17)

### INFINITE 최소 시드 검사는 fail-open
이유: 시세 조회에 실패하면 통과시킨다(의도). `BrokerCallGuard.wrap`(fail-closed)을 적용하지 않는다. 등록·시드 수정·인출이 `InfiniteMinSeedGuard` 한 곳을 공유한다. 재검토 조건: 없음. (2026-10-31, CQ-58·63)

### 수동 마감 트리거가 창 밖이면 202를 주고 관리자 알림으로 거부
이유: 응답 코드를 바꾸지 않아 UI 영향이 없다. 비대칭 이유는 주석에 있다. 재검토 조건: 06 판정표(`{accepted, reasonCode}`) 도입 때. (2026-11-08 사용자 결정, CQ-60)

### `markCancelled`는 증권사 상태 우선(last-write-wins), 행 잠금은 넣지 않는다
이유: 증권사 상태를 진실로 본다. 이미 FILLED·PARTIALLY_FILLED인 행만 덮지 못하게 막았고, 경합 창은 남는다. 재검토 조건: 없음. (2026-11-08 사용자 결정, CQ-59)

### 미리보기 경고 합산은 ACTIVE 전략만
이유: 정지 전략은 주문을 내지 않는다. 재검토 조건: 없음. (2026-11-08 CQ-62)

### 정지 전략은 접수 주문이 있을 때만 마감 리포트 대상
이유: 투자금 추가·수동 보정과 같은 기준이다(`CloseReportScope.awaitsCloseReport`). 재검토 조건: 없음. (2026-11)

### 취소된 주문의 체결분은 "기록된 filledQuantity"로 통일한다
이유: 주식 DCA SELL 상한과 재주문 원장 예산의 취소분 차감에 같은 정의를 쓴다. 재검토 조건: 없음. (2026-11 CQ-23·24)

### 투자금 추가·인출·시드 수정 이력은 `cycle_capital_event`에 남기고 과거분은 백필하지 않는다
이유: 원금선이 소급해서 바뀌지 않게 하기 위해서다. 이력은 배포 이후부터 남는다. 시드 수정은 종료 사이클 400, 사이클 잠금, 마감 리포트 창 거절을 함께 적용한다. 재검토 조건: 없음. (2026-11-09 사용자 결정)

### stats 정책: 원금은 개장 시가 평가, 실현 기준은 사이클 개장 시가
- 진행 중 사이클의 매도 확정분은 실현에 포함한다.
- 끝난 전략의 손익은 곡선에 남긴다.
- 평균 수익률은 정의를 유지하고 문서에 고지한다.
- 투자 포인트는 이력을 restore한 뒤 계산한다(흐름일 수익률 0).
- `strategy_cycle.open_amount`를 저장하고, 개장 시가는 따로 두지 않는다.
- `startAmount`(매매 계약)는 바꾸지 않는다.

이유: 사용자 정책 결정. 재검토 조건: 없음. (2026-11-09 CQ-67~70) — 승계 평가익 처리는 2026-12-20 결정으로 바뀌었다(아래 "VR 롤오버 승계 평가익은 판 사이클의 실현으로 옮긴다")

### VR "실현손익"은 종료 사이클 기준으로 정의한다
이유: 마지막 보유가 0이면 end−start, 보유가 남으면 장부가 기준 실현분이다. 별도 realized_pnl은 기록하지 않는다. 라벨은 "종료 사이클 손익"이다. 재검토 조건: 없음. (2026-11 CQ-67·68)

### stats 평가액 계산 2종 유지
이유: 곡선·요약용 `totalAssetWithAvgPriceFallback()`은 연속성을 위해 평단으로 대체한다. 투자지수(TWR)용 `totalAssetAtCloseOrNull()`은 실평가가 필요해 종가가 없으면 건너뛴다. 재검토 조건: 없음. (2026-11-08)

### 재투자하지 않은 로테이션 이익은 미사용 현금으로 남긴다
이유: 의도된 동작이다. 백테스트도 idleCash로 같게 처리한다. 재검토 조건: 없음. (2026-11-11, 재투자 비율 도입 뒤 표현만 갱신)

### 사이클 재시작 정책은 자동 시작 boolean + 재투자 비율 0~100%로 관리한다
이유: 옛 3값(NONE·MAINTAIN·MAX)은 "수익을 얼마나 다음 사이클에 넣을지"를 0%·100% 두 점만 고를 수 있었다. 다음 시드 = 손실(원장 ≤ 시작 금액)이면 원장 전액, 수익이면 시작 금액 + 수익 × 비율(원장 자릿수 내림, `CycleRestartPolicy.nextSeed`). 넣지 않은 수익은 계좌 미배정 현금(백테스트 idleCash). 등록 기본값은 자동 시작 끔·비율 100, VR·DCA는 끔 고정. 0~100 값이라 이름은 `percent`(`cycleReinvestPercent`·`cycle_reinvest_percent`, DCA 관례)로, 0~1 값인 `initialPoolLimitRate`와 구분한다. 마이그레이션은 단계 없이 V29 한 번에 `cycle_seed_type`을 지웠다(NONE→끔·100, MAINTAIN→켬·0, MAX→켬·100, web·worker 동시 배포, 롤백은 새 마이그레이션). 재검토 조건: 손실 쪽에도 비율이 필요해지면. (2026-12-17 사용자 결정)

### 인출로 시작 금액이 0 이하가 되면 INFINITE만 거절하고 나머지는 0에서 멈춘다
이유: VR 사이클 시작 금액은 롤오버 때 시가 평가로 정해지고 인출은 평단 원가로 빼서, 가격이 내린 뒤 수익 난 전략의 주식 인출이 거절됐다. VR·DCA·PRIVACY는 시작 금액이 주문 크기를 정하지 않으므로 인출을 허용하고 시작 금액만 0으로 둔다. 시작 금액이 0인 사이클의 다음 시드(로테이션·재개)는 비율과 무관하게 원장 전액이다(`CycleRestartPolicy.nextSeed`) — min(0, 원장) = 0이면 자동 정지되고 재개도 막히기 때문(리뷰 후속, 사용자 선택 1번). INFINITE는 시작 금액이 다음 사이클 시드의 기준(재투자 0%면 시작 금액 그대로)이라 거절하고 최대 인출 원금을 알려 준다. 재검토 조건: 시작 금액을 주문 계산에 쓰는 전략이 생기면. (2026-12-12 사용자 결정, unify 리뷰 3번)

### 시작 금액 0인 사이클에 추가하면 시작 금액을 남은 장부가 + 추가액으로 다시 잡는다
이유: 시작 금액 0이면 재투자 0% 다음 시드는 원장 전액인데, 그 상태에서 100달러만 넣으면 시작 금액이 100이 돼 다음 시드가 min(100, 원장) = 100으로 줄었다. "시작 금액이 원장보다 작으면 원장 전액"은 수익 난 재투자 0% 전부를 100%로 바꿔 "재투자하지 않은 로테이션 이익은 미사용 현금으로 남긴다"와 부딪혀 기각했다. 원금이 0을 거친 사이클만 추가 시점에 시작 금액을 남은 장부가(예수금 + 평단 × 보유) + 추가 원금으로 잡고(`CapitalLedgerService.principalBase`), 그 뒤 수익은 원래 재투자 비율대로 나눈다. 스키마 변경 없음. Stats 원금은 `open_amount` + 이력이라 영향 없고, INJECT 이력 원금은 실제 추가분만 남긴다(RESET 없음). 재검토 조건: 시작 금액을 주문 계산에 쓰는 전략이 생기면. (2026-12-13 사용자 결정 1번, unify 재리뷰 후속)

### VR 사이클 중 현금 추가·인출은 날짜와 상관없이 다음 롤오버 pool부터 반영한다
이유: 매수 한도는 개장 행 예수금으로 정하는데, 롤오버 당일엔 개장 행이 최신 행이라 in-place 조정이 한도를 바로 바꾸고 다음 날부터는 안 바꿨다. VR은 사이클마다 pool을 고정하는 방식이고 "추가·인출은 그 자리에서, 파라미터는 다음 롤오버부터" 합의와 문서도 다음 롤오버 반영이라 그쪽으로 맞췄다. 스키마 변경 없이 개장 행에 걸린 INJECT/WITHDRAW 이력을 되돌려 개장 pool을 복원한다. 재검토 조건: 개장 pool을 따로 저장하는 컬럼이 생기면. (2026-12-12, unify 리뷰 4번)
단 사이클이 아직 시작 전(첫 매매 거래일 전)이면 추가·인출을 개장 pool에 바로 반영한다 — VR은 시드 수정을 막아 두어 첫 거래 전에 돈을 더 넣는 길이 투자금 추가뿐이고, main의 시작 전 재설정(RESET)도 바로 반영했다. 시작 판정은 VR 시작 전 재설정과 같은 기준(`VrCycleStart`). 최초 사이클은 첫 매매 거래일 세션의 개장 시각부터 시작이다 — 조정 시각의 거래일로 보면 시작일 저녁·주말·휴장일에 넣은 돈이 첫 매매 전인데도 첫 사이클 한도에서 빠졌다(2026-12-22 롤오버·캘린더 점검 F3, 사용자 결정 "세 가지 고치기"). 롤오버로 열린 사이클은 조정 시각의 거래일 기준 그대로이고, 시작일이 평가일이라 롤오버 중 잠금을 기다리다 새 사이클에 들어간 조정도 다음 롤오버부터다(롤오버 직후 누른 것과 같음). (2026-12-12, unify 재리뷰)

### 장중 추가·인출 시 INFINITE 지정가 매도 목표가가 하루 stale일 수 있다
이유: 알려진 한계로 기록하고 코드는 고치지 않는다. INFINITE LOC 매도는 AT_CLOSE, 지정가 매도(목표가)는 AT_OPEN이다. 재검토 조건: 없음. (2026-11, fa18083cd)

### PRIVACY·DCA 상세에서 `currentRound`는 null
이유: 회차는 INFINITE 전용 개념이다. `divisionCount`도 INFINITE에만 채운다. 재검토 조건: 없음. (2026-11-01 사용자 확정)

### 토스 체결 조회 날짜는 "US 세션일 + 1"
이유: 메리츠와 같은 규칙(`UsTradeDates.toKstTradeDate`)을 택했다. 재판정(2026-12-05, R2): 세션 판정을 calendar로 모으는 트리거가 충족됐다 — `TossOrderApi`는 이미 `UsTradeDates`를 경유하고 그 타입이 `tradingcore.calendar.domain.model`로 옮겨졌으므로 broker가 calendar를 통해 같은 규칙을 쓴다. 코드 변경 없음. `TossPriceApi`의 세션 판정 DST 표 복제는 남아 있다 — 삭제는 조기 마감 판정이 바뀌는 동작 변경이라 별도 커밋. (2026-11)

## 4. 트리거 조건부 보류

### 목록 keyset 인덱스는 추가하지 않는다
지침서 10 T4(2026-11-28~29)에서 커서 목록으로 바꾸며 운영 행 수를 쟀다: 가계부 거래 815, orders 3,150(전략당 최대 611), cycle_position 517, privacy_trade_bases 388, app_error_logs 572, audit_logs 38, users 2, accounts 10. 기존 인덱스(`idx_orders_cycle_date_status`, `idx_orders_trade_date`, 가계부 `(user_id|group_id, transaction_date DESC)` 부분 인덱스, `idx_app_error_logs_created_at`, privacy `(release_date, ticker)` 유니크)로 충분하다. 재검토 조건: 한 스코프(전략·사용자·로그 테이블)의 행이 수만 건을 넘을 때.

### INFINITE 계좌 단위 "base 먼저, 보정 나중" 접수
대상: `TradingService.placeAll`의 계좌 태스크(계좌당 1개, 3절 "앞선 전략 우선") 안에서 전략 루프를 두 번 돈다 — 1회차는 계좌의 모든 전략 base만, 2회차는 보정 주문만 `PLACEMENT_ORDER` 순서로 접수한다. 그러면 앞선 INFINITE의 보정이 뒤 전략 base보다 예수금을 먼저 묶지 않는다. 트리거: 한 계좌에 INFINITE와 다른 전략(VR·DCA·다른 INFINITE)이 함께 있고, 뒤 전략 base 거절 `InsufficientBalanceEvent`가 실제로 반복될 때. (2026-11, fable 08 재심 유지 — 2026-12-16 계좌당 태스크 구조와 "앞선 전략 우선" 결정에 맞춰 갱신)

### INFINITE cap 1.05 재평가 방법 재설계
트리거: 표본이 몇 주 쌓이면 착수한다. 식별법 후보는 두 가지다. base 매수 지정가가 평단·기준가보다 낮은 날을 쓰는 방법, 또는 접수 시점 현재가 기록을 추가하는 방법이다. 1.02~1.10 범위를 다시 평가한다. (2026-11, fable 08 재심 유지)

### 전략별 원장 상한에서 MOCK 장중 접수 주문의 시가 혜택
트리거: 접수 시각과 1분봉 데이터를 확보할 때. (2026-10, 0e8a6847)

### 주문 상태 판정을 `Order` 메서드로 올리기
트리거: 같은 상태 조합이 3곳이 될 때. (2026-11-04)

### SaaS 상용화(결제·구독·온보딩)
트리거: 별도 이니셔티브로만 연다. 두 번째 매매 사용자가 생기기 전에는 다중 사용자 골격에 기능을 얹지 않는다(5절 12 D0). (2026-08-31 재검증)

### 바로 주문 삭제 뒤에도 `ErrorCode` 상수 `ALREADY_ORDERED_TODAY`·`DCA_MANUAL_EXECUTION_UNSUPPORTED`는 남긴다
이유: 바로 주문 삭제로 발행처가 없어졌지만, 상수 이름 변경·삭제는 kista-ui 계약이 금지한다. 발행처 없는 상수로 보존하고 주석에 그렇게 적는다. 재검토 조건: kista-ui가 두 코드를 더는 참조하지 않을 때 삭제한다. (2026-11 바로 주문 삭제)

### 알림 리스너는 EPR로 재시도하지 않는다
`@DurableEventListener`(cascade·동기화·감사 7개)만 `event_publication` 행을 남긴다. 이유: 텔레그램 발송은 실패를 삼켜 재시도가 원래 일어나지 않았고, 남은 행은 재기동 때 오래되거나 이미 보낸 알림을 다시 보냈다. 감수: 커밋 직후 프로세스가 죽으면 그 알림은 사라진다. 재검토 조건: 꼭 도착해야 하는 알림이 생길 때(발송 이력 테이블부터 검토). (2026-12-23)

### 재발행(EPR) 설정 변경
트리거: 이벤트·시그니처가 바뀔 때 `listener_id` 정책을 다시 확인한다. 리스너의 패키지·이름을 바꾸면 EPR 고아 row가 생긴다. 이벤트·시그니처가 그대로이고 리스너가 멱등이면 DELETE 대신 `listener_id` UPDATE(`docker-infra.md` 런북). (2026-10-31)

### 토스 `Retry-After` 준수와 401 본문 코드 구분은 하지 않는다
이유: 429는 이미 재시도 없이 `BrokerRateLimitException`으로 끝난다. `Retry-After`를 따르려면 주문 경로 호출부가 바뀐다. 401 코드 구분은 스펙 근거가 없다(04 11절 D-4). 재검토 조건: 토스 전략을 운영에서 쓰기 시작할 때. (2026-12-29 사용자 결정, fable 04 D-4)

### `RoleBoundaryTest`는 R7과 #37 뒤 새 패키지 이름으로 다시 만든다
대상: 05 1-4의 role 경계 화이트리스트 가드. 12-29의 `duet/test/role-boundary-guard`(`950029208`)는 옛 패키지 이름이라 내지 않는다. 트리거: R7(#14)과 #37(약관 동의)이 운영에 나간 뒤 최신 main에서 새 브랜치로 만든다. (2026-12-29 사용자 결정)

## 5. own-type 허용 원장

게이트 규칙은 `constraints.md` "모듈 경계 own-type". 요약하면 값 타입 복제는 (a) 순환 불가피 또는 (b) 외부 계약 분리일 때만 허용하고, (b)는 wire 변환 코드 소비를 grep한 file:line 증거가 필요하다. 그 밖에는 sharedkernel 승격이나 소유권 이동을 한다. 프로세스 경계를 넘는 wire 타입(FIDA 요청·`trade.event` payload)만 `com.kista.shared.contract`에 둔다(가드 `HexagonalArchitectureTest.contract_must_*`). 단계 X(2026-11-29)가 이 절을 재판정했다. 단계 R이 contract 위치·공개 범위(`api`·`events`)를 다시 본다.

### 삭제됨: 성격 표지 예외 `Admin*Exception` 3종
내부 HTTP가 사라져 trading-core 예외가 그대로 올라오므로(각 모듈 `*ProblemDetails`가 매핑) 단계 X에서 지웠다. 허용 원장 항목 아님.

### 판정: `api.ops`로 옮긴 contract 레코드는 복제가 아니다
`OrderResponse`·`StrategyResponse`·`StrategySummaryResponse`·`TradeCorrection{Request,Response}`·`AccountSummaryResponse`·`PrivacyTradeBaseResponse`·`Privacy*Request`는 root admin이 ui에 내는 응답·요청 DTO다. trading-core 도메인 타입의 값 복제가 아니라 ui 응답 형식을 소유한 외부 계약(응답 DTO `from()`)이라 "(b) 외부 계약 분리"에 해당하며, 변환은 `from()`/`toCommand()` 한 곳이다. 근거: `AdminQueryService`·`AdminTradeCorrectionService`·`AdminPrivacyTradeService`가 변환·소비. 재검토 조건: 없음. (2026-11-29)

### 허용: narrowing projection
이유는 공통이다. 애그리게이트의 타입 표면을 줄이는 것이 목적이고, 자격증명 은닉이 목적은 아니다(`BrokerAccountRef.toString()`만 마스킹). 대상은 아래와 같다.
- `BrokerAccountRef`(broker): `Account.toBrokerRef()` 1곳에서 변환한다. `SellableQuantity`·`BrokerCredentialException`·`BrokerRateLimitException`은 broker 단독 소유다.
- `StrategyRefLite`(broker): `MockSimulationDataPort` 확장용 초경량 뷰.
- `StrategyCreationRequest`(trading.domain.creation, 원시값 5개): 리졸버 4종이 19필드 `RegisterStrategyCommand` 대신 필요한 필드만 받는다.
- `FidaPlannedOrder`(privacy, 4필드): `Order`(15필드) 대신 FIDA 송수신 필드만 둔다.
- `StrategyRef`(api.benchmark, id/type/ticker): `InvestmentSeries.selectedStrategy`와 `BenchmarkComparison.strategy`가 공유한다.
- `NotificationRecipient`(api.notify, User 6필드): notify가 User를 모르게 한다. 변환은 `NotificationRecipients.from(User)`.
- `TradingAccount`(trading, Account 4필드): 변환 `from(Account)`. 가드 `trading_batch_path_must_not_carry_account_aggregate`.

### Alpaca 시세 클라이언트는 broker에 남긴다
대상: `MarketDataClient`(`tradingcore.broker.adapter.out.marketdata`). 05 단계 R·14가 `market` 모듈로 옮긴다고 적었지만 옮기지 않는다. 이유: 호출처 대부분이 tradingcore(broker 모의계좌, stats, trading)라 `api.market`로는 tradingcore→api 금지에 걸리고, R7 뒤 `com.kista.market`로 가도 broker↔market(`BrokerCandle`·`BrokerApiException`)·stats↔market(`FearGreedHistoryPort`) 순환이 생긴다. 예정 브랜치 다수가 이 파일을 고친다. 재검토 조건: 시세 제공자를 바꾸거나 broker 예외 계층을 나눌 때. (2026-12-29 사용자 결정, fable 05·14)

### 게이트 대상 아님: 단일 소유 포트 시그니처 타입
`OrderInstruction`·`OrderResult`·`CancelInstruction`·`PriceSnapshot`(broker)은 복제본이 없고 trading이 직접 소비한다. 순환은 `BrokerAccountRef`로 끊는다.

### `InvestmentPoint` 2벌(api.benchmark, stats)은 합치지 않는다
이유: 소유 모듈이 다르고, #30-2(`ed374b889`)가 benchmark 쪽 구간 수익률을 빼면 필드도 다르다(benchmark 날짜·지수 2개, stats 3개). benchmark 쪽은 narrowing projection이다. 재검토 조건: 없음. (2026-12-29 사용자 결정, fable 02 T8)

### 게이트 대상 아님: 포트 역전(DIP)
필요한 쪽이 정의하고 가진 쪽이 구현하는 정상 설계다. 사례는 다음과 같다. `ApprovalPolicyPort`(user 정의, admin 구현), `BrokerEnabledPort`(account 정의, root ops `RuntimeSettingsService` 구현), `StrategyCreationPolicyPort`(trading 정의, 같은 서비스 구현), `AccountOpenOrderCancelPort`(account 정의, trading `AccountOpenOrderCanceller` 구현), `MockSimulationDataPort`(broker 정의, trading 구현), `FearGreedHistoryPort`(stats 정의, root market 구현 — DCA 백테스트 공포탐욕 이력), `TradingUserProfilePort`(trading-core 정의, root `TradingUserProfileService` 구현).

### 런타임 설정 PUT 요청은 `RuntimeSettings`로 직접 받지 않는다
이유: `RuntimeSettings`와 하위 record는 생성자가 불변식을 지켜 잘못된 값이 하나라도 있으면 역직렬화가 첫 오류에서 멈춘다. 화면은 칸별 거절을 모두 모은 400 `fieldErrors`를 쓰므로 잘못된 값도 담는 `AdminSettingsRequest`가 필요하다. 응답과 저장은 같은 record를 쓴다("도메인 객체 직접 반환 금지"의 예외 — 저장 모양과 화면 모양이 같아 DTO를 두면 필드 목록만 두 벌이 된다). 재검토 조건: 응답 모양이 저장 모양과 달라져야 하거나 칸별 거절을 한 번에 모으지 않아도 될 때. (2026-12-23, 13 U7)

### 복제본·제3자 구현을 새 설계 선례로 삼지 않는다
이유: 제3자(정의자도 소유자도 아닌 모듈)의 구현은 선례가 될 수 없다. 소유자 이벤트 + 소비자 소유 복제 테이블은 마이그레이션 백필과 원본 쓰기 지점 전수 발행이 필요하고, 복제본이 비면 소비처마다 실패 양상이 달랐다(`user_notify_profile` 사례). 단계 X(2026-11-29)가 05 통합 조건을 충족해 `user_notify_profile` 복제본을 지우고 trading-core 포트(`TradingUserProfilePort`) + root 구현(포트 역전)으로 원본을 읽게 했다. 테이블은 2026-12 trading `V25`로 drop했다. 한 컨텍스트라 모듈 간 데이터 의존은 포트 역전이나 직접 호출로 한다. 재검토 조건: 없음. (2026-11)

## 6. 사용자 결정 (2026-11 Fable 검토)

실행 계획 자체는 각 지침서에 있다. 여기는 뒤집지 말아야 할 방향만 둔다.

### 목록 정렬은 서버 고정, 열 정렬은 가계부 거래와 전량형만
페이지형 목록은 가계부 거래(`sort=` 4키)를 빼면 서버 고정 정렬이다(사용자 결정 2026-11-29). 관리자 표의 닉네임·라벨 열 정렬처럼 다른 스키마 값을 키로 쓰는 정렬은 keyset으로 옮길 수 없어 없앴다. 전량형은 ui가 받은 전량 안에서 정렬한다. 자산 기록(`/finance/asset-snapshots`)은 정렬 9키 때문에 페이지형이 아니라 월 필수 전량형이다(사용자 결정 2026-11-28, 한 달 최대 89행).

### 브로커 구성: 주문은 메리츠·토스·Mock, KIS·업비트·바이낸스는 삭제됨
이유: 메리츠를 우선하는 이유는 환율·매매 수수료다. 토스는 대중적인 증권사라 주문 연결을 남긴다(2026-11-12. 2026-11-11의 "토스 축소" 결정을 대체). KIS는 삭제했다(04 단계 A, 2026-11-15). 바이낸스·업비트·크립토 매매·대시보드 크립토 지표는 삭제됨(2026-11, N18). 재검토 조건: 없음. (fable 04 0절, 15 0절)

### 공용 시세는 Alpaca, 주문 경로의 현재가는 계좌 증권사
이유: 관리자 증권사 키로 받는 공용 시장 데이터를 없앤다(토스 키 1년 갱신 부담). 주문 경로(BUY 상한, DCA·VR 기준가)의 현재가는 계좌 증권사 시세 API이고, Alpaca는 화면과 확정 값에 쓴다. 값마다 출처는 하나다. 폴백 체인은 삭제한다(단 전일종가 실패 → 같은 계좌 현재가, 접수 직전 재조회 실패 → 배치 시작가 두 가지 대체값은 남긴다 — `workflow-ledger-price.md` "시세 출처"). 확정 종가는 마감+20분이다. 환율은 Frankfurter 일 1회 참고환율이다. 재검토 조건: 없음. (2026-11-14, fable 14 D1~D5)

### `GET /api/market/candles`는 공개 유지
이유: 비회원 차트가 나와야 한다. 인증으로 바꾸면 비회원 차트 401과 전역 401 처리가 무한 반복될 위험이 있다. 재검토 조건: 비회원 차트를 없애기로 하면 ui를 먼저 배포한다. (2026-11-14, fable 14 D2)

### 통합 방식: 한 코드베이스 + 실행 role 분리, admin·web 셸 해체
이유: 사용자 결정 D1~D4, 권고대로. 엔진 HTTP는 worker에 둔다. 재검토 조건: 없음. (2026-11-12·13, fable 05 0절)

### fida는 별도 레포·별도 컨테이너
이유: 접점이 `POST /api/internal/fida-orders` 하나다. 운영 호스트만 kista-server로 옮기고, fida는 응답에서 `id`만 읽는다. 재검토 조건: 없음. (2026-11-12)

### 다른 사용자를 받는다. 다만 두 번째 매매 사용자가 생기기 전에는 다중 사용자 골격에 기능을 얹지 않는다
이유: 토스 주문 유지가 다른 사용자를 전제로 한다. 지난 90일 런타임 설정 18커밋·수동 보정 29커밋이 쓰이지 않는 골격에 소모됐다. 재검토 조건: 두 번째 매매 사용자가 생길 때. (2026-11-13, fable 12 D0)

### 기능 존폐
- 주택 벤치마크(KB Land)는 유지한다.
- 수동 체결 보정은 동결하고, 06 뒤 마감 리포트 재실행으로 놓친 체결이 반영되면 삭제한다.
- 바로 주문(수동 실행, `POST /api/trading-cycles/{id}/execute`)은 2026-11 삭제했다. DCA 백테스트는 2026-12-15에 만들기로 바꿨다(아래 "DCA 백테스트").
- CSV 가져오기·반복 거래(가계부)는 만들지 않는다.
- `rejectReason`은 양쪽에서 삭제한다.

(2026-11-13, fable 12 D1~D5, ui D7·D15·D16)

### 크립토 공포탐욕 조회는 유지한다
이유: 2026-11-23 `c596e5f99`는 화면 조회(`GET /api/market/fear-greed`의 `crypto`)만 되살렸고 코인 매매·DCA 조건은 되살리지 않아 15(크립토 삭제)의 목적과 충돌하지 않는다. 재검토 조건: 없음. (2026-12-29 사용자 결정, fable 15 2-2)

### DCA 백테스트
2026-11-13의 "DCA 백테스트는 만들지 않는다"를 뒤집는다. 범위:
- 실행일·조건·수량은 운영 DCA 커널(`DcaCycleOrderStrategy`)을 그대로 쓴다. 지원 종목은 운영과 같은 4개(UPRO·QLD·BITO·EETH)다.
- 현금 흐름은 "매수 회차마다 입금"(기본)과 "시작 예수금만" 두 가지다. 입금은 원금에 더하고 수익률·MDD는 입금을 뺀 연쇄 시간가중 지수, 넣은 돈 대비는 원금 대비 수익률로 따로 준다. XIRR은 나중에 본다.
- "매수 회차마다 입금"은 실행일 매수 규칙 금액 합계를 넣고, 낼 수 있는 매수 주문이 잡는 금액(수량 × 캡가 = 기준가 1.05배)에 예수금이 모자라면 부족분을 더 입금한다(사용자 결정 2026-12-20, 백테스트 검토 A1). 회차 금액만 넣으면 캡가 예약 때문에 PARTIAL은 한 주 적게, REJECT는 첫 회차를 못 산다. 조건 미충족 회차도 회차 금액은 입금하고, 쌓인 현금은 응답 `dca.endingCash`로 보여 준다.
- 지표는 배당 수정(ALL) 종가를 그날 분할 수정(SPLIT) 종가 비율로 맞춘다. 체결·평가는 분할 수정 일봉이다.
- MOO·MOC 매수는 기준가 1.05배 캡을 넘으면 미체결로 본다(증권사가 시가·종가 지정가로 접수). 모의계좌의 MOC 매수 캡은 별도 과제다.
- 공포탐욕 조건은 DB 스냅샷(`kista_ref.fear_greed_snapshots`)만 쓴다. CNN 이력 API는 사후 수정돼 쓰지 않는다. 이력 시작 전 기간은 400으로 막는다. 정수 저장(운영은 소수 판정)은 경고로 알리고, 소수 저장은 별도 작업이다.
- 백필 행(2026-06-22 수집)의 날짜는 데이터 마이그레이션으로 장 마감 시각(16:00 New York)에 맞췄다. 2025-09-27 이후 저장분은 하루 늦게 저장돼 있었다.
- 백필 구간(2021-01~2026-06)은 CNN 이력 API 값이지만 유지한다. 실거래가 없던 기간이라 비교할 실시간 값이 없고, 빼면 쓸 수 있는 기간이 반년뿐이다. 경고 문구로 고지한다.
- 실수집이 장중(KST 00:00)뿐이던 2026-06-22~07-10은 2026-12-15 운영에 직접 INSERT로 채웠다(CNN 이력 API, 장 마감 16:00 New York, 14행, 마이그레이션 없음). 그 뒤 실측값이 판정 구간에 있으면 실측값이 우선한다.
- 요청 본문은 stats 소유 DTO(`DcaBacktestRequest`)다. trading 웹 DTO는 그 모듈 내부라 규칙 모양만 같게 둔다. 규칙 키는 받지 않고 서버가 입력 순서로 붙인다.
- 내 DCA 전략 불러오기, 모의계좌 MOC 매수 캡은 이번 범위가 아니다.
재검토 조건: 운영 DCA 판정 규칙이나 공포탐욕 수집 방식이 바뀔 때. (2026-12-15, 사용자 결정 D0~D6·D9~D11)

### 삭제된 전략·계좌 데이터는 루트에만 삭제 표시, 자식 데이터 보존
이유: 권고안. 예외는 코인 계좌(과거 기록 완전 삭제, V23)다. 1:1 상세 테이블 4개는 부모로 접고, 계좌를 삭제하면 자격증명도 삭제한다. 재검토 조건: 없음. (2026-11-13, fable 11 D1~D3)

### 매매 공식 결함 수정 F1·F3·F4·F6 진행, `trading-formulas.md`는 "변경 금지"가 아니라 "바꾸면 문서와 테스트를 함께 고친다"
이유: "변경 금지" 문구 때문에 F1 같은 결함이 문서화된 동작으로 굳었다. 재검토 조건: 없음. (2026-11-12, fable 08)

### `AssetClass.CRYPTO`(가계부)는 유지
이유: 사용자 입력 분류다. 지우려면 가계부 데이터를 이전해야 한다. 재검토 조건: 없음. (2026-11-14, fable 15 C3)

### 운영 키 목록의 원본은 `.env.example`, `API_DOMAIN`은 Caddy가 infra.env에서 받는다
이유: 시크릿은 sops + age로 kista-infra가 관리한다. 재검토 조건: 없음. (2026-11-11, cross-repo 결정 3·6)

### 락 테이블과 종료 대기 상한은 상수, 계좌별 병렬도만 설정으로 남긴다
이유: 락 테이블(`SchedulerLockService`)을 바꾸면 이전 프로세스의 락이 보이지 않아 이중 실행되고, 종료 대기 150초(`TradingBatchShutdownCoordinator`)는 compose `stop_grace_period`와 쌍이라 따로 바꾸면 안 된다. `app.trading.parallel-per-account`(기본 2)는 0이면 순차 실행으로 되돌리는 비상용 설정이라 `@Value`로 둔다. 평소에는 어디에도 지정하지 않는다. 재검토 조건: 없음. (2026-12-23, 설정 검토)

## 8. 되돌릴 수 없는 운영 사실

### Supabase 프로젝트는 2026-08-14에 영구 삭제됐다
롤백 경로가 없다. 백업은 kista-infra Object Storage뿐이다.

### Toss 토큰은 client_id 키 메모리 캐시, Meritz는 broker_tokens 유지
이유: Toss는 같은 client_id 재발급이 이전 토큰을 무효화하고 호출은 단일 worker에서만 일어나 Redis 분산 lease·fencing이 필요 없다(04 D-2). 연결 테스트도 같은 키로 넣어 운영 토큰 무효화를 흡수한다(B7). Meritz의 "재발급은 같은 토큰" 실측을 이 세션이 다시 확인할 수 없어 04 11절 기본값대로 `DbTokenCoordinator`·`broker_tokens`를 남겼다. 재검토 조건: 사용자가 메리츠 연속 발급 2회의 토큰이 같다고 확인하면 메리츠도 메모리로 옮기고 다음 배포에 `broker_tokens`를 지운다. 웹에서 브로커를 부르는 설계(05 단계 C)를 시작하면 이 캐시를 다시 본다. (2026-12-12)

### VR 롤오버 승계 평가익은 판 사이클의 실현으로 옮긴다
이유: 개장 시가 원가만 쓰면 롤오버로 넘긴 평가익이 끝난 사이클의 미실현에 영구히 남아, 보유가 0이어도 미실현이 남았다. 같은 전략의 사이클을 생성순으로 이어, 보유를 넘기고 끝난 사이클이 실현으로 잡지 않은 몫을 다음 사이클의 원가에서 뺀다. 등록 전 이익은 여전히 실현에 넣지 않는다. 총손익·사이클 성과 목록·평균 수익률은 바뀌지 않고 요약의 실현·미실현 비율만 바뀐다. 재검토 조건: 없음. (2026-12-20 사용자 결정 "실현으로 넘기기", 성과 메뉴 검토 F1)
