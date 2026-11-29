# 지침서 10. UI 계약 — 스펙 정확화, 목록 규약, 메타, 상태 플래그, 집계

> **실행 세션은 먼저 맨 끝의 8절 "실행 전 보정"과 `00-roadmap.md` 9절(공통 규칙)을 읽는다.** 본문과 다르면 그쪽이 우선한다. (2026-11-14)

작성 2026-11-11 (Fable). 기준: `ui-api-principles.md`(T9로 `docs/agents/ui-api-contract.md`로 이동). 근거 측정: `findings/07-list-endpoints.md`, `cross-repo.md` B절. kista-ui 지침서 01·05가 이 지침서의 T1~T2, T5~T7에 의존한다.

## 1. 현재 구조와 문제

| 영역 | 현황 |
|---|---|
| OpenAPI required | Response record 59개 중 `requiredMode`를 쓰는 것은 2개. `@NullMarked` 0개. 그 결과 UI 생성 타입의 프로퍼티 83%가 optional이고 UI가 타입 74쌍을 수기로 다시 선언한다 |
| 숫자 형식 | Jackson 전역 설정 없음. BigDecimal 필드를 가진 Response 30개. `PlainDecimalSerializer` 2벌만 지수 표기를 막는다 |
| 목록 | 컬렉션 엔드포인트 42개(사용자 20, 관리자 9, 내부 13). 페이지 형식 3갈래(커서 `items,nextCursor,hasMore` 2개 / `content,page,size,totalElements` 1개 / `items,page,totalElements,totalPages` 1개), `size` 기본값·상한도 제각각. 봉투는 배열·`{items}`·`{orders}`·`{content}` 네 갈래 |
| 늘어나는 데이터의 전량 반환 | 12개. 가계부 거래내역·자산 스냅샷(LIMIT 없음), 전략 주문, 일별 체결, 관리자 trades/users/accounts |
| 반쪽 페이징 | `/api/stats/cycles`는 전량을 읽고 메모리에서 자른다. 로그 조회(audit 100건, errors 500건)는 다음 페이지를 받을 방법이 없다 |
| 집계 | finance 가계부는 집계 엔드포인트 0개. 월별·카테고리별 합계, 순자산, 예산 소진을 UI가 계산(약 875줄) |
| 메타 | `MetaBundle` 18필드. `EnumMeta.description`은 항상 null. 응답·요청에 쓰이는데 메타에 없는 enum 약 15개(`UserRole`, `UserStatus`, `Currency`, `SkipReason`, `CycleStatusFilter` 등). 전략 기본값은 `/api/runtime-config`로 따로 나가고 VR 램프 기본값표는 어디에도 없어 UI가 복제 |
| 상태 플래그 | `can*` 0개. 전략 허용 액션, API 키 만료, 미리보기 경고를 UI가 여러 필드로 추론(약 120~250줄) |
| 오류 | `ErrorCode` 13개. Bean Validation 오류는 `[필드명: 기본메시지]`가 그대로 나가 한국어 보장이 안 된다 |

## 2. 목표 규약

### 2-1. 스펙이 와이어와 일치한다

- 응답 DTO 패키지(`..adapter.in.web.dto`)와 `shared.contract`에 패키지 단위 `@NullMarked`를 건다. null일 수 있는 컴포넌트만 `@Nullable`을 붙인다.
- springdoc가 이 표기를 `required`로 내보내게 한다. 구현 방법은 T1에서 확인한다: springdoc 버전이 jspecify를 직접 읽으면 설정만, 아니면 `:shared` platform에 커스터마이저 1개(non-`@Nullable` record 컴포넌트를 required로 표기)를 둔다. `@Schema(requiredMode=...)`를 필드마다 붙이는 방식은 쓰지 않는다(2개 DTO의 기존 표기는 지운다).
- BigDecimal은 전역으로 plain number다. `PlatformAutoConfiguration`에서 Jackson 3 매퍼에 `WRITE_BIGDECIMAL_AS_PLAIN`을 켜고 `PlainDecimalSerializer` 2벌을 지운다.
- 금액을 문자열로 보내지 않는다. UI가 정밀도 손실 사례를 제시하면 그때 필드 단위로 다시 정한다.

