# 지침서 07. 테스트 전략 — 규칙이 사는 층에서 한 번만 검증한다

> **실행 세션은 먼저 맨 끝의 9절 "실행 전 보정"과 `00-roadmap.md` 9절(공통 규칙)을 읽는다.** 본문과 다르면 그쪽이 우선한다. (2026-11-14)

작성 2026-11-12 (Fable). 근거 측정: `findings/04-test-bloat.md`(정적 집계, 테스트 미실행), `findings/05-frozen-decisions.md` S-50·S-51·C-47. 이 지침서는 지침서 01·02·03·06의 구조 변경이 끝난 모듈부터 적용한다.

## 0. 먼저 알아둘 한계

- 테스트는 480파일 76,693줄, `@Test` 3,728개다. main(약 55,500줄)의 1.4배다.
- **테스트만 손대서 줄일 수 있는 양은 5~8%(약 4,000~6,000줄)가 한계다.** 보호군(공식·원장·주문 안전·상태 전이·보안·아키텍처)이 약 22,000줄이고, 계층 간 의미 중복은 10~20%뿐이다.
- 더 큰 감량은 main이 줄면서 따라온다. KIS·업비트 삭제(04), 경계 코드 제거(05 단계 X), 스케줄러 통합(06), 인터페이스 제거(01)는 대응 테스트를 함께 지운다. 이 지침서는 그 뒤에 남는 테스트의 **모양**을 정한다.
- 따라서 목표는 줄 수가 아니라 다음 둘이다: 규칙 하나를 바꿀 때 고치는 테스트가 한 곳인 것, 단언 한 줄에 붙는 준비 코드가 짧은 것.

## 1. 현재 구조와 문제

1. **규칙이 mock 서비스 층에서 검증된다.** `StrategyServiceTest`(3,098줄, 150개)의 `register_*` 약 80개는 등록 정책(VR 램프·시드·부트스트랩·DCA·티커 규칙)을 검증하는데, 그 규칙을 가진 `domain/creation`의 테스트는 12개뿐이다. 서비스 테스트는 포트 20여 개를 mock하고 첫 테스트까지 338줄, `when(` 425회다. 단언 1개에 stub 약 20줄이 붙는다.
2. **준비 코드가 복제돼 있다.** `new Strategy(` 207회, `new Account(` 63회가 `TradingFixtures`를 우회한다. 이름이 같은 private 헬퍼(`strategy` 11곳, `account` 10곳, `order` 9곳…)가 파일마다 있다.
3. **WebMvc 슬라이스의 62%(241개, 2,349줄)가 응답 본문을 보지 않는다.** 그중 147개는 401/403/400/404 상태만 단언한다. 그런데 `@WebMvcTest`는 커스텀 `SecurityConfig`를 로드하지 않고 Boot 기본 Security로 돈다(`testing.md`). 엔드포인트별 401/403 테스트는 운영 보안 정책이 아니라 테스트 슬라이스의 기본 동작을 검증하고 있다.
4. **소유권·4xx 매트릭스가 모듈마다 반복된다.** Finance 서비스 5개에 `SecurityException` 단언 74회.
5. **왕복만 확인하는 영속 테스트.** DataJpa 44파일 6,185줄 중 단순 save/find 왕복이 섞여 있다. 스키마 일치는 `ddl-auto: validate`가 이미 본다.
6. **순수 배선 테스트** 약 25~30파일 2,500~3,500줄(추정): 위임만 하는 내부 컨트롤러·notifier·DTO `from()`.
7. `TradingServiceTest`(2,418줄, `when(` 407, `verify` 222 대 `assertThat` 6). 호출 순서가 곧 안전 속성이라 배선 테스트가 아니지만, 시나리오마다 같은 stub 묶음을 다시 쓴다.

## 2. 목표 구조

### 2-1. 테스트 종류는 넷, 각자 맡는 것이 다르다

