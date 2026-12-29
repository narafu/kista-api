# 지침서 02. 영속·DTO 삼중 구조 축소 — 타입은 한 번만 선언한다

> **실행 세션은 먼저 맨 끝의 9절 "실행 전 보정"과 `00-roadmap.md` 9절(공통 규칙)을 읽는다.** 본문과 다르면 그쪽이 우선한다. (2026-11-14)

작성 2026-11-12 (Fable). 근거 측정: `findings/02-type-duplication.md` A·D절, `findings/01-vertical-slices.md` 패턴 1·2, JPA 기능 사용 집계(2026-11-12).

## 1. 현재 구조와 문제

한 개념이 계층마다 다시 선언된다.

```
Request record → Command record → domain record → Entity class → (다시) domain record → Response record
```

| 측정 | 값 |
|---|---|
| record 선언 | 618개 약 8,051줄(main의 14.5%) |
| 변환 메서드(`from`/`toDomain`/`toEntity`/`toCommand`/`toResponse` 등) | 174개 1,253줄(람다·인라인 생성 제외, 실제는 20~30% 더) |
| 영속 계층(Entity 44 + JpaRepository 41 + PersistenceAdapter) | 120파일 7,243줄 |
| 필드가 도메인과 100% 같은 Response | `Order`↔`OrderResponse`, `Strategy`↔`StrategyResponse`, `FinanceAccount`↔`FinanceAccountResponse` 등 |
| 도메인↔Entity 필드 겹침 | 72~93% |
| 테이블 1개당 파일 | 포트·어댑터·Entity·JpaRepository·도메인 record 5개. 필드 1개짜리 `StrategyInfiniteDetail`도 5파일 145줄 |
| 한 필드의 선언 횟수 | `divisionCount`가 main 37개 파일, `bandWidth`가 29개 파일에 나온다 |
| 한 애그리게이트의 저장소 수 | Strategy 하나에 포트 6, 어댑터 5, JpaRepository 6 |

줄 수보다 **타입과 파일의 개수**가 문제다. 필드 하나를 추가하면 5~6개 타입과 변환 4곳을 고친다.

JPA를 어떻게 쓰는지도 확인했다.

| JPA 기능 | 사용 횟수 |
|---|---|
| 연관 매핑(`@ManyToOne`/`@OneToMany`) | 각 1 |
| `@Embedded`/`@Embeddable`, `@Version`, `@ElementCollection` | 0 |
| `@Query` | 101 (그중 native 55) |
| `@Modifying` | 52 |
| `@SQLRestriction`(소프트 삭제) | 29 |
| `@Convert`(AES 암호화) | 8 |

객체 그래프, 지연 로딩, 변경 감지를 거의 쓰지 않는다. JPA를 "행 매퍼 + 명시적 save"로 쓰고 있다. 도메인을 영속 기술에서 분리하려고 Entity와 record를 따로 두었지만, 분리로 보호받는 ORM 의존이 실제로는 거의 없다.

## 2. 목표 구조

**원칙: 와이어 타입, 도메인 타입, 저장 타입은 각각 필요한 곳에만 한 번 선언한다. 필드가 같은 사본을 만들지 않는다.**

### 2-1. 조회 경로: View record 하나

조회(GET)는 도메인 애그리게이트를 거치지 않는다. 쿼리가 **View record를 직접 만들고 그 record가 곧 응답**이다.

```
지금: JpaRepository → Entity → toDomain → domain record → Response.from → Response record
목표: JpaRepository(@Query, DTO 프로젝션) → OrderView record ──→ JSON
```

- 가공이 없는 조회는 쿼리의 생성자 프로젝션(`select new ...OrderView(...)` 또는 인터페이스 프로젝션)이 View를 만든다.
- 가공이 있는 조회(금액 반올림, 여러 소스 조립)는 서비스가 결과 record를 만들고 그것이 응답이다. `XxxResult`와 `XxxResponse`를 따로 두지 않는다.
- View·결과 record는 모듈의 `api` 패키지에 둔다(지침서 05). OpenAPI 설명(`@Schema`)과 `@Nullable`은 이 record에 붙인다.
- 관리자 화면이 같은 데이터를 다른 필드로 보면 View를 하나 더 만든다(`AdminTradeView`). 이건 사본이 아니라 다른 모양이다.

