## 테스트

### 무엇을 어디서 검증하나
- **규칙**(도메인·커널): 협력자 없이 입력 → 출력의 모든 경우를 `@ParameterizedTest` 표로. 표 하나에 규칙 하나
- **흐름**(서비스): 외부 경계만 mock. 호출·저장·발행 조건, 실패 격리, 안전에 걸린 순서. 규칙은 대표 1건만, 반복 stub은 파일 안 `given*` 헬퍼로
- **저장**(Store): 직접 쓴 쿼리, 제약, soft delete, 암호화, 잠금, cascade. 필드 왕복은 Store당 1건까지
- **계약**(컨트롤러): 바인딩, 검증 400 1건, 응답 JSON. 라우트별 401/403은 `SecurityRouteTableTest`, 토큰 상태는 `RootSecurityPolicyTest`, 예외 → 상태·`code`는 `ExceptionResponseTableTest`에만
- 지울 때는 대신 잡는 테스트를 커밋 본문에 적고 변이로 확인한다. 주문 안전·원장·상태 전이·보안의 단언·`verify`는 지우지 않는다. `@Disabled` 금지

### 네이밍·구성
- 단위 `*Test`, 통합 `*IT`. Docker가 필요하면 `@Tag("integration")`(`./gradlew integration`)
- 스펙 전체를 `OpenApiSpecSnapshotTest`가 비교한다. API·설명을 바꾸면 같은 커밋에 갱신(방법: 실패 메시지)
- 지원 코드: `src/test`의 `DataJpaTestBase`/`WebMvcTestSupport`/`FixedClockTestConfig`/`application-test.yml`(`com.kista.shared.support`), `DomainFixtures`(User), `TradingFixtures`·`StubBrokerApiException`(`tradingcore.support` — broker 밖에서 외부 API 실패 재현용, 벤더 타입 금지). `Strategy`·`StrategyCycle`·`CyclePosition`·`Order`·`Account`는 `TradingFixtures` 빌더(`aStrategy()` 등)로만 만든다 — 기본값은 빌더 필드 주석(가드: `TestFixtureConstructorTest`, 도메인 모델 패키지 테스트는 예외)
- 슬라이스 테스트(`@DataJpaTest`/`@WebMvcTest`)는 상향 탐색으로 앱 클래스(`com.kista.api` 밖은 `com.kista.KistaTestApplication`)를 찾으므로 `@ContextConfiguration`을 쓰지 않는다. 테스트 SQL의 trading 테이블은 `trading.`·`trading_ref.`로 한정한다(`flyway.md`)
- 테스트에서 `@Scheduled`·`ApplicationReadyEvent` 작업과 텔레그램 전송은 실행되지 않는다(`LiveCallBlocker`, 빈은 등록). 작업은 직접 부른다
- `@WebMvcTest`는 `JwtAuthFilter`/`InternalTokenAuthFilter`가 필요하면 `@Import`하고, 보안이 필요 없는 자체 `@EnableAutoConfiguration` 테스트는 `PlatformAutoConfiguration`을 exclude한다(예: `HousingBenchmarkApiDocsTest`)
- 고정 KST 시계: `DataJpaTestBase`에 들어 있고, `@WebMvcTest`는 `@Import(FixedClockTestConfig.class)`
- 매매 테스트 패턴 → `modules/tradingcore/trading-testing.md`, 매칭 커널 → `modules/tradingcore/matching.md` "테스트 패턴"

### @WebMvcTest + Spring Security
- 슬라이스는 커스텀 `SecurityConfig` 대신 Boot 기본 Security가 적용된다. POST는 `.with(csrf())` 필수(없으면 403)
- **`@WithMockUser` 금지**(principal은 `UUID`). `.with(authentication(userToken(uuid)))`, 관리자는 `adminToken`(`WebMvcTestSupport`)
- `JwtAuthFilter`를 `@Import`하면 `@MockitoBean JwtDecoder jwtDecoder` 필수. 역할 검사는 `SecurityConfig`도 `@Import`해야 돈다(없으면 200)

### Mockito 주의
- 포트의 default 메서드도 mock이 덮으므로 그 메서드 자체를 stub한다(안 하면 NPE)
- `@WebMvcTest`와 `DataJpaTestBase` 상속 테스트는 `@Execution(ExecutionMode.SAME_THREAD)` 필수(병렬 시 mock 오염, `Cannot start new transaction`)

### 테스트 DB
docker-compose 로컬 PostgreSQL(`localhost:5432/kistadb_test`)에 직접 연결한다(`docker compose up -d postgres` 선행). `integration` 태스크(`*IT`, 행을 커밋하고 teardown으로 지움)는 `kistadb_it` 별도 DB(최초 1회 생성 → `local-dev.md`). 실제 증권사 API 통합 테스트(`*LiveIT`)는 실전계좌로 돈다. 저장 테스트는 `DataJpaTestBase`를 상속한다.
- `*JpaRepository`는 package-private이라 FK 선행 행은 `@Autowired JdbcTemplate`으로 삽입하고 `@Transactional` 롤백을 쓴다. `users`는 root `public`이라 api 테스트에서만, tradingcore 테스트는 `accounts`부터 삽입한다(`accounts.user_id`에 FK 없음). 순서는 `OrderPersistenceAdapterDbTest`·`UserSettingsPersistenceAdapterIT` 참고

### JPA·record
- UUID PK 엔티티를 저장할 때 도메인 모델 `id`는 반드시 `null`(non-null이면 `merge()` → `StaleObjectStateException`)
- 벌크 UPDATE·soft delete 뒤 다시 읽는 단언은 먼저 `entityManager.clear()`를 부른다. 안 하면 1차 캐시를 읽어 헛돈다
- `@Transactional` 테스트에서 `insertable=false, updatable=false` 필드(예: `createdAt`)는 DB DEFAULT가 1차 캐시에 반영되지 않아 `isNotNull()` 단언 금지
- record 필드 변경 영향은 `compileTestJava`로 본다