| 종류 | 대상 | 협력자 | 검증하는 것 | 검증하지 않는 것 |
|---|---|---|---|---|
| **규칙 테스트** | 도메인·커널·판정 함수(순수) | 없음 | 입력 → 출력의 모든 경우. 표 기반(`@ParameterizedTest`)을 기본으로 | 호출 순서 |
| **흐름 테스트** | 서비스·단계 | 외부 경계만 mock(브로커, 알림, 시계). 같은 모듈의 도메인 객체·순수 협력자는 진짜를 쓴다 | 어떤 조건에서 무엇을 호출·저장·발행하는가, 실패 격리, 순서가 안전 속성인 곳의 순서 | 규칙의 경우의 수(대표 1개만 통과시킨다) |
| **저장 테스트** | Store(지침서 02) | 실 DB(`DataJpaTestBase`) | 직접 쓴 쿼리, 유일 제약, soft delete 필터, 암호화 컬럼, 동시성 | 필드 복사 왕복 |
| **계약 테스트** | 컨트롤러 + 전역 예외 처리기 | 서비스 mock | 요청 바인딩·검증 400의 종류별 1건, 응답 JSON 모양(`jsonPath`), 예외 → 상태·`code` 매핑 | 서비스 로직, 엔드포인트별 401/403 |

여기에 지금도 있는 구조 가드(ArchUnit·Modulith·컨텍스트 로드·`InternalApiContractTest`·OpenAPI 스냅샷)와 `*IT`가 더해진다. 줄 대비 가치가 가장 높으므로 줄이지 않는다.

### 2-2. 규칙을 아래로 내린다

- 서비스 테스트에서 "입력 X면 예외 Y" 형태의 테스트를 찾아, 그 규칙을 가진 순수 클래스의 표 기반 테스트로 옮긴다. 서비스 테스트에는 "규칙 위반이면 저장하지 않는다"를 보이는 대표 1건만 남긴다.
- 옮길 곳이 없으면(규칙이 서비스 메서드 본문에 인라인) **main을 먼저 고친다**: 규칙을 순수 함수·값 객체로 뽑고(지침서 03의 `StrategyKind.resolveCreation`, 지침서 06의 판정표가 그 예다) 테스트를 그쪽에 쓴다. 리팩토링 커밋과 테스트 이전 커밋은 분리한다.
- 순서: ① 순수 쪽에 표 기반 테스트를 추가한다 ② 변이 확인(규칙 한 줄을 틀리게 해 새 테스트가 실패하는지) ③ 서비스 테스트의 대응 항목을 지운다. 옮긴 항목의 대응표(옛 테스트명 → 새 표의 행)를 커밋 메시지 본문에 남긴다.

### 2-3. 준비 코드: 빌더 하나, 시나리오 헬퍼는 파일당 하나

- 도메인 객체는 `TradingFixtures`·`DomainFixtures`의 빌더로만 만든다. 테스트 파일의 `new Strategy(`·`new Account(`·`new Order(`·`new CyclePosition(`를 치환한다. 빌더에 없는 변형은 빌더에 `with*`를 추가한다(파일 안 private 래퍼를 새로 만들지 않는다).
- 큰 흐름 테스트는 stub 묶음을 "상황" 단위 헬퍼로 올린다: `givenActiveInfiniteCycle()`, `givenPlacedOrders(...)`처럼 읽히는 이름. 테스트 본문은 준비 3줄 이내 + 실행 + 단언이 되게 한다.
- 가드 신설(테스트 소스 대상 ArchUnit, `TradingCoreTestVendorModelTest`와 같은 방식): fixture 패키지 밖 테스트가 `Strategy`·`Account`·`StrategyCycle`·`CyclePosition`·`Order`의 생성자를 직접 호출하지 않는다. 대상 클래스의 테스트 자신(`StrategyTest` 등)은 예외.

### 2-4. 보안·오류 상태는 정책 테스트 한 곳