### 2-2. 목록 규약 (하나뿐이다)

모든 컬렉션 응답은 객체 봉투다. 배열을 그대로 반환하지 않는다.

```jsonc
// 전량형 — 상한이 구조적으로 작다
{ "items": [ ... ] }

// 페이지형 — 시간이 지나면 늘어난다
// 요청: ?cursor=<불투명 문자열>&size=<기본 50, 최대 200>
{ "items": [ ... ], "nextCursor": "..." , "hasMore": true }
```

- 페이지형은 **커서(keyset)** 하나다. page·size 형식 2갈래는 커서로 바꾼다. 이미 커서를 쓰는 2개 엔드포인트의 형식을 그대로 표준으로 삼는다.
- `size` 기본 50, 상한 200. 공용 record `PageRequest`(cursor, size 정규화)와 `CursorPage<T>`를 `:shared` platform에 하나 두고 전 모듈이 쓴다.
- 전체 건수·전체 페이지 수는 목록 응답에 싣지 않는다. 화면에 총계가 필요하면 그것은 집계이므로 집계 엔드포인트가 준다.
- 정렬은 서버 고정이고 엔드포인트 문서에 적는다. 화면이 사용자 선택 정렬을 요구할 때만 `sort=<필드>,<asc|desc>` 한 형식으로 추가한다. 전량형은 UI가 받은 전량 안에서 정렬해도 된다.
- 각 컨트롤러 메서드의 `@Operation` 설명 첫머리에 `[전량형: <상한 근거>]` 또는 `[페이지형]`을 적는다.

분류(T4에서 전수 확정):

| 페이지형으로 전환 | 전량형 유지 |
|---|---|
| 가계부 거래내역, 자산 스냅샷, 전략 주문(`/trading-cycles/{id}/orders`), 일별 체결, 사이클 이력(`/stats/cycles`), DCA 실행 이력, 관리자 trades·users·accounts, audit·error 로그 | 사용자의 계좌 목록, 전략 목록, 가계부 계좌·카테고리·예산, 종목·휴장일·메타성 목록 |

차트용 시계열(자산 스냅샷 추이 등)은 "기간 파라미터로 범위를 정하는 전량형"으로 둔다. 기간 상한을 서버가 강제한다.

기간 파라미터는 `from`/`to`(날짜) 또는 `range`(프리셋 코드, 예 `3M`) 중 하나다. `range`는 서버가 KST 오늘 기준으로 범위를 계산하고, 프리셋의 코드·라벨은 메타가 준다(T5). 둘이 함께 오면 400. 관리자 PRIVACY 목록의 정수 `range`도 이 규약으로 바꾼다(T4 — `cross-repo.md` B절 U6).

### 2-3. 메타 한 곳

- `/api/meta`가 UI가 쓰는 모든 코드값의 라벨·설명과 **등록 기본값·허용 범위**의 단일 출처다. `/api/runtime-config`의 전략 기본값·허용값과 VR 램프 기본값표(`VrRampInput.withDefaults`)를 메타로 합친다. 런타임에 바뀌는 값이면 메타 응답이 그 시점 값을 싣는다(캐시 정책은 T5에서 정한다).
- 응답·요청에 나가는 enum은 전부 메타에 있어야 한다. 가드 테스트: web DTO가 참조하는 enum 집합 ⊆ 메타에 실린 enum 집합.
- `EnumMeta.description`은 값을 채우거나 필드를 없앤다. 항상 null인 필드를 두지 않는다. `StrategyTypeMeta`의 label과 description이 같은 값인 것도 같은 기준으로 정리한다.
- `brokers[]`에 `tradable`(지침서 04), 시장·통화·`amountScale`을 싣는다.

### 2-4. 서버가 판정해서 내려준다