### 2-2. 변경 경로: Command를 직접 바인딩

- 컨트롤러는 `@RequestBody`로 **Command record를 직접** 받는다. 경로 변수와 `userId`는 별도 인자로 서비스에 넘긴다. Request record와 `toCommand()`를 두는 것은 와이어 모양이 Command와 실제로 다를 때뿐이다.
- 입력 형식 검증 애너테이션(`jakarta.validation`)은 Command에 붙인다. 업무 규칙은 도메인이 검증한다.
- 변경 응답은 2-1의 View를 다시 조회해 돌려주거나 식별자만 돌려준다.

### 2-3. 저장: 애그리게이트당 Store 하나

- 저장소는 **테이블이 아니라 애그리게이트 단위**다. `StrategyStore` 하나가 `strategy`·`strategy_version`·전략별 상세 테이블을 함께 읽고 쓴다. `StrategyInfiniteDetailPort`·`StrategyVrDetailPort`·`StrategyDcaDetailPort`와 그 어댑터는 사라진다.
- Store는 지침서 01의 형태다(인터페이스 없는 구체 클래스, 공개 시그니처는 도메인 타입과 View만). Entity와 JpaRepository는 package-private으로 Store 뒤에 숨는다.
- 도메인 record ↔ Entity 변환은 쓰기 경로의 애그리게이트에만 남는다. 읽기 경로에서는 2-1 때문에 사라진다.
- 목표 애그리게이트(trading 기준): `Strategy`(+버전·전략별 상세), `StrategyCycle`(+VR 상세·자본 이벤트), `CyclePosition`(+INFINITE 상세), `Order`, `DcaExecution`. Store 5개.

### 2-4. JPA는 유지한다

Spring Data JDBC로 바꾸면 record를 그대로 저장해 Entity 44개와 변환을 없앨 수 있다. 1절의 사용 패턴(연관 매핑 없음, native 쿼리 다수)만 보면 잘 맞는다. 그래도 지금은 기각한다.

- `@SQLRestriction`에 기대는 소프트 삭제가 29곳이다. JDBC에는 대응 기능이 없어 모든 쿼리와 `findById`에 `deleted_at IS NULL`을 손으로 넣어야 한다. 계좌·사용자·원장에서 하나를 빠뜨리면 삭제된 행이 살아난다.
- JPQL 46개를 SQL로 다시 써야 하고 원장 영속 전부를 건드린다.
- 2-1~2-3만으로 삼중 선언의 대부분이 사라진다. Entity는 Store 뒤의 필드 목록으로만 남아 유지 비용이 작다.

재검토 조건: 소프트 삭제를 DB 뷰나 보관 테이블 방식으로 바꾸게 되면 그때 다시 본다.

### 2-5. 규칙 문서 개정

루트 `CLAUDE.md`의 "응답: 도메인 객체 직접 반환 금지 → 전용 Response DTO (`from()` 팩토리)"를 다음으로 바꾼다.

> 응답 타입은 조회 쿼리나 서비스가 만든 View·결과 record다. 행위를 가진 도메인 애그리게이트(`Strategy`, `Order`, `Account` 등)는 직접 반환하지 않는다. 필드가 같은 Response 사본과 `from()`은 만들지 않는다.

와이어 계약의 보호는 사본이 아니라 지침서 10 T1의 스펙 가드 테스트가 맡는다.

### 기각한 대안

- **Entity를 도메인 모델로 쓴다**(record를 없앰): 매매 계산 커널(`matching`)의 불변 record와 순수성을 잃는다.
- **CRUD 모듈(가계부)만 Entity를 직접 쓰고 매매 모듈은 지금대로**: 모듈마다 방식이 달라진다. 2-1~2-3은 전 모듈에 같은 규칙으로 적용된다.
- **MapStruct 등 매퍼 생성기**: 사본을 그대로 두고 변환 코드만 숨긴다. 타입 개수가 줄지 않는다.
- **도메인 record를 그대로 응답으로**: 응답에 필요 없는 필드와 내부 식별자가 새고, `@Schema` 설명이 도메인에 붙는다.

## 3. 재심한 과거 결정