- 401/403(인증·역할)은 실제 `SecurityConfig`를 올리는 정책 테스트(`RootSecurityPolicyTest` 계열, 지침서 05 뒤에는 하나)가 **라우트 규칙 단위**로 검증한다: 공개 경로, 내부 토큰 경로, 관리자 경로, 그 밖의 인증 필요 경로에서 대표 URL 1개씩. 컨트롤러 슬라이스의 401/403 테스트는 지운다.
- 소유권 403은 규칙이다. 도메인(`account.verifyOwnedBy`, `OwnedStrategy.load`) 테스트 1곳과 예외 → 403 매핑(전역 처리기 테스트) 1곳이면 된다. 서비스마다 "남의 것이면 예외"를 반복하는 테스트는 그 서비스가 소유권 검사를 **호출한다**는 대표 1건으로 줄인다. Finance 5개 서비스는 표 기반 테스트 하나로 묶는다(서비스·메서드가 표의 행).
- 400(검증)은 DTO 제약마다 1건이 아니라, 컨트롤러마다 "검증이 켜져 있다"를 보이는 1건 + 직접 쓴 검증 로직(compact constructor의 IAE, 교차 필드 규칙)의 규칙 테스트.
- 404·409 등 예외 매핑은 전역 처리기의 `MAPPINGS` 표를 표 기반으로 1회 검증한다.

### 2-5. 저장 테스트의 기준

지운다: 엔티티를 저장하고 같은 필드를 읽어 비교하는 것만 하는 테스트. 남긴다: `@Query`·native query(soft delete 수동 조건 포함), 정렬·페이징·집계, 유일 제약 위반, `@Convert` 암호화, 낙관·비관 잠금, cascade 순서. Store 하나에 "직접 쓴 쿼리마다 1건 이상"이 기준이다.

### 2-6. 배선 테스트

지운다: 대상 메서드가 다른 빈 호출 한 줄이고 그 호출에 변환·분기·예외 처리가 없는 것. 지침서 01 단계 D가 위임 클래스를 지우면 대응 테스트도 같이 사라진다. DTO `from()` 필드 복사 테스트는 계약 테스트의 `jsonPath`와 OpenAPI 스냅샷(지침서 02 T1)이 대신한다. 조건부 마스킹 같은 로직이 있는 `from()`의 테스트는 남긴다.

### 이렇게 정한 이유

- 계층 중복은 원인이 아니다. "규칙을 한 층 위에서 검증"하는 위치 문제가 stub 비중을 만든다.
- mock을 줄이는 수단으로 서비스 테스트를 실 DB 통합 테스트로 바꾸지 않는다. 규칙이 내려가면 서비스 테스트에 남는 것은 흐름뿐이고, 흐름은 mock으로 충분히 짧다.

### 기각한 대안

- **포트별 인메모리 fake 도입**: stub 줄은 줄지만 fake 약 30개를 새로 쓰고 실제 Store와 동작을 맞춰 유지해야 한다. 지침서 02가 Store 모양을 바꾸는 중이라 두 번 쓰게 된다.
- **서비스 테스트를 `@SpringBootTest`로**: 실행 시간이 늘고, 로컬은 테스트 JVM이 한 번에 하나만 뜬다(`testJvmSlot`).
- **커버리지 기준 삭제(커버리지가 겹치는 테스트 제거)**: 주문 안전 군은 같은 줄을 다른 순서·실패 조건으로 지나는 것이 가치다. 줄 커버리지로는 구분되지 않는다.
- **변이 테스트 도구(PIT) 상시 도입**: 74,000줄에 돌리는 비용이 크다. 이전·삭제 시점의 수동 변이 확인으로 충분하다.
- **Testcontainers 전환**: 아래 재심.

## 3. 재심한 과거 결정