- 전략 상세: `allowedActions`(예: `PAUSE`, `RESUME`, `INJECT_CAPITAL`, `WITHDRAW_CAPITAL`, `EDIT_SEED`, `RESET_VR`, `DELETE`)와, 막힌 액션은 `blockedActions[{action, reasonCode}]`. 사유 코드의 문구는 메타가 준다. 두 목록의 합집합이 그 전략 종류가 지원하는 동작 전체다 — 둘 다에 없는 동작은 미지원이고(UI는 버튼을 그리지 않는다), `blockedActions`는 "지원하지만 지금은 불가"만 싣는다. 이 불변식을 도메인 단위 테스트로 고정한다(`cross-repo.md` B절 U3).
- 계좌: `apiKeyExpiry{status: OK|EXPIRING|EXPIRED|NONE, expiresOn, daysLeft}`.
- 주문 미리보기: 경고를 `warnings[{code, detail}]` 배열로. UI의 `computeOrderReadiness`가 하던 판정을 서버로 옮긴다.
- 예약 시작·투자금 조정 가능 여부도 같은 방식.

### 2-5. 오류 문구

- `detail`은 항상 사용자에게 보여줄 한국어 문장이다. Bean Validation 메시지도 포함한다: 제약 애너테이션에 한국어 `message`를 주고, 필드명을 노출하는 `[필드명: ...]` 조립을 없애고 필드는 확장 속성 `fieldErrors[{field, detail}]`로 싣는다.
- `fieldErrors`가 하나라도 있는 응답의 `detail`은 요약 문장 하나로 고정한다("입력값을 확인해 주세요."). 필드별 문장은 `fieldErrors[].detail`에만 싣는다. Bean Validation 실패와 필드를 지목하는 도메인 검증 실패 둘 다 같다(ui는 토스트에 `detail`, 필드 옆에 `fieldErrors`를 함께 띄워 같은 문장이 두 번 나오지 않게 한다 — `cross-repo.md` B절 fable-ui 요청 2026-11-13).
- `fieldErrors[].field`는 요청 바디의 필드 경로를 Spring 기본 표기(`orders[0].price`) 그대로 싣는다. ui 폼 이름에 맞춰 바꾸지 않는다(ui가 맞춘다).
- `ErrorCode`는 동작 분기용이다. UI가 코드→문구 맵을 갖지 않는다. 상수 이름은 바꾸지 않는다(기존 계약).

### 2-6. 가계부 집계

월별·카테고리별 합계, 순자산 추이, 예산 소진율을 서버가 계산한다. 엔드포인트 명세의 재료는 `kista-ui/docs/superpowers/fable-review/findings/j-ui-api-principle-violations.md` 2-1절이다(자산 스냅샷 7가지 결과 / 거래·예산 요약·추이·예산 진행 / 일괄 등록 미리보기). UI 계산 약 925줄이 대상이다. 금액 반올림은 `Currency.round`를 쓴다.

## 3. 재심한 과거 결정

| 결정 | 재심 결과 |
|---|---|
| C-33 주식 전용 `*Usd` 필드명 유지(wire 키라 개명 시 UI 다수 변경) | 유지. 이 지침서는 필드 이름을 바꾸지 않는다 |
| C-11 소유권 응답 코드 400/404/403 구분 유지 | 유지 |
| `PlainDecimalSerializer`를 "전역 설정을 건드리지 않고 필드에만 적용" | **뒤집는다.** 전역 한 곳이 일관되고 사본 2벌이 사라진다 |
| `ErrorCode` 상수 이름 변경·삭제 금지 | 유지 |

## 4. 위험