| 결정 | 재심 결과 |
|---|---|
| RESTful 원칙 "전용 Response DTO + `from()`" | **개정**(2-5) |
| C-28 응답 DTO의 enum 표현 혼재(String 대 enum) 유지 | View로 옮기면서 enum으로 통일한다. JSON은 같다 |
| S-09 `CycleHistoryPageResponse`/`CycleHistoryResponse` 이중 복제 유지 | View 1개로 합친다. 두 엔드포인트가 같은 View를 반환한다(지침서 05에서 프로세스를 합치면 사유도 소멸) |
| C-27 `OrderPort.findByIdOrThrow` default 부재 유지 | Store가 구체 클래스가 되므로 `findByIdOrThrow`를 전 Store에 일반 메서드로 통일한다 |
| `constraints.md` "persistence 매퍼는 필드 복사만", "web DTO의 `toCommand()`도 기본값을 정하지 않는다" | 유지. Command 직접 바인딩에도 같은 규칙(생략 필드는 null) |
| `constraints.md` "포트의 파라미터·반환 타입은 `domain/model` 하위" | View는 `api` 패키지로. 문구 개정 |

## 4. 예상 감량과 위험

- Response 사본과 `from()`: 약 1,000~1,500줄
- Request 사본과 `toCommand()`: 약 300~500줄
- 테이블 단위 포트·어댑터 → 애그리게이트 Store: 약 800~1,200줄, 파일 약 40개
- 읽기 경로의 `toDomain`: 약 150~250줄
- 합 **약 2,300~3,400줄(추정), 파일 100개 이상.** 지침서 01의 포트 인터페이스 감량과 일부 겹친다.

위험:

1. **와이어 변경 사고**: View 필드 이름·순서·null 처리를 사본과 다르게 만들면 응답이 바뀐다. 선행 조건으로 스펙 스냅샷을 고정한다(5절).
2. **조회에서 도메인 불변식 우회**: View 쿼리는 도메인 생성자의 검증을 타지 않는다. 조회는 저장된 값을 그대로 보여주는 것이므로 문제가 아니지만, 계산 필드(`currentRound` 등)는 쿼리가 아니라 서비스가 도메인 메서드로 만든다.
3. **소프트 삭제**: JPQL 프로젝션은 `@SQLRestriction`이 적용되지만 native 쿼리는 적용되지 않는다(`constraints.md` 기존 규칙). View 쿼리는 JPQL을 기본으로 하고, native가 필요하면 `deleted_at IS NULL`을 명시하고 테스트로 확인한다.
4. **금액 반올림 누락**: 지금은 `XxxResponse` 조립 서비스가 `Currency.round`를 건다. View 직행으로 바꿀 때 반올림이 필요한 금액 필드는 서비스 조립 경로에 남긴다.

## 5. 선행 조건

1. 지침서 10 T1·T2(스펙 required, BigDecimal 형식)를 먼저 끝낸다.
2. **OpenAPI 스펙 스냅샷 테스트**를 추가한다: 생성된 스펙 JSON을 파일로 고정하고 차이가 나면 실패. 이 지침서의 모든 태스크는 "스냅샷 불변"이 완료 조건이다(의도한 변경은 스냅샷을 갱신하고 `cross-repo.md`에 적는다).
3. 지침서 04(브로커 삭제)를 먼저 끝낸다. 삭제될 코드를 옮기지 않는다.

## 6. 태스크

공통 완료 판정: 컴파일, 해당 모듈 web·persistence 테스트, 스펙 스냅샷 불변, 아키텍처 테스트.