| 결정 | 출처 | 재심 결과 |
|---|---|---|
| S-50 테스트 DB는 docker-compose 로컬 PostgreSQL, `*IT`는 `kistadb_it` | `testing.md` | **유지.** 지금 방식이 빠르고 CI와 같다. 바꿀 이유가 측정에서 나오지 않았다 |
| S-51·C-47 `@WebMvcTest`·DB 상속 테스트 `SAME_THREAD` 필수 | `testing.md`, memory | **유지.** mock 오염은 실제 사고였다. 계약 테스트 수가 줄면 직렬 실행 비용도 준다 |
| C-27 `OrderPort`에 default 메서드를 두지 않음(mock에서 NPE) | backlog L638 | 지침서 01에서 소멸. `testing.md`의 "interface default 메서드 주의"는 다형성 포트 11개에만 해당하므로 그 범위로 줄여 적는다 |
| C-31 테스트 FQCN 전수 import 전환 안 함 | backlog L643 | 유지. 가치 없음 |
| `@WithMockUser` 금지, principal은 UUID | `testing.md` | 유지. 계약 테스트용 헬퍼 `asUser(uuid)`를 `WebMvcTestSupport`에 두어 반복을 줄인다 |

## 4. 예상 감량과 위험

| 항목 | 추정 감량 | 잃는 보호 |
|---|---:|---|
| `StrategyServiceTest` 규칙 이전 + 헬퍼 통합 | 900~1,200 | 없음(대응표로 확인) |
| WebMvc 401/403 삭제, 400·404 축약 | 800~1,100 | 슬라이스 기본 Security에 대한 검증(운영 정책 아님) |
| fixture 치환 | 600~900 | 없음 |
| `TradingServiceTest` 시나리오 헬퍼(지침서 06 뒤) | 500~700 | 없음. `verify`는 지우지 않는다 |
| Finance 소유권 표 기반화 | 350~500 | 서비스별 문구 단언 일부 |
| 통계·벤치마크 값 단언 중복 | 300~500 | 수식 이중 단언(SSOT는 `ReturnMetricsTest`) |
| 저장 왕복 테스트 | 400~700 | 컬럼 매핑 회귀(validate가 구조는 본다) |
| 배선 테스트 | 300~600 | 없음(위임 클래스 자체가 사라진다) |

합 약 4,000~5,500줄(겹침 제외). 다른 지침서의 main 삭제로 따라 줄어드는 양은 여기에 넣지 않았다.

- 위험 1: 규칙 이전 중 경우의 수가 빠진다. 대응표와 변이 확인이 막는다.
- 위험 2: 401/403 슬라이스 테스트를 지운 뒤 정책 테스트에 구멍이 있으면 실제 정책 회귀를 못 잡는다. **T3에서 정책 테스트를 먼저 보강**하고(라우트 규칙 전부 + 경로를 새로 추가했을 때 어느 규칙에 걸리는지) 그 다음에 지운다.
- 위험 3: 저장 왕복 테스트가 실제로는 직접 쓴 쿼리를 지나고 있을 수 있다. 파일 단위가 아니라 테스트 메서드 단위로 판정한다.

## 5. 손대지 않는 것 (보호군)

`findings/04` G절의 군에서는 준비 코드 압축만 하고 **단언·시나리오·`verify`를 지우지 않는다.**

- 공식 커널(`matching/` 21파일), 백테스트 엔진·골든
- 원장(`CapitalLedger*`, `CyclePosition*`)
- 주문 안전(실행·취소·캡퍼·보정·접수 선점·재조정)
- 상태 전이·배치·재개(지침서 06이 판정표 테스트로 바꾸는 것은 06의 대응표 규칙을 따른다)
- 보안·JWT·암호화
- 아키텍처·계약·컨텍스트 로드·Flyway

## 6. 태스크

공통 완료 판정: 대상 모듈 테스트 통과(`./gradlew :trading-core:test --tests '<패키지>.*' 2>&1 | grep -E "FAILED|BUILD"` 또는 `:test`), 아키텍처 테스트 통과. 삭제가 포함된 태스크는 보고에 "지운 테스트 → 대신 잡는 테스트" 표를 넣는다. 전체 스위트는 태스크 묶음 끝에 1회.