- 봉투 변경(배열 → `{items}`)과 페이지 형식 변경은 UI와 동시에 나가야 한다. 엔드포인트 단위로 api 배포 → ui 배포 사이에 깨진다. **전환 방법**: 새 형식을 같은 경로에 바로 적용하고 ui를 같은 날 배포한다. 버전 경로를 만들지 않는다(사용자 수가 적고 UI가 유일한 클라이언트다). 배포 순서는 `cross-repo.md`에 엔드포인트 묶음별로 적는다.
- `@NullMarked` 도입으로 실제로는 null이 나가는 필드를 required로 잘못 표기할 수 있다. T1에서 DTO마다 `from()` 팩토리와 도메인 필드의 null 가능성을 읽어 `@Nullable`을 붙인다. 기계적으로 하지 않는다.
- 전역 plain number는 EPR 이벤트 직렬화와 Redis 계약에도 적용된다. number 토큰이라는 점은 같아 역직렬화는 그대로지만, 저장된 EPR 행과의 호환을 T2에서 확인한다.
- 내부 API(`/api/internal/**`) 13개도 같은 규약을 따른다. root와 trading-core가 함께 배포되지 않으면 깨지므로 내부 API 변경은 한 배포에 묶는다(배포 가드 문서 참고).

## 5. 태스크

완료 판정 공통: `./gradlew compileJava compileTestJava 2>&1 | grep -E "error:|BUILD"`, 해당 모듈 web 테스트, 그리고 T1 이후로는 스펙 가드 테스트.

| # | 태스크 | 모델 | 완료 판정 |
|---|---|---|---|
| T1 | **응답 required 정확화.** springdoc의 jspecify 지원 여부를 gradle 캐시의 sources jar로 확인 → 방식 결정 → DTO 패키지에 `@NullMarked`, null 가능 컴포넌트에 `@Nullable`. 스펙 가드 테스트 추가: 생성 스펙에서 Response 스키마의 optional 프로퍼티가 `@Nullable` 컴포넌트 집합과 일치 | Opus(방식·null 판정), Sonnet(적용) | 가드 테스트 통과. fable-ui에 "생성 타입 재생성 가능" 통지 |
| T2 | **BigDecimal 전역 plain number.** 전역 설정 1곳, `PlainDecimalSerializer` 2벌 삭제, 직렬화 테스트 1개(`1E+2`가 `100`으로 나감), EPR·Redis 호환 확인 | Sonnet | 테스트 통과 |
| T3 | 공용 `PageRequest`·`CursorPage<T>`·`Items<T>`를 `:shared` platform에 추가. 기존 커서 2개 엔드포인트를 이 타입으로 옮긴다(와이어 불변) — **완료(2026-11-29, `PageQuery`, `com.kista.shared.platform.page`)** | Sonnet | 기존 web 테스트 통과 |
| T4 | 42개 엔드포인트 분류표 확정(`findings/07` A절 기반)과 전환. 묶음: ① 가계부 ② 전략 주문·체결·사이클 이력 ③ 관리자 ④ 내부 API. 묶음마다 keyset 인덱스가 필요한지 확인하고 필요하면 Flyway 추가. `/stats/cycles`는 쿼리 수준 페이징으로 바꾼다 | Opus(분류·keyset 키 결정), Sonnet(적용) | 묶음별 web·persistence 테스트, ui 동시 배포 |
| T5 | 메타 통합: 누락 enum 추가, `description` 정리, `/api/runtime-config` 전략 기본값·VR 램프 기본값표 이관, 가드 테스트 | Sonnet, 캐시 정책은 Opus | 가드 테스트 통과 |
| T6 | 상태 플래그: 전략 `allowedActions`·`blockedActions`, 계좌 `apiKeyExpiry`, 미리보기 `warnings`. 판정 로직은 도메인에 두고 단위 테스트로 고정 | Opus | 도메인 테스트 통과 |
| T7 | 오류 문구: Bean Validation 한국어화, `fieldErrors` 확장(2-5절: `fieldErrors`가 있으면 `detail`은 요약 문장 고정, `field`는 Spring 경로 표기), `ExceptionMessageFormatTest` 범위 확대 | Sonnet | 테스트 통과(필드 1개짜리 검증 실패에서 `detail`이 요약 문장인지 포함) |
| T8 | 가계부 집계 엔드포인트(fable-ui 명세 수신 후) | Opus(명세), Sonnet(구현) | 서비스·web 테스트 |
| T9 | `ui-api-principles.md`를 `docs/agents/ui-api-contract.md`로 옮겨 상시 규칙화, `constraints.md`에서 가리킨다. 가드: 컬렉션을 반환하는 컨트롤러 메서드는 `Items`/`CursorPage`만 반환(ArchUnit) — **문서 이동 완료(2026-11-28). 가드는 미룸: T3·T4 미착수라 `Items`·`CursorPage` 타입이 없어 규칙을 쓸 수 없다. T4 마지막 묶음(③ 관리자) 커밋에서 넣는다** | Sonnet | 가드 통과 |

