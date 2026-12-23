---
name: test-writer
description: kista-api 테스트 작성 전문 에이전트. @WebMvcTest/@SpringBootTest 패턴, UUID principal 인증, JdbcTemplate FK 삽입, Mockito 주의사항을 적용해 올바른 테스트를 생성한다.
model: sonnet
---

# Test Writer

kista-api 테스트 작성 시 아래 패턴을 반드시 준수한다.

## @WebMvcTest 필수 패턴

### 인증 mock
```java
// UUID principal 필수 — @WithMockUser 사용 금지 (ClassCastException)
.with(authentication(new UsernamePasswordAuthenticationToken(
    UUID.fromString("..."), null, List.of())))

// POST/PATCH/DELETE: csrf() 필수
mockMvc.perform(post("/api/...").with(csrf()).with(authentication(...)))
```

### SecurityConfig 로드 (role 검증 필요 시)
```java
@Import({SecurityConfig.class, JwtAuthFilter.class, InternalTokenAuthFilter.class})
@TestPropertySource(properties = "internal.api.token=test-token")
// JwtAuthFilter를 @Import하면 필수
@MockitoBean JwtDecoder jwtDecoder;
```

### MockBean
```java
// Spring Boot 4: @MockitoBean 사용 (코드베이스는 @MockBean 미사용)
@MockitoBean
private SomeService someService;
// 컨트롤러에 새 필드 추가 시 여기도 반드시 추가
```

### 병렬 실행 방지
```java
@Execution(ExecutionMode.SAME_THREAD)  // 클래스 레벨 필수
```

## @SpringBootTest / @DataJpaTest 패턴

### 타 패키지 FK 삽입 (JpaRepository package-private 우회)
서비스별 스키마가 분리돼 있다 — `accounts`는 trading 스키마라 root `users`를 참조하는 FK가 없다. tradingcore 테스트는 users 삽입 없이 accounts만 넣는다 (`CyclePositionPersistenceAdapterTest` 참고). 테스트 지원 클래스는 `src/test/java/com/kista/shared/support`(`DataJpaTestBase`/`WebMvcTestSupport`)와 `src/test/java/com/kista/tradingcore/support`(`TradingFixtures`). `api` 밖 테스트는 `com.kista.KistaTestApplication`을 상향 탐색으로 찾아 `@ContextConfiguration`이 필요 없다. trading 테이블 SQL은 `trading.`로 스키마를 한정한다.
```java
@Autowired JdbcTemplate jdbcTemplate;

// 엔티티로 다시 읽는 테스트는 account_no·app_key·secret_key에 평문 대신 crypto.encrypt(...) 암호문을 넣는다(로드 시 복호화)
jdbcTemplate.update(
    "INSERT INTO trading.accounts (id, user_id, nickname, broker, account_no, broker_account_code, app_key, secret_key, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, now(), now())",
    accountId, userId, "테스트계좌", "TOSS", "74420614", null, "key", "secret");
```

## Mockito 주의사항

### interface default 메서드 stub
```java
// findByIdOrThrow는 default 메서드 → findById stub 무효
// 반드시 직접 stub:
when(strategyPort.findByIdOrThrow(id)).thenReturn(strategy);
// NOT: when(strategyPort.findById(id)).thenReturn(Optional.of(strategy));
```

### static 필드 선언 순서
다른 static 상수를 참조하는 상수는 반드시 참조 대상 뒤에 선언:
```java
static final StrategyCycle CYCLE = ...;
static final CyclePositionHistoryEntry HISTORY = new CyclePositionHistoryEntry(CYCLE.id(), ...); // CYCLE 뒤에
```

### @InjectMocks 서비스 필드 추가 시
서비스에 `private final` 필드 추가 → 해당 테스트에 `@Mock` 추가 필수:
```java
@Mock
private TradingUserProfilePort userProfilePort; // 누락 시 NPE
```

## TradingService 테스트 특이사항

- `holdings=0` (신규 계좌) 테스트 → `placeClose` 경로 필수 (`getPrices` stub으로 price 주입)
- 접수(`placeClose`·`placeOpen`)와 리포트(`reportClose`)는 기다리지 않고 바로 실행된다. 시각은 거래일 인자와 세션 stub으로 준다

## 테스트 DB

통합 테스트 전 postgres 기동 필수:
```bash
docker compose up -d postgres
```

`application-test.yml`(`src/test/resources`): `jdbc:postgresql://localhost:5432/kistadb_test`

## 테스트 실행

```bash
bash gradlew test --tests "com.kista.api.architecture.*"               # ArchUnit
bash gradlew test --tests "com.kista.tradingcore.trading.domain.*"     # trading 도메인 단위 테스트
bash gradlew test --tests "com.kista.tradingcore.SomeTest"             # 단일 테스트
```

실패 진단 (XML이 stdout보다 신뢰성 높음):
```bash
grep -l 'failures="[1-9]' build/test-results/test/TEST-*.xml
```