| # | 내용 | 선행 | 모델 |
|---|---|---|---|
| T1 | fixture 빌더 정비와 직접 생성 치환(2-3), 생성자 호출 가드 신설. 단언은 건드리지 않는다. 모듈 단위 커밋 | 없음. **지금 시작 가능** | Sonnet |
| T2 | `StrategyServiceTest` 분해: `register_*` → `StrategyKind`·resolver·`VrRampValidator` 표 기반 테스트. 남는 서비스 테스트는 상태 전이·시드 수정 흐름 | 지침서 03 T5 | Opus(대응표·변이), Sonnet(이전) |
| T3 | 보안 정책 테스트 보강 → 슬라이스의 401/403 삭제 → 400·404 축약, `MAPPINGS` 표 기반 테스트 | 지침서 05 P1(예외 처리기 통합). 05 전에 하면 root·trading 두 벌을 고친다 | Opus(정책 테스트), Sonnet(삭제) |
| T4 | Finance 소유권 표 기반화, 통계·벤치마크 값 단언 중복 정리 | 지침서 01 단계 B(해당 모듈) | Sonnet |
| T5 | 저장 테스트 정리(2-5). 메서드 단위 판정표를 먼저 만든다 | 지침서 02의 해당 모듈 Store 전환 | Opus(판정), Sonnet(적용) |
| T6 | 배선 테스트 삭제(2-6). DTO 복사 테스트 2개(`NextOrdersResponseTest`, `TradingCycleResponseTest`)는 2026-12-29 `duet/test/07-t6-dto-copy-tests`에서 지우고 같은 필드를 `TradingCycleControllerTest`의 `jsonPath`로 옮겼다(배포 전). 나머지 판정은 11절 | 지침서 01 단계 D | Sonnet |
| T7 | `TradingServiceTest`·`TradingOrderExecutorTest`·`ManualTradingServiceTest` 시나리오 헬퍼화. `verify`·단언 수가 전후 같음을 `grep -c`로 확인 | 지침서 06 T4 | Opus |
| T8 ✅ 2026-12-24 `docs/07-t8-testing-rules` | `testing.md` 개정: 2-1의 표, 2-3·2-4의 규칙, 소멸한 주의사항 삭제. 지침서 09의 문서 예산 안에서 | T1~T7 중 적용된 것 | Sonnet |

측정(전후 비교, 보고에 숫자를 적는다):

```bash
find src/test trading-core/src/test shared/src/test -name '*.java' | xargs cat | wc -l      # 전체 줄
grep -rho "when(" --include='*Test.java' src/test trading-core/src/test | wc -l              # stub 수
grep -rc "@Test" --include='*.java' src/test trading-core/src/test | awk -F: '{s+=$2} END {print s}'
```

## 7. 하지 말 것

- 보호군의 단언·시나리오·`verify`를 지우지 않는다.
- 테스트를 지우면서 main을 같은 커밋에서 고치지 않는다(규칙 추출 리팩토링은 별도 커밋, 테스트가 초록인 상태에서).
- 통과시키려고 단언을 느슨하게 바꾸지 않는다(`isEqualTo` → `isNotNull` 등).
- 파라미터화를 위해 서로 다른 규칙을 한 표에 섞지 않는다. 표 하나는 규칙 하나다.
- `@Disabled`로 남기지 않는다. 지우거나 고친다.
- 줄 수 목표를 맞추려고 대상을 넓히지 않는다. 4절의 추정은 상한이 아니라 예상이다.

## 8. 다른 지침서와의 관계