| T10 | **검증 전용 엔드포인트.** `POST /api/accounts/{accountId}/trading-cycle-validations`(등록과 같은 body), 수정·VR 재설정도 같은 형태. 응답 `{fieldErrors[], warnings[], derived{...}}`. `derived`는 서버가 채울 기본값·파생값(램프 실효값, 필요 인출 자산, 시드 미리보기 등). 등록 서비스와 **같은 resolver 경로**를 저장 없이 태운다(검증 로직을 한 벌 더 만들지 않는다). 기존 `GET .../strategy-seed-preview`는 `derived`로 흡수 | Opus | resolver 단위 테스트 + web 테스트. 등록이 거절하는 입력은 검증도 같은 `fieldErrors`를 낸다는 대칭 테스트 |
| T11 | 단건 조회 `GET /api/accounts/{id}`, `GET /api/trading-cycles/{id}`. 지금은 UI가 목록을 받아 찾는다 | Sonnet | web 테스트(소유권 포함) |
| T12 | 차트 지표를 시계열 응답에 싣는다(이동평균·RSI). DCA 조건 판정이 쓰는 계산과 같은 코드를 쓴다. 사용자 상태 응답에 `reapplyAvailableAt` 추가 | Sonnet | 지표 값이 판정용 계산과 같다는 테스트 |

UI가 요청한 변경과의 대응(`kista-ui/.../findings/j-ui-api-principle-violations.md` 11-3절): A1·A4·A6·A8·A9 → T4, A2·A3·A5 → T8(명세는 같은 문서 2-1절 A·B·C 묶음의 입출력을 그대로 쓴다), A7 → T4(정렬 키 보정), A10·A17·A18·A19 → T8에 "기존 응답의 집계 필드 추가" 묶음으로, A11·A12·A13·A14·A15 → T6, A16 → T5, A20 → T7·T10.

관리자 PRIVACY 목록(`AdminPrivacyTradeController.java:44`, 파라미터 `range`): UI는 파라미터 없이 전량을 받아 로컬에서 거른다(fable-ui 정정 2026-11-12 — `days`를 보내는 호출부는 없었다. 앞서 "기간이 무시된다"고 적었던 것은 틀렸다). 전량 수신은 T4 관리자 묶음에서 페이지형 전환으로 해소한다.

사용자 결정(2026-11-12, UI 세션): ① 메타 `userStatuses`의 REJECTED 라벨은 "반려"(T5) ② 관리자 목록·전략 주문 내역은 번호 페이지네이션 대신 "더 보기" — 총건수·총페이지 미제공 규약에 예외 없음.

T1·T2는 다른 태스크와 독립이고 UI 01의 차단 조건이라 **가장 먼저** 실행한다. T3 → T4, T5·T6·T7은 서로 독립이다.

## 6. 하지 말 것

- JSON 필드 이름을 바꾸지 않는다(봉투와 페이지 필드 제외).
- `@Schema(requiredMode=...)`를 필드마다 붙여 해결하지 않는다.
- 새 page·size 형식이나 엔드포인트별 봉투 키(`orders`, `content`)를 만들지 않는다.
- 목록 응답에 합계·건수를 얹지 않는다.
- UI만을 위해 같은 데이터를 다른 모양으로 한 번 더 내려주는 엔드포인트를 만들지 않는다. 한 화면이 항상 같이 쓰는 묶음만 합친다(원칙 문서 마지막 행).

## 7. 다른 지침서와의 관계