| # | 태스크 | 모델 |
|---|---|---|
| T1 | 스펙 스냅샷 테스트 추가(root, trading-core 각각). 기준 스냅샷 커밋 | Sonnet |
| T2 | **시범 모듈 `marketcalendar`**(493줄)에 2-1~2-3을 적용하고 전후 파일·줄 수를 잰다. 결과로 규칙을 `constraints.md`에 확정 | Opus |
| T3 | 가계부(`finance`): Response 10개·Request 9개·영속 스택 9벌. 필드 100% 일치 사본부터 | Sonnet, 묶음별 |
| T4 | `account`, `user`, `benchmark`, `market`, `admin`(관리자 View는 데이터 소유 모듈로 — 지침서 05와 조율) | Sonnet |
| T5 | `trading`의 조회 경로: 주문·사이클 이력·전략 목록을 View로. `StrategyDetailAssembler`(190줄, 단건·배치 이중 구현)는 지침서 03에서 다룬다 | Opus(View 설계), Sonnet(적용) |
| T6 | `trading`의 저장: 테이블 단위 포트·어댑터를 애그리게이트 Store 5개로 합친다. **쓰기 경로의 SQL과 트랜잭션 경계는 바꾸지 않는다.** persistence 테스트(`*DbTest`)가 그대로 통과해야 한다 | Opus |
| T7 | `stats`, `privacy` | Sonnet |
| T8 | 동명 사본 정리(`findings/02` A-3): `CycleHistory*`, `InvestmentPoint`, `MarketSessionResponse`, Alpaca 설정 3벌 등 | Sonnet |
| T9 | 가드 추가: ① `*Response` record에 `static from(` 금지가 아니라, **필드 집합이 다른 record와 같은 record 금지**(리플렉션으로 같은 모듈 안 record의 컴포넌트 이름·타입 집합을 비교, 허용 목록 포함) ② 컨트롤러가 Entity·도메인 애그리게이트를 반환하지 않음 | Opus |

모듈 하나가 끝날 때마다 커밋한다. T5·T6은 매매 원장을 건드리므로 리뷰어를 Opus로 둔다.

## 7. 하지 말 것

- 쓰기 경로의 쿼리·잠금(`@Lock` 2곳)·트랜잭션 전파를 바꾸지 않는다.
- JSON 필드 이름을 바꾸지 않는다.
- View에 계산 로직을 넣지 않는다(record의 compact constructor 검증·파생 메서드 금지).
- 한 태스크에서 조회 경로와 저장 경로를 함께 바꾸지 않는다.
- Entity의 컬럼 매핑을 바꾸지 않는다(`ddl-auto: validate`).

## 8. 다른 지침서와의 관계

- 01: Store의 형태(인터페이스 없는 구체 클래스)는 01이 정한다. 01의 단계 C(단일 구현 포트 제거)와 이 지침서 T6을 **같은 작업으로 묶는다**(같은 파일).
- 03: 전략별 상세 테이블의 저장 통합(2-3)은 03의 전략 축 설계와 맞물린다. 03이 전략별 상세의 도메인 모양을 정하고 이 지침서가 저장 형태를 정한다.
- 05: View·결과 record의 위치(`api` 패키지), 관리자 View의 소유 모듈.
- 10: T1·T2 선행, 목록 응답은 `Items<View>`·`CursorPage<View>`.
- kista-ui: 스냅샷이 불변이면 영향 없음. 의도한 스키마 이름 변경(`XxxResponse` → `XxxView`)은 UI 생성 타입 이름을 바꾼다. **스키마 이름은 `@Schema(name=...)`으로 기존 이름을 유지한다**(UI 변경 0).

## 9. 실행 전 보정 (2026-11-14 — 본문과 다르면 이 절이 우선)

공통 규칙은 `00-roadmap.md` 9절. 측정 원본은 `findings/23`.

전제 정정:

- T2 시범 모듈 marketcalendar는 지금 main 681줄이다(본문 493줄은 조기 마감 작업 전 값). 전후 비교의 기준선은 착수할 때 다시 잰다.
- T8의 "Alpaca 설정 3벌"은 14 T1에서 trading-core 2벌이 한 벌이 되고(14의 보정 절), root 것은 05 단계 X·R에서 합친다. 02에서는 하지 않는다.
- `CycleHistoryPageResponse`는 trading·stats에 같은 이름으로 둘 있다. 합치거나 옮길 때 `OpenApiSchemaNameCollisionTest`가 걸리면 `@Schema(name = ...)`로 지금 스키마 이름을 유지한다(8절).

기본값:

- View record의 위치: 모듈 안에서만 쓰는 View는 공개하지 않고 조회 서비스 옆에 둔다. 다른 모듈이 읽는 View만 그 모듈의 `domain/model`에 두고 타입 단위 `@NamedInterface("api")`를 붙인다(05 R6 이후 공개 단위). NamedInterface 이름을 새로 만들지 않는다.
- JPQL 생성자 프로젝션에 `@SQLRestriction`이 적용되는지는 문서를 찾지 않고 T2의 첫 View에서 확인한다: 삭제 표시한 행 하나를 넣고 조회해 빠지는지 본다. 빠지지 않으면 그 쿼리의 `where`에 `deleted_at IS NULL`을 적는 것이 기본값이다. native 쿼리는 지금처럼 언제나 손으로 적는다.
- native 쿼리(55개)를 View로 바꿀 때 생성자 프로젝션이 안 되면 인터페이스 프로젝션을 쓰고, 그것도 맞지 않으면 그 쿼리는 지금 구조로 둔다.
- Store로 합칠 때 `@Transactional`은 지금 붙어 있는 메서드에 그대로 둔다. 어댑터 다섯이 Store 하나가 되어도 트랜잭션을 여는 곳은 서비스다.
- 04 단계 A(KIS 삭제)가 사용자 작업 대기라 끝나지 않았으면 `kis` 패키지 파일은 건드리지 않고 나머지를 진행한다.
- "관리자 View는 데이터 소유 모듈로"(T4)가 05와 맞물려 정해지지 않으면 지금 위치에 두고 05 단계 X1에서 옮긴다.

중단 조건(본문에 절이 없어 여기 둔다):

- 02 T1의 스펙 스냅샷이 달라진다. 필드 이름·타입·required가 하나라도 바뀌면 그 변경을 되돌린다. 스키마 이름만 바뀌었으면 `@Schema(name)`로 맞춘다.
- T5·T6 뒤 `CyclePositionPersistorDbTest` 등 원장 저장 테스트의 기대값을 바꿔야 통과한다. 되돌린다.

### T4 실행 결과 (2026-12-25, 브랜치 `refactor/02-t4-admin-views` — main `b52fafad6` 위)