- 01: `@MockitoBean` 대상이 구체 클래스가 된 뒤 진행(T4·T6).
- 02: Store 전환 뒤 T5. OpenAPI 스냅샷(02 T1)이 DTO 필드 테스트를 대신한다.
- 03: T2의 선행.
- 04: KIS·업비트 삭제가 대응 테스트(어댑터·토큰·파서)를 함께 지운다. 이 지침서 범위 밖.
- 05: P1 뒤 T3. 단계 X가 내부 컨트롤러·contract mapper 테스트를 지운다.
- 06: 판정표 테스트가 스케줄러 3종 테스트를 대체한다. T7은 그 뒤.
- 09: `testing.md`와 `modules/tradingcore/trading-testing.md` 개정.

## 9. 실행 전 보정 (2026-11-14 — 본문과 다르면 이 절이 우선)

공통 규칙은 `00-roadmap.md` 9절. 측정 원본은 `findings/23`.

전제 정정:

- 기준선은 착수할 때 다시 잰다. 2026-11-14 값: 테스트 480파일 77,704줄, `@Test` 3,756개, `TradingServiceTest` 2,421줄(`when(` 408, `verify(` 219), `DataJpaTestBase` 상속 46파일. 15(크립토 삭제)가 끝나면 다시 달라진다.
- T3의 "`MAPPINGS` 표 기반 테스트"는 이미 있다: `ExceptionResponseTableTest`(root `api/web/`, trading-core `tradingcore/web/`, 05 P1에서 만듦). 새로 만들지 않고 여기에 행을 더한다.
- T3의 `asUser(uuid)` 헬퍼: `WebMvcTestSupport`에 `userToken(UUID)`·`userTokenWithRole(UUID)`가 이미 있다. 먼저 이것으로 되는지 보고, 안 되는 경우에만 더한다.
- T2는 03 T5가 만드는 `StrategyKind`가 있어야 한다. 03 전에는 `VrRampValidator`처럼 지금 있는 도메인 클래스로 내릴 수 있는 규칙만 한다.

기본값:

- `@Disabled`는 쓰지 않는다. 01 단계 A-1의 "`@Disabled`와 사유" 문장보다 이 지침서의 7절이 우선한다(01의 보정 절에도 적었다). 지금 있는 `@Disabled` 14건은 T2·T7에서 만나는 대로 지우거나 고친다.
- T1의 생성자 가드는 치환이 끝난 뒤에 켠다. 루트 테스트는 trading-core의 `TradingFixtures`를 쓸 수 없다(`testing.md`). 루트 쪽에 `new Strategy(`가 있으면 그 테스트가 루트에 있을 이유부터 본다.
- 규칙을 도메인 테스트로 내린 뒤 변이 확인(규칙을 잠시 깨뜨려 새 테스트가 실패하는지)이 실패하지 않으면 서비스 테스트를 지우지 않는다. 그 규칙은 지금 자리에 둔다.
- T3에서 어떤 컨트롤러의 인증·인가를 정책 테스트로 옮길 수 없으면(경로 규칙이 표로 뽑히지 않음) 그 컨트롤러의 401·403 슬라이스는 남긴다. `hasRole`을 검증하는 슬라이스(`@Import({SecurityConfig.class, JwtAuthFilter.class})`를 쓰는 것)는 정책 테스트가 같은 경로를 덮는 것을 확인한 뒤에만 지운다.
- T5의 저장 테스트는 메서드 단위로 본다. 직접 쓴 쿼리(`@Query`, native)를 지나는 테스트는 왕복 테스트처럼 보여도 남긴다.

배포: 테스트만 바꾸므로 없다. main을 먼저 고쳐야 하는 규칙 추출은 별도 커밋으로 하고 그 커밋은 03·05의 배포에 실린다.

## 10. T5·T7 실행 결과(2026-12-24, 브랜치 `test/07-t5-t7-tests`, 기준 `refactor/01-c-remaining-ports` `dc540dc45`)

테스트 코드만 바꿨다. 가계부 저장 테스트는 02 T3 가계부 브랜치가 고치는 영역이라 제외했다.

**T5 판정**: 가계부를 뺀 저장 테스트를 메서드 단위로 봤다. 대부분 직접 쓴 쿼리, 제약, 암호화, 롤백, 정렬·커서를 지나 남겼다. 지운 것은 8건뿐이라 4절의 추정(400~700줄)보다 훨씬 적다.