- 02(영속·DTO): Response record를 줄이는 방식에 따라 T1의 `@NullMarked` 적용 대상이 달라진다. T1은 02보다 먼저 해도 된다(표기는 record가 합쳐져도 따라간다).
- 04(브로커): `brokers[].tradable`, `CandleResponse` 스키마 이름.
- 05(프로세스): 내부 API 13개의 존속 여부. 프로세스를 합치면 T4의 ④ 묶음이 사라진다. **④는 05의 결론 뒤에 한다.**
- kista-ui 지침서 01(타입 SSOT) ← T1·T2, 05(서버 규칙 사본 제거) ← T5·T6·T7, 가계부 ← T8.

## 8. 실행 전 보정 (2026-11-14 — 본문과 다르면 이 절이 우선)

공통 규칙은 `00-roadmap.md` 9절. 측정 원본은 `findings/24`. T1·T2는 끝났다(`1915ba682`). T7의 선행(05 P1)도 끝났다.

전제 정정:

- **T11**: `GET /api/trading-cycles/{id}`는 이미 있다(`TradingCycleController.java:86`). 만들 것은 `GET /api/accounts/{id}` 하나다.
- **T5**: `/api/runtime-config`(`RuntimeConfigController`)와 메타(`MetaController`)는 root에 있고, VR 램프 기본값표(`VrRampInput.withDefaults`)는 trading-core에 있다. 두 프로세스가 합쳐지기 전에는 root 메타가 trading-core 값을 실을 길이 내부 HTTP뿐이다. 새 내부 API를 만들지 않는다. T5는 둘로 나눈다: root 안에서 끝나는 것(enum 라벨·설명 채우기, `userStatuses`와 REJECTED 라벨 "반려", `/api/runtime-config`의 root 소유 값 이관, enum 포함 가드)은 지금 하고, trading-core 소유 값의 메타 통합은 05 단계 M 뒤로 미룬다.
- T7의 검증 메시지 조립은 `shared`의 `ProblemDetailExceptionHandler.java:58-61`에 있다.
- T7의 "`ExceptionMessageFormatTest` 범위 확대"는 새 규칙을 하나 더하는 것이다. 지금 테스트는 `application`·`domain`의 IAE/ISE 리터럴만 본다. 요청 DTO의 Bean Validation `message`가 한국어 문장인지 보는 규칙을 같은 테스트 클래스에 더한다.

기본값:

- T3의 페이지 요청 타입 이름은 `PageRequest`로 하지 않는다. Spring Data의 같은 이름과 섞인다(trading-core 어댑터 3곳이 이미 쓴다). `PageQuery`로 한다.
- 커서 응답이 둘(`CycleHistoryPageResponse`가 trading·stats에 같은 이름)이다. 공용 타입으로 옮길 때 스키마 이름이 바뀌면 `cross-repo.md`에 적는다. 이름 충돌 가드(`OpenApiSchemaNameCollisionTest`)에 걸리면 한쪽을 지우는 것이 답이고 `@Schema(name)`로 둘을 살리지 않는다.
- T5의 캐시: 메타 응답은 서버에서 캐시하지 않는다(enum에서 바로 만든다). 관리자 설정처럼 런타임에 바뀌는 값이 섞이면 응답에 `Cache-Control: no-store`를 붙인다.
- T10의 `derived`에 넣는 값은 지금 `strategy-seed-preview`가 주는 값과 등록 resolver(`*CreationResolver`)가 채우는 기본값까지다. 그 밖의 값은 kista-ui의 fable-review 지침서 05가 요구한 목록에 있을 때만 더한다. 목록을 확인할 수 없으면 더하지 않는다.
- T9의 "컬렉션 반환은 `Items`·`CursorPage`만" 가드는 T4의 묶음 전환이 전부 끝난 뒤에 넣는다. 그 전에 넣으면 기존 메서드가 전부 위반이다. (2026-11-28 T9 실행 시 T3부터 미착수라 가드를 넣지 않았다. 허용 목록 방식(로드맵 9-3)도 대상 타입이 없어 쓸 수 없다. T4 ③ 묶음을 끝내는 커밋에서 넣는다)
- T8(가계부 집계) 명세 확정(2026-11-14, fable-ui 회신): 다른 명세는 없고 kista-ui 지침서 05의 2-1절 입출력을 그대로 쓴다. 아래는 그 문서를 읽을 수 없을 때의 규칙이다.
- T8(가계부 집계)의 명세가 끝내 오지 않으면 `ui-api-principles.md`와 kista-ui 쪽 문서의 2-1절 입출력을 그대로 쓴다(5절 대응표). 그것도 읽을 수 없으면 T8은 하지 않는다.
- T4의 묶음 ④(내부 API)는 하지 않는다. 05 단계 X에서 내부 API가 사라진다.
- (정정 2026-11-25) T5의 trading-core 값 통합은 M 뒤인 지금 구조(한 프로세스)에서 처리했다. 새 내부 API 없이 `RuntimeConfigService`와 `VrRampInput.defaultsFor`를 직접 쓴다.
- (정정 2026-11-25) T10 `fieldErrors`의 모양은 `{field, detail}`이다(2-5절). 계획서 초안의 `{field, message}`는 틀렸다.