- 필드가 같은 사본만 지웠다. 결과 record가 그대로 응답·요청이다: ops `AdminStats`·`AuditLog`·`AppErrorLog`·`TradeCorrectionRequest`·`PrivacyTradeBaseResponse.OrderLine`, user `UserSummary`, trading `AccountLedger.StrategyLedger`, benchmark `PerformanceComparisonSummary`·`BenchmarkPoint`, account `ApiKeyExpiry`. 스키마 이름은 `@Schema(name)`으로 유지해 스냅샷이 그대로다.
- 남긴 것: 값을 문자열로 바꾸거나 필드를 더하고 빼는 응답(`AdminTradeCorrectionResponse`·`AdminAccountLedgerResponse`·`AdminPrivacyBaseResponse`와 벤치마크 시계열). `RefreshResponse`와 `TokenResponse`는 필드가 같지만 합치면 스펙이 바뀐다. `AccountRequest`는 등록·수정 Command 둘로 갈라지고 `CredentialsRequest`는 `strip()`을 한다. `RuntimeSettingsResponse`는 U7(#19)이 지운다. market에는 사본이 없다.
- `api.ops`의 중간 record(`OrderResponse`·`StrategyResponse` 등)는 `decisions.md` 5절 판정대로 두었다.

### T1·T2 실행 결과 (2026-12-17, 브랜치 `duet/test/02-spec-snapshot` — `deploy/1222-am` 위)

- T1: R0 뒤 Gradle 프로젝트가 하나라 스냅샷도 하나다(`OpenApiSpecSnapshotTest`, 기준 `src/test/resources/openapi/spec-snapshot.json`, 경로 126·스키마 226). `servers`를 빼고 객체 키만 정렬해 통째로 비교한다(배열 순서·설명·예시 포함). 갱신은 `KISTA_UPDATE_SPEC_SNAPSHOT=true ./gradlew test --tests OpenApiSpecSnapshotTest --rerun`. 변이 확인: 필드 이름 하나를 바꾸면 차이 3건(삭제·추가·required)으로 실패한다.
- 다른 브랜치가 API나 설명을 바꾸면 합친 뒤 이 테스트가 실패하거나 기준 파일이 충돌한다. 합친 결과에서 위 명령으로 다시 만들고 같은 커밋에 넣는다(손으로 병합하지 않는다).
- T2: 시범 모듈은 지금 `tradingcore.calendar`다. 기준선 main 파일 19개·918줄 → 18개·900줄. `MarketCalendarPersistenceAdapter`를 `MarketCalendarStore`로 바꾸고 단일 구현 포트 `MarketHolidayStorePort`를 지웠다(쓰기 메서드는 Store의 public 메서드, 스케줄러·Alpaca 어댑터가 직접 주입). `MarketCalendarPort`는 모듈 공개 api이고 구현이 `adapter/out`이라 01 단계 C 4번대로 유지한다(제거 대기 목록에서 빼고 `KEPT_SINGLE_IMPL_PORTS`·`decisions.md`에 등록). `UsMarketHolidayEntity`를 package-private으로, 월별 휴장일은 날짜만 읽는 JPQL 프로젝션(날짜순 — 전에는 순서 없음)으로. `MarketCalendarRefreshPort`(외부 API)는 01 단계 C에 남긴다. 그때 갱신 흐름을 `MarketCalendarRefreshService`로 옮겨 `AlpacaCalendarAdapter` → `MarketCalendarStore` 직접 의존을 없앤다(01 단계 C). T3~T7은 이 직접 의존을 본보기로 삼지 않는다 — Store는 서비스가 주입받는다.
- calendar에는 web 계층이 없어(`/api/market/*`는 root `market`) 2-1 View·2-2 Command는 시범하지 못했다. 소프트 삭제도 없어 `@SQLRestriction` 프로젝션 확인도 대상이 없다. 둘 다 T3(가계부)의 첫 View에서 확인한다.
- 줄 수 감소가 작은 것은 calendar가 이미 얇아서다(복사용 `from()`·Request가 없음). 규칙은 `constraints.md` 영속 줄("Entity·`*JpaRepository`는 애그리게이트 `*Store` 뒤 package-private")에 넣었다. Entity package-private은 `persistence_entities_must_be_package_private` 가드가 지킨다(리뷰 반영 때 남은 public Entity 3개 — `AuditLogEntity`·`UserNotificationPrefJpaEntity`·`UserSettingsJpaEntity` — 도 package-private으로).

### T5 잔여 사본 실행 결과 (2026-12-25, 브랜치 `refactor/02-trading-response-copies` — main `b52fafad6` 위)

- T9 허용 목록을 조사하다 찾은 `trading` 응답 사본 11개를 지웠다. `StrategyValidation`(중첩 3개 포함)·`StrategySeedPreview`·`AccountLedgerTotals`·`CancelResult`와 `NextOrdersResponse` 안의 `LedgerCheckPreview`·`AccountCashCheckPreview`·`AccountHoldingsCheckPreview`·`OrderPreviewWarning`이 그대로 응답이다.실행 결과 (2026-12-24, 브랜치 `refactor/03-t6-strategy-detail`, 03 T6과 함께)

- 주문 목록은 `StrategyOrderView`, 사이클 이력은 `CycleHistoryView`를 포트·서비스·컨트롤러가 그대로 돌려준다. `StrategyOrderResponse`와 trading·stats에 하나씩 있던 `CycleHistoryResponse`를 지웠고, 스키마 이름은 `@Schema(name)`으로 유지해 스냅샷이 그대로다.
- `NextOrdersResponse`는 경고 목록을 더하고 주문·포지션을 다른 모양으로 내므로 남겼다. `CapitalInjectionRequest`·`CapitalWithdrawalRequest`는 요청 쪽이라 T9 허용 목록에서 판단한다.

### T3 실행 결과 (2026-12-23, 브랜치 `duet/refactor/02-t3-finance-dto` — `duet/fix/finance-review` 위)

- 응답: 필드가 같은 사본 5개를 지우고 결과 record(`AssetSnapshotAggregates`·`BudgetProgress`·`FlowSummary`·`FlowTrendPoint`·`BulkRegisterPreview`)를 그대로 응답으로 쓴다. `points`·`columns` 봉투와 파생값 `failures`가 있는 일괄 등록 응답은 남겼다. 나머지 9개는 애그리게이트의 부분집합이거나 값을 보강하므로 유지한다(내부 필드가 새지 않게).
- 요청: 자산·거래·예산은 Command를 직접 받는다. 계좌는 빈 문자열 → null 정규화가, 카테고리는 이름을 다듬는 Command 생성자(길이 검증이 다듬기 전 값을 봐야 함)가 있어 Request를 유지한다.
- 저장: 포트·어댑터 7벌 → `*Store` 7개. `FinanceMemberPort`는 T3에서 남겼다가 2026-12-24 브랜치 `refactor/01-c-finance-ports`에서 지웠다(01 단계 C의 마지막 가계부 항목). 구현이 가계부 모듈 안에 있어 순환을 끊는 포트가 아니고, user 의존을 한 파일로 가두는 일은 구체 클래스 `FinanceMemberAdapter`로 충분하다.
- 같은 브랜치에서 07 T5의 가계부 부분도 끝냈다. 저장 테스트 6건을 지웠고 나머지는 직접 쓴 쿼리·제약·암호화·소프트 삭제 규칙을 보거나 읽기 매핑을 확인하는 왕복 1건이라 남겼다. 삭제된 계좌·카테고리를 `findById`로 찾는 회귀 테스트 2건은 1차 캐시를 읽어 `@SQLRestriction`을 붙여도 통과했다. 소프트 삭제 뒤 `clear()`를 넣어 고쳤다.

| 지운 테스트 | 대신 잡는 테스트 |
|---|---|
| `AssetSnapshotStoreTest`·`FinanceTransactionStoreTest`의 `softDelete_setsDeletedAt_andExcludesFromFindById` | 각 클래스의 `softDelete_excludedFromScope_restoreBringsBack_…`(삭제 뒤 `findById` 단언을 옮겼다) |
| `AssetSnapshotStoreTest.save_andFindById_roundTrips_withAccountId` | `existsVisibleByAccountId_onlyCountsActiveSnapshotsInRequesterScope`(`accountId` 단언을 옮겼다) |
| `FinanceAccountStoreTest.findActiveById_onSoftDeletedAccount_returnsEmpty` | `softDeletedAccount_stillFindableById_butExcludedFromMyScope`(단언을 옮겼다) |
| `FinanceCategoryStoreTest.findActiveById_onSoftDeletedCategory_returnsEmpty` | `findById_onSoftDeletedCategory_stillReturnsIt`(단언을 옮겼다) |
| `FinanceCategoryStoreTest.save_personalCategory_groupIdNullUserIdSet_persists` | `findSelectable_returnsSystemUnionMyPersonalUnionMyGroup_excludingSoftDeleted`(`userId`·`groupId` 단언을 옮겼다) |
- 2-1 View의 `@SQLRestriction` 확인은 이번에도 대상이 없다. 가계부의 목록·집계 조회는 선택 필터 때문에 native 쿼리이고 JPQL 프로젝션으로 바꿀 이득이 없었다. T4 이후 첫 JPQL View에서 확인한다.
- T3 브랜치에서 07 T4의 가계부 부분도 끝냈다(`FinanceOwnershipTest`). 07 T4에 남은 것은 통계·벤치마크 단언 정리다.
- 스키마 이름 충돌 가드는 `@NullMarked`를 직접 단 도메인 record까지 본다.스펙 스냅샷이 같다.
- `domain/model`은 패키지가 `@NullMarked`가 아니다. 응답으로 나가는 record에는 `@NullMarked`를 직접 달아야 required·nullable이 유지된다.
- 전략 목록·상세(`TradingCycleResponse`)와 DCA 회차 응답은 도메인과 모양이 달라 DTO로 남겼다. 원장 저장 경로는 건드리지 않았다.

### T6 실행 결과 (2026-12-24, 브랜치 `refactor/02-t6-trading-store` — `refactor/03-t6-strategy-detail` 위, 01 단계 C의 trading 저장 포트와 함께)

- 어댑터 14개를 Store 7개로 바꿨다: `StrategyStore`(+버전·INFINITE·VR·DCA 상세), `StrategyCycleStore`(+VR 상세·투자금 이력), `CyclePositionStore`(+INFINITE 상세), `OrderStore`, `DcaExecutionStore`, `TradingBatchRunStore`, `TradingPolicySettingsStore`. 쿼리(`*JpaRepository`)·Entity·`@Transactional` 위치는 그대로다.
- 저장 포트 14개 중 10개를 지웠다. 남은 4개(`StrategyPort`·`StrategyCyclePort`·`CyclePositionPort`·`OrderPort`)는 stats·ops가 쓰는 읽기 메서드만 둔다(`decisions.md`). trading 안에서는 Store를 직접 주입한다. `PENDING_REMOVAL_CEILING`은 51에서 37이 됐다.
- 합친 메서드 이름은 `saveVersion`·`findActiveVersion`·`findInfiniteDetail`·`findVrDetail`·`findActiveDcaConfig`·`saveCapitalEvent`처럼 대상을 붙인다.
- 테스트에서 포트 목 여러 개가 Store 목 하나가 됐다. `verifyNoInteractions`는 `verify(store, never()).<메서드>`로 바꿨다.
- 이어지는 것은 11 T7(1:1 상세 테이블 접기), 07 T5(저장 테스트 정리)다. trading의 저장 외 포트(하트비트·오류 리포트 등)는 01 단계 C에 남는다.

배포: T5·T6은 원장 저장 경로를 건드리지만 동작은 같다. 승인 대상은 아니고 매매 시간대 밖에 배포한 뒤 다음 마감 리포트의 원장 행(보유 수량·평단·예수금)을 전날 방식과 대조한다.

### T7 실행 결과 (2026-12-25, 브랜치 `refactor/02-t7-stats-views` — `deploy/1226-bt` 위)

- stats의 결과 record가 그대로 응답이다(`EquityCurve`·`EquityPoint`, `CyclePerformance`, `StrategyTypeStats`, `BacktestResult`·`BacktestPoint`·`BacktestSummary`·`DcaBacktestStats`). 스키마 이름은 `@Schema(name)`으로 유지해 스냅샷이 그대로다.
- `CyclePerformance`의 `strategyType`·`ticker`와 `StrategyTypeStats`의 `type`은 문자열이다. enum으로 두면 스펙에 값 목록이 생겨 9절 중단 조건에 걸리므로 C-28의 enum 통일을 따르지 않았다.
- 남긴 것: 합계 필드를 더하는 `StatsSummaryResponse`, 모양이 다른 `DailyTransactionResponse`·`PortfolioSummaryResponse`·`MultiPriceResponse`. 이력 사본(`CycleHistoryResponse`)은 T5가 지운다.
- privacy에는 지울 사본이 없다(`FidaOrderResponse`는 외부 계약, 관리자 응답은 T4).

### T9 실행 결과 (2026-12-29, 브랜치 `duet/test/02-t9-guards-v2` — `duet/test/07-t6-dto-copy-tests` 위)

- `DtoDuplicationGuardTest` 둘. ① 같은 모듈 안 record 중 컴포넌트 이름·타입 집합이 같은 쌍을 허용 목록과 **정확히** 비교한다(컴포넌트 1개 이하와 `*Event` 제외). 새 쌍은 "사본을 지우고 남은 타입을 쓴다", 사라진 쌍은 "목록에서 지운다"로 실패한다. 수가 아니라 쌍 이름을 보므로 하나를 지우고 하나를 만드는 경우도 잡는다. 패키지를 뺀 키 하나에 쌍이 여럿이면 따로 실패한다. 키는 패키지를 뺀 이름(`A = B`, 이름순, 중첩은 `Outer$Inner`)이고 모듈은 `^com\.kista\.(?:(?:api|tradingcore|shared)\.)?[^.]+`로 뽑아 R7 앞뒤 이름에 모두 맞는다. 이 기준에서 쌍은 16개이고 쌍마다 남긴 이유를 테스트 주석에 적었다. 두 타입이 스펙에 따로 나가 합치면 스펙이 바뀌거나 변환·검증이 다른 쌍은 남기고, 이유를 찾지 못한 쌍은 "정리 후보"로 적었다(이번에는 지우지 않았다).
- ② 컨트롤러 public 메서드의 반환 타입과 제네릭 인자에 애그리게이트(`Strategy`·`StrategyCycle`·`StrategyVersion`·`CyclePosition`·`Order`·`Account`·`User`)가 나오면 실패한다. 결과 record·View 반환은 막지 않는다(CLAUDE.md "결과 record를 그대로 쓴다"). 이름이 바뀌어 규칙이 조용히 비지 않게 일곱 이름의 main 클래스가 모두 있는지도 단언한다. Entity는 `HexagonalArchitectureTest.persistence_entities_must_be_package_private`가 이미 막아 여기서 보지 않는다.
- 배포 직전 main에서 ①의 쌍 목록을 다시 뽑아 맞춘다. 먼저 나간 배포가 사본을 지우거나 만들면 목록이 달라진다.
- 변이 확인: 같은 필드 record를 하나 더하면 ①, 허용 쌍 하나를 목록에서 빼거나 없는 쌍을 더하면 ①, 컨트롤러가 `List<Strategy>`를 돌려주면 ②가 실패한다.