| 지운 테스트 | 대신 잡는 테스트 |
|---|---|
| `StrategyStoreVrDetailTest.save_andFindByVersionId_roundTrip`·`…_withActiveRamp` | `DetailColumnsDbTest.상세는_부모_행에_저장되고_그대로_읽힌다`(램프 계산은 커널 테스트) |
| `StrategyCycleStoreVrDetailTest.save_andFindByCycleId_roundTrip` | 같은 테스트 |
| `…HasNoDeletedAt_confirmedBySchema` 2건 | `StrategyVrSchemaTest`(11 T7 2단계 뒤에는 대상 테이블이 없어 필요 없다. 이 테스트는 옮긴 컬럼의 타입과 제약, 옛 테이블이 없음을 본다) |
| `FearGreedSnapshotStoreTest.save_thenFindBySourceSince_returnsSavedSnapshot` | 같은 클래스의 `findBySourceSince_*` |
| `BrokerTokenStoreTest.saveToken_thenFindValidToken_returnsToken`·`findValidToken_unknownAccount_returnsEmpty` | `saveToken_sameAccountAgain_upsertsToLatestValue`·`invalidateToken_staleAccessToken_preservesFreshToken`·`findValidToken_expiredToken_returnsEmpty` |

11 T7의 2단계(옛 테이블 삭제)에서 `DetailColumnsDualWriteDbTest`를 `DetailColumnsDbTest`로 고쳤다. `findVrDetail` 전체 값 비교 두 줄(버전·사이클)은 지우지 않는다. VR 상세 필드 전체의 저장·조회를 보는 곳이 거기뿐이다.

변이 4종(VR 유예 주수 뒤바꿈, 사이클 기울기 +1, 공포탐욕 등급 고정, 토큰 값 변형)을 남은 테스트가 모두 잡았다.

**T7**: `TradingServiceTest`의 반복 준비 코드를 파일 안 헬퍼(`template`·`savedOrder`·`cycleOf`·`positionOf`·`given*`)로 올렸다. `@Test` 94, `verify` 275, `assert` 8로 전후 같고, 줄 수는 3,724에서 3,111, `when(`은 474에서 276로 줄었다. `TradingOrderExecutorTest`는 `givenPlanned`·`givenAtOpenPlanned`만 더했다. `ManualTradingServiceTest`는 이 기준에 없어 대상이 아니다. main 변이 3종(접수 표시 삭제, 기존 주문 후속 처리 생략, 리포트 이벤트 삭제)에서 옛 파일과 새 파일이 같은 테스트로 실패했다.

## 11. T6 나머지 판정(2026-12-29, 브랜치 `duet/test/07-t6-remaining-wiring`, 기준 `duet/test/07-t6-dto-copy-tests` `04e6ecbf1`)

테스트만 지웠다. 위임 대상 줄을 main에서 잠시 지우고(no-op) 후보 테스트를 뺀 상태로 `test`와 `integration`을 돌려, 다른 테스트가 잡을 때만 지웠다. 변이는 모두 되돌렸다.

**지움(12건)**