### T4 분류표 확정 (2026-11-28, N5)

다시 센 수: 컬렉션·목록 래퍼를 반환하는 핸들러 52개(사용자 30, 관리자 9, 내부 13). 1절의 42는 2026-11-11 값이다. 사용자 30 중 10개(가계부 trend·composition, `stats/equity-curve`, 벤치마크 series 3개·regions, `/accounts/{id}/prices`, `/api/meta`, `admin/logs/anomalies`)는 리스트 필드를 가진 단일 객체 응답이라 목록 규약 대상이 아니다(차트 시계열은 2-2절 "기간 상한이 있는 전량형"으로 둔다).

| 묶음 | 페이지형(`CursorPage`) | 전량형(`Items`) |
|---|---|---|
| ① 가계부 — **완료(2026-11-28)** | `GET /api/finance/transactions` | `/finance/asset-snapshots`(월 필수 — 아래), `/finance/accounts`, `/finance/categories`, `/finance/budgets`, `/finance/monthly-closings`, `/finance/groups`, `/finance/groups/{id}/members`, `/admin/finance/categories` |
| ② 전략 주문·체결·이력 | `/trading-cycles/{id}/history`·`/accounts/{id}/cycle-history`(T3에서 `CursorPage`로 이전 완료 — 와이어 불변), `/trading-cycles/{id}/orders`, `/trading-cycles/{id}/dca-executions`(page·size → 커서), `/stats/cycles`(메모리 slice → 쿼리 keyset) | `/accounts`, `/trading-cycles`(`includeArchived` 포함 — 사용자의 전략 수), `/accounts/{id}/trading-cycles`, `/market/holidays`(월 단위), `/market/candles`(count ≤ 600·기간 ≤ 5년). `/accounts/{id}/trading-cycles/previews`는 전략 id → 미리보기 맵이라 `Items`로 바꿀지 ② 착수 때 정한다 |
| ③ 관리자 | `/admin/trades`, `/admin/users`, `/admin/accounts`, `/admin/logs/audit`, `/admin/logs/errors`, `/admin/privacy-trade-bases`(정수 `range` → 2-2절 `range` 프리셋, U6) | `/admin/accounts/{id}/strategies` |
| ④ 내부 13개 | 하지 않는다(위 보정) | |

②에서 정할 것: `/api/daily-trades`는 2-2절 표에서 페이지형이었지만 T8로 날짜·통화별 집계(`byDate`)가 같은 응답에 실렸고 ui는 주간 캘린더 3주만 받는다. 페이지로 자르면 `byDate`가 페이지 단위가 되므로 "기간 필수 + 서버 기간 상한을 둔 전량형"으로 재분류하는 것을 기본값으로 한다.

①에서 정한 것:
- **자산 기록(`asset-snapshots`)은 페이지형이 아니라 월 필수 전량형이다**(사용자 결정 2026-11-28). 운영 실측으로 한 사용자의 한 달 행 수가 최대 89건이고(전체 1056건·23개월), ui의 정렬 9키(카테고리 트리 순서 → 소유자 → 기관 → 계좌 → 전략 → 시장·자산군 enum 순 → 금액 큰 순 → 메모)는 SQL keyset으로 옮기면 그 달 전량을 메모리에서 정렬해 자르는 반쪽 페이징이 된다. 서버는 `month`·`categoryId`(하위 트리)·`assetClass`·`market` 필터만 하고, 열 정렬은 ui가 받은 한 달 안에서 한다.
- 거래 목록 keyset 인덱스는 추가하지 않았다. 운영 전체 815행이고 스코프 조건이 `(개인 AND group_id IS NULL) OR group_id = ?`라 `(date, id)` 복합 인덱스의 효용이 작다. 기존 `(user_id|group_id, transaction_date DESC)` 부분 인덱스가 기본 정렬의 앞 키를 받친다. 재검토 조건: 한 스코프의 거래가 수만 건을 넘을 때.
- 정렬 파라미터 파싱(`FinanceTransactionSort`)과 커서 코덱은 가계부 도메인에 두었다. ②③에서 같은 형식이 둘 이상 생기면 `:shared` platform으로 올린다(추출 기준 3곳).

②에서 정한 것(2026-11-29):
- 커서 코덱을 `:shared` `KeysetCursor`로 올렸다(가계부 포함 6곳). 형식은 ①과 같다: 마지막 행의 정렬값들과 id를 `|`로 이어 Base64url로 감싼다. 가계부 커서는 이 코덱으로 옮겼고 와이어는 그대로다. 정렬은 ②의 전 엔드포인트가 서버 고정이라 `sort` 파라미터를 두지 않았다.
- 주문 목록 정렬은 `trade_date DESC, id DESC`다. `created_at`은 도메인에 없고, 2026-10-13 이전 주문 1,624건은 v4 id라 그 날들 안의 순서만 id 순으로 바뀐다. 기본 30일 기간은 없앴다(`from`·`to` 생략 = 전체). 상태 필터에 서버 기본값을 두지 않는다(FILLED 기본은 ui 상태 — A6).
- DCA 실행 이력 정렬은 `trade_date DESC, 현재 버전 규칙 sort_order ASC, id DESC`다. 현재 버전에 없는 규칙(삭제됨)은 맨 뒤다(A7).
- 사이클 이력 2개는 `created_at` 하나뿐이던 keyset에 id tie-breaker를 넣었다. 운영 동순위는 0건(517행)이지만 커서 형식이 바뀌는 김에 같은 날 배포로 묶었다.
- `daily-trades`는 기본값대로 "기간 필수 + 최대 92일 전량형"이다. ui는 주간 캘린더 3주만 받는다.
- `previews`는 `Map`을 유지한다. 배열이 아니라 전략 id로 찾는 JSON 객체이고 응답 원소에 전략 id가 없다. ③ 끝의 컬렉션 반환 가드는 `Map`을 대상으로 삼지 않는다.
- keyset 인덱스는 추가하지 않았다. 운영 실측(2026-11-29): orders 3,150행(전략당 최대 611), dca_execution 29행, strategy_cycle 94행, cycle_position 517행. 기존 `idx_orders_cycle_date_status`가 주문 범위를 받친다. 재검토 조건: 한 전략의 주문이 수만 건을 넘을 때.

배포: T5·T6·T10·T11·T12는 필드·엔드포인트 추가라 api를 먼저 내도 된다. T4(봉투 변경)와 T7 중 응답 모양이 바뀌는 것은 kista-ui와 같은 날이다(로드맵 9-4). api만 먼저 나가면 화면이 깨지므로, ui 쪽 커밋이 준비됐다는 사용자 확인이 없으면 push를 요청하지 않는다. 문제가 생기면 api와 ui를 함께 되돌린다.