| 지운 테스트 | 위임 줄을 지우면 대신 실패하는 테스트 |
|---|---|
| `RefreshTokenStoreTest`의 `save_persistsEntity`·`deleteByTokenHash_callsRepository`·`deleteAllByUserId_callsRepository`·`markRotated_delegatesToRepository` | `TokenServiceRotationRollbackIT`(네 변이 모두), `SessionEndClosesTradeStreamIT`(save·markRotated) |
| `FcmDeviceTokenStoreTest.deleteAllByUserId_delegatesToRepository` | 토큰 줄: `AfterCommitWriteEndToEndIT.탈퇴_시_FCM_토큰과_FID가_삭제된다`. FID 줄: `FcmInstallationPersistenceDbTest.탈퇴_삭제는_그_사용자의_FID만_지운다` |
| `UserFcmCleanupListenerTest` 2건(파일) | 탈퇴: `AfterCommitWriteEndToEndIT` 같은 테스트. 세션 폐기: `SessionEndClosesTradeStreamIT.재사용이_탐지돼_전체_세션을_폐기하면_…` |
| `OrderStoreTest.saveAll_delegatesToRepository` | `OrderStoreDbTest.saveAll_persistsAndLoadsOrderLeg` 외 |
| `AccountPersistenceAdapterTest.delete_delegates_to_jpa` | `AccountPersistenceAdapterDbTest.deleteAndDeleteByUserIdClearCredentials` |
| `FinanceGroupServiceTest.listMyGroups_delegatesToStore` | `FinanceGroupDataRulesTest.해체된_그룹에_남은_활성_멤버십이_있어도_…` |
| `TradingReportNotifierTest.리포트_발송을_요청한다` | 같은 클래스 `SSE_발행이_실패해도_…`, `NotificationMessageSnapshotTest` |

`*IT`가 유일한 대신 잡는 테스트인 것은 `./gradlew test`가 아니라 `integration`(PR CI·배포 워크플로)에서 잡힌다.

**남김 — 순수 위임이지만 다른 테스트가 잡지 않는다**: `MarketHolidayServiceTest.getMonthlyHolidays_포트에_그대로_위임한다`, `FinanceUserCascadeListenerTest.탈퇴_이벤트는_finance_정리로_위임한다`, `UserDeletedNotifierTest`, `AccountCascadeListenerTest` 2건, `MarketCalendarChangeNotifierTest`, `FinanceReminderChannelNotifierTest`. 위임 줄을 지워도 전체 `test`·`integration`이 통과했다. 지우려면 그 경로를 지나는 통합 테스트가 먼저 있어야 한다.

**다시 남김**: `AdminActionAuditListenerTest` — `AdminActionAuditRollbackIT`는 `log(any(), …)`라 호출이 빠지는 것만 잡고, 같은 UUID 타입인 adminId·targetId를 바꿔 넣는 실수는 이 테스트만 잡는다(12-29 별도 검토).

**남김 — 위임이 아니다**

| 묶음 | 잡는 것 |
|---|---|
| 컨트롤러 슬라이스 전부 | 경로·principal·본문 → 서비스 인자 바인딩, 상태 코드(2-1 계약 테스트). `OrderCancelControllerTest`는 UUID 두 인자의 순서 |
| 스케줄러(`MarketIndexPriceSync`·`KbLand*`·`RefreshTokenCleanup`·가계부 정리 등) | 락 이름·TTL, 수동 실행이 크론과 같은 락을 쓰는지, 보존 기간(30일) 계산 |
| 분기·문구가 있는 notifier(`Admin`·`UserChannel`·`Scheduler`·`UserStatus`·`ApiKeyExpiry`·`TradingAlert`·`PrivacyAlert`·`MarketEvent`·`FinanceRegistrationReminder`) | 채널·종류 분기, HTML 이스케이프, 실패 격리 |
| 리스너(`UserSessionsEnded`·`TradingUserCascade`, `FinanceUserCascade`의 REQUIRES_NEW) | 커밋 뒤 실행, 취소→정리 순서, 재던짐, 트랜잭션 전파 |
| 상태를 고르는 위임(`TradingUserProfileService.findActiveUserIds`, `FinanceMemberAdapter.activeMemberIds`), `RuntimeSettingsService.approvalRequiredForUpdate`(잠금 조회), `PrivacyService.executeFidaOrder`(날짜 그대로 전달), `AccountPersistenceAdapterTest.save_*`(매핑) | ACTIVE 필터, `loadForUpdate`, 값 변환 |
| 가계부 서비스 `delete_*`·`restore_*`, `AdminService*`의 `*_delegatesAndLogsAudit` | 검사를 통과한 쪽의 흐름, 감사 기록 |

