# 레포 간 변경 모음

레포를 넘는 변경 후보를 한곳에 모은다. 관장은 fable-api. 각 항목의 상세 근거는 출처 문서에 있다.

## A. 배포 계약 (출처: fable-infra, 2026-11-11)

상세: `kista-infra/docs/superpowers/fable-review/findings/cross-repo-deploy.md`, 지침서 `kista-infra/docs/superpowers/fable-review/guides/01-deploy-contract.md`. 세 레포 배포 자산은 약 4,500줄(api 1,514 / ui 522 / infra 2,500).

| # | 변경 | api 영향 | ui 영향 | 상태 |
|---|---|---|---|---|
| A1 | 배포 대기 구조 제거: 앱 CI는 dispatch만 하고, infra `reconcile.yml`이 결과를 앱 커밋의 commit status로 되돌려 쓴다 | `wait-reconcile.sh`·bats·`stub/gh`·대기·토큰 재발급 step 삭제 | 같은 사본 삭제(두 레포 합 약 320줄) | infra 완료(ab5dd7a, payload `sha`가 있으면 status 기록). api 완료(2026-11-13: `event_type=deploy` + `client_payload[sha]`, 대기 구조 삭제). ui 완료(42fc30cd). 실배포로 두 앱 커밋 모두 `deploy/production` success 확인(2026-11-13). infra 정리(옛 dispatch 타입 2개·`run-name` request_id 삭제)는 ab47f81 |
| A2 | `required-env` 계약 파일 폐지, compose `${VAR:?}` 필수 보간으로 대체 | `detect-deploy-scope.sh:42`의 required-env 패턴 삭제 | `deploy/server/docker-compose.yml`에 `${API_BASE_URL:?}`·`${TRADING_API_BASE_URL:?}`, required-env와 contract.bats 단언 삭제 | 완료: 1단계 infra 번들 수용(5209cb8)·2단계 api(bd1e56f80)·ui, 3단계 infra `reconcile.sh` 검사 삭제(d541047, 배포 완료) |
| A3 | `readiness` 계약 파일 폐지: compose healthcheck를 `/actuator/health/readiness`로 바꿔 Docker healthy = 준비 완료 | compose healthcheck 변경, `Dockerfile:46-47` HEALTHCHECK 삭제 | 없음 | 완료: api `158722438`(2026-11-12, compose healthcheck readiness·`Dockerfile` HEALTHCHECK·`deploy/server/readiness` 삭제, `compose-invariants.bats`가 고정), infra gate가 Docker healthy만 본다. 운영 두 컨테이너 readiness healthcheck·healthy 확인(2026-12-06). 부작용 재검토(2026-12-06): Caddy `health_uri`는 liveness 유지, `restart: unless-stopped`이고 autoheal·`service_healthy` 없음이라 DB·Redis 장애는 재기동으로 번지지 않는다. 배포 중 장애면 게이트 실패로 롤백하고, 옛 컨테이너도 unhealthy면 exit 2(수동 복구)다. unhealthy는 infra `drift-check.sh` 텔레그램 알림 대상 |
| A4 | Caddy 라우팅 소유 대칭화: ui도 자기 스니펫을 소유, 공용 upstream 블록은 infra Caddyfile의 named snippet 1회 정의 | api 스니펫 3회 반복 블록을 import로, `CaddyRoutingTest`가 import 문을 견디는지 확인 | `deploy/server/caddy/kista-ui.caddy` 신설 | 완료(2026-11-13, infra 01 T7). infra `09a70b7`(Caddyfile `(upstream)` snippet, caddy 마운트를 `/opt/kista-infra/routes`로), api `8af24c94b`(스니펫 3곳 `import upstream /actuator/health/liveness`, `compose-invariants.bats` 갱신. `CaddyRoutingTest`는 수정 불필요), ui `5804575f`, infra `c3894cd`(Caddyfile ui 블록 삭제, `routes/*.caddy` import). 동작 차이는 kista-scheduler·kista-trading upstream의 `keepalive off`뿐 |
| A5 | 문서 SSOT 정리: 서버 초기 설정·백업 복구는 infra, 운영 `.env` 키 목록은 각 앱 레포 `.env.example` | `deploy/server/README.md:19-51,68-103,166-179`, `docs/agents/docker-infra.md:157-178` 삭제·링크화. `CMC_API_KEY`가 `.env.example`에 없다(코드는 trading-core `application.yml:118`에서 읽음) | 해당 구간 정리 | 완료(2026-11-14 S8, `docker-infra.md` 159행 링크화, `CMC_API_KEY`는 코인 삭제로 제거) |
| A6 | 낡은 서술 수정 | `docker-infra.md:18` "data_net은 kista-api만"(실제 3 role), `:12` config 판정 파일 목록 누락, README·docker-infra.md의 `SERVER_HOST` secret 언급 | 없음 | 완료(2026-11-14 S8, 지침서 09 단계 1) |
| A7 | ui CI: 변경 경로 판정 없음(문서만 바꿔도 배포), typecheck 이중 실행, PR 단계 shellcheck·bats 없음 | 없음 | `server-deploy.yml`·`ci.yml` | fable-ui에 전달됨 |
| A8 | 매매 시각 창 계약(fable-review 04 T7, infra 2026-11-20 전달, 2026-12 창 원본을 api로 옮김): infra 배포와 서버 작업은 매매 시각 창을 피한다. 창 원본은 이 레포 `deploy/server/trading-windows`(KST 월~금 21:50~23:40, 화~토 01:20~06:40 — 개장 cron 22:00·조기 마감 접수 01:30/02:30 포함)이고, kista-infra `.github/scripts/trading-guard.sh <요일 1~7> <HHMM KST> [창 파일]`(exit 1이면 창 안)이 `state/kista-api.yml` config SHA의 이 파일을 읽는다(못 읽으면 같은 값의 내장 기본 창) | 매매 스케줄(`scheduler-time-table.md`)을 바꾸면 이 파일을 함께 바꾼다 — `TradingWindowsFileTest`가 어긋나면 실패한다 | 없음 | 계약 |

infra 재심 결과 유지: role별 SHA 선언, 앱 단위 전부 아니면 전무, compose 스케일 blue/green, kista-trading stop-first·`stop_grace_period` 200s, 앱 레포가 SSH 키를 갖지 않는 구조. Swarm·Kamal 전환은 기각.

### 사용자 결정 (2026-11-11, fable-infra 세션에서)

1. A1 배포 대기 구조 삭제 확정. api·ui의 wait-reconcile 일체가 삭제 대상(infra 지침서 01 T6).
2. 배포 구성도 생성기 삭제. 그림 원본은 infra README의 수기 mermaid 하나. api `docs/architecture-map.md:62-156` 배포 구간은 그 링크로 바꾼다.
3. 시크릿 sops + age 전환. infra `.env.example`이 사라지므로 운영 키 목록 원본은 api·ui `.env.example`(api는 `CMC_API_KEY`·`KIS_ADMIN_APP_KEY`·`KIS_ADMIN_APP_SECRET` 추가 필요. KIS 삭제 결정에 따라 KIS 키는 추가하지 않는다).
4. A4 Caddy 라우팅 소유 통일 진행. api 스니펫이 infra 공용 upstream snippet을 import, `CaddyRoutingTest` 수정 필요(infra 지침서 01 T7).
5. A3 readiness: api 판단 "가능". 조건은 Caddy `health_uri`는 liveness 유지, unhealthy 기반 재기동 미도입, `service_healthy`·헬스 알림 의미 확인.
6. `API_DOMAIN`: Caddy 컨테이너가 infra.env에서 받아 `kista-api.caddy:5` 사이트 주소로 쓴다. kista-api.env의 값은 아무도 읽지 않아 제거. api `docs/agents/docker-infra.md:24` 문장을 이에 맞게 고친다.

kista-infra 검토는 지침서 기준으로 끝났다(실행은 별도 세션).

## B. api ↔ ui 계약

**T1·T2 완료**(2026-11-13, api `1915ba682`), ui 01 완료(2026-11-29, ui `fd7178fa`). 생성 스펙 변화: `@NullMarked` 범위 record는 non-null 컴포넌트가 required, null 가능 컴포넌트는 optional + nullable(스칼라 `type:[x,"null"]`, enum은 `enum`에 null 포함, 객체 `$ref`는 `oneOf[$ref,{type:null}]`). BigDecimal은 전역 plain number(`1E+2` → `100`). 스키마명 `OrderLine`(관리자 PRIVACY 기준표 주문 행) → `AdminPrivacyBaseOrderLine`. 요청 스키마는 `@NotNull` 없는 primitive 11개(`MonthlyClosingRequest.completed`, `NotificationPrefRequest.enabled`, 가계부 금액 등)가 required로 바뀐다. `BenchmarkComparisonResponse.currentExchangeRate`는 키가 항상 오지만 스펙상 optional+nullable(규칙 일관성).

**ui 01 실행 중 발견(2026-11-29, fable-ui S7)**: 스펙의 required·nullable 표기는 충분히 정확하다(응답 스키마의 null 없는 optional 26개). 남은 요청 두 가지 — ① enum을 string으로 내보내는 응답 필드: `AdminStrategyResponse.status`, `AdminTradeResponse.direction·orderType·status·timing`, `AssetSnapshotResponse.assetClass·market`, `Item.assetClass·market`(가계부 일괄 등록 미리보기), `BrokerMeta.apiKeyExpirySource`, `AdminPrivacyBaseOrderLine.direction·orderType`, `AccountResponse.broker`, `AccountLedgerTotalsResponse.currency`, (S7 세션 2 추가, 2026-11-30) `TradingCycleResponse.cycleSeedType`, `TodayOrderItem.direction·orderType`, `StrategyOrderResponse.direction·orderType·status`. ② `VrRampParams` 8필드가 null 없는 optional(record 컴포넌트가 non-null이면 required로). ui는 지금 `Omit & {…}`·`Required<>`로 좁혀 두었고, 표기가 들어오면 좁힘을 지운다. 급하지 않다(ui 동작 영향 없음). ①②는 2026-11-30에 모두 적용했다(와이어 값 불변, 스펙만 enum·required로 정확해짐). 빠진 필드 없음. `AccountResponse.broker`는 DB `NOT NULL`이라 null 분기를 없앴고, 관리자 PRIVACY 주문 행은 view·응답 모델까지 enum으로 바꿨다.

책임 분담 기준은 `docs/agents/ui-api-contract.md`(사용자 지시로 작성, 옛 `ui-api-principles.md` — T9로 이동). api 쪽 실행은 지침서 10.

- 측정에서 확인: kista-ui는 전략·계좌·통계를 root를 거치지 않고 trading-core로 직접 프록시한다(`kista-ui/app/api/trading-cycles/[[...path]]/route.ts:3-5`). 프로세스 통합·분리 재검토(주제 05) 결론에 따라 ui 프록시 라우트 구조가 바뀐다. → 완료(ui `02a9d3bd`·`b0f62523`, 2026-11-29~30)

### api가 바뀌면 줄어드는 ui 코드 (출처: fable-ui 1차, 2026-11-11)

상세: `kista-ui/docs/superpowers/fable-review/findings/b-type-duplication.md` 6절.

| # | ui 현상 | api에 필요한 변경 | ui 감량(추정) |
|---|---|---|---|
| B1 — **완료(api T1·T2·`70cf3ff0d`, ui `fd7178fa`·`60c53e93`·`b098842f`, 2026-11-29~30)** | 생성 타입 `shared/lib/api-types.ts`(9,564줄)의 프로퍼티 832개 중 692개(83%)가 optional이라 ui가 생성 타입을 4개 파일에서만 쓰고 74쌍을 수기 재선언, 정규화 함수 16개 217줄 | 응답 DTO의 required를 정확히 내보낸다(record `@NullMarked` 기본 + `@Nullable`만 표기, springdoc 반영). BigDecimal 직렬화를 전역 한 곳에서 plain number로 통일 | 정규화·Raw 타입·방어 코드 약 352줄 + 수기 타입 대부분. ui 최대 항목 |
| B2 — **완료(api T5, ui `72ff7d9d`·`207f6c9d`, 2026-12-03)** | VR 램프 기본값표·사전 검증 계산 약 70줄(`vrRamp.ts:33-43`, `vrDerived.ts`) | `/api/meta` 또는 전략 메타로 기본값·범위 제공 | 약 70줄 |
| B3 — **완료(api T6, ui `ff00efd2`, 2026-11-25)** | 서버가 아는 상태를 ui가 재판정(`computeOrderReadiness`, `capitalAdjustment`, `scheduled-start`, `apiKeyExpiry`) | 응답에 상태 플래그·사유 코드 | 약 120줄 |
| B4 — **완료(api T5, ui `e2c39815`, `api-schema.ts` 71줄)** | 증권사·시장·통화 정적 맵(`api-schema.ts:52-114`) | 메타 `brokers[]`에 빠진 속성 보충 | 약 63줄 |
| B5 — **완료. api T5. ui(`49aa84ac` 사용자 상태·역할). 남음(ui `ff39e5aa` 기준): VR 모드 `vrRamp.ts:6`·skip 사유 `skipReason.ts:3`은 메타 `recurringModes`·`nextOrdersSkipReasons`가 있는데 수기 맵을 쓴다. 요일·가계부 흐름·그룹 역할 등 맵 5개는 메타 대응 없음. ui 예외 대장 등재 0건. → ui 요청(2026-12-06)으로 api가 `recurringModes` 라벨을 적립·거치·인출로 바꾸고 메타 `financeGroupRoles`를 더했다(`FinanceGroupMemberResponse.role` enum 노출, 이 줄을 고친 커밋). 운영 배포(이미지 `ae6ba91e1`, 2026-12-06) 뒤 ui가 `VR_RECURRING_MODE_LABEL`·`GROUP_ROLE_LABEL`을 지웠다(ui `29a06c9e`·`fb7d4095`, 미push). **B5 종료(2026-12-06, ui 회신)**: 가계부 흐름·주문 방향은 메타로 교체(ui `14f4e64a`). skip 사유(화면 안내 문장)·요일(로케일 표기)·DCA 부족 정책 축약·자산 L1(시스템 카테고리 행 이름 — ui가 카테고리 목록에서 id로 찾아 지울 예정)은 ui에 남기고 ui `05-ui-api-responsibility.md` 예외 대장에 올렸다. api 추가 작업 없음** | 라벨·문구 맵(사용자 상태·역할, VR 모드, skip 사유, 에러 코드 문구), 코드값 집합 19종이 약 110곳에 복제 | 메타에 라벨 추가, ErrorCode 응답에 사용자 문구 | 약 100줄 + 복제 지점 |
| B6 — **완료(api T8·M절, ui `75996521`, 2026-11-28)** | 가계부 집계 약 875줄을 ui가 계산 | 서버 집계 엔드포인트 신설(신규 API, 우선순위는 api 판단) | 약 875줄 |

와이어 형식 확인(2026-11-11, 코드 기준): Jackson 전역 설정이 없어 BigDecimal은 JSON number로 나간다. `PlainDecimalSerializer` 2벌(stats web dto, shared.contract.notify)만 지수 표기를 막는다. 그 밖의 필드는 scale에 따라 지수 표기 number가 나갈 수 있다. ui 주석의 "문자열로 온다"는 현재 코드와 맞지 않는다.

B1은 api 지침서 02(영속·DTO 구조)에 넣는다. B2~B5는 메타·응답 보강이라 별도 소규모 지침서로 묶는다.

### api 태스크 ↔ ui 태스크 짝 (2026-11-12, fable-ui 지침서 9개 완료 기준)

ui 지침서: `kista-ui/docs/superpowers/fable-review/guides/`. api 태스크 번호는 `guides/10-ui-contract.md`.

| api 선행 | ui 후행 | 배포 |
|---|---|---|
| T1 required 표기, T2 BigDecimal plain number — **T1·T2 완료(2026-11-13, api `1915ba682`), ui 01 완료(2026-11-29, ui `fd7178fa`)** | ui 01 타입 SSOT(생성 타입 직접 사용) | api 먼저, ui는 타입 재생성 후 |
| (없음) | ui 02 데이터 층(openapi-fetch, `resolveUpstream` 한 함수) ← ui 01 | ui 단독 |
| T11 단건 조회 — **api 완료(`198992106`, 2026-11-25, 2026-11-28 배포)**: `GET /api/accounts/{id}` | ui 02의 "목록을 받아 find" 쿼리 삭제 | api 먼저 |
| T5 메타 통합 — **api 완료(`e13afa115`, 2026-11-28 배포)** | ui 05 메타 소비·runtime-config 통합 | api 먼저(추가만이라 안전) |
| T6 상태 플래그 — **api 완료(`8975b9296`, 2026-11-28 배포)** | ui 05 상태 재판정 삭제 | api 먼저 |
| T7 오류 문구 — **api 완료(2026-11-25, 2026-11-28 배포·운영 화면 확인 완료(ui 세션 2026-11-28: T7 fieldErrors·S7 A·B·C 폼·K1 통과, 쓰기는 가드로 차단), L절)** | ui 05 오류 문구 맵 삭제, 400 `fieldErrors`를 폼 필드에 연결 | **같은 날 배포**(필드 거절 400의 `detail`이 요약 문장으로 바뀐다) |
| T3·T4 목록 규약(가계부 → 전략 주문·체결·이력 → 관리자) — **T3·묶음 ① 가계부 배포 완료(2026-11-29 api `116edd073` 16:22Z·ui `40cdeeb0` 16:29Z, N절)**. **묶음 ② 배포 완료(2026-11-29 api `72b509fca`(`d5ecbc736`과 함께, Server Deploy 46213644145, worker 02:04Z)·ui `52e30ef8` 같은 시각 01:59Z push — O절)**. ③ 배포 완료(2026-11-29 api `971323582`·ui `ff6e89c7`, Q절) | ui 05 목록 페이지형(태스크 5 가계부 묶음), ui 06 DataList 페이지형 | **묶음별 같은 날 배포**(봉투가 바뀐다). ①②③ 모두 배포 완료 |
| T8 가계부 집계 — **api 완료(2026-11-26, 2026-11-28 배포, M절)** | ui 05 가계부 집계 삭제(태스크 6), 그 외 집계 필드 소비(태스크 7) | api 먼저(추가만) |
| T10 검증 전용 엔드포인트 — **api 완료(`fb9f1d1b9`, 2026-11-28 배포)** | ui 05 규칙 사본 삭제, ui 04 태스크 6(전략 폼 통합, T5·T7도 필요) | api 먼저 |
| T12 차트 지표, `reapplyAvailableAt` — **api 완료(`dc419a66b`, 2026-11-28 배포)** | ui 05 indicators.ts·localStorage 쿨다운 삭제 | api 먼저 |
| 지침서 04 단계 A(KIS·업비트 삭제) | ui 05 KIS·업비트 전용 코드 삭제 | 같은 배포 묶음. api의 KIS 삭제 완료(2026-11-15, `a43b5af51`, 2026-11-16 배포 `090dea39d`에 포함). ui에는 KIS 언급이 41파일 남아 있다(예: `features/account/create-account/steps/AccountInfoStep.tsx:57`, `ConfirmStep.tsx:24`의 `data.broker \|\| 'KIS'`, `entities/meta/__fixtures__/testMeta.ts:10`, `e2e/ledger-budget.spec.ts:12`). 운영 secret에서 뺄 키는 없다(KIS 키는 `.env.example`·compose·deploy에 없음). **ui 제거 완료(b33118f1, 2026-11-15, 2026-11-16 배포 `6a3e0a14`에 포함)** |
| ui 05 잔존 2건(2026-11-28, api 완료 `739b755ff`·2026-11-28 배포, ui `24398d89` 완료(2026-11-28, 2026-11-29 배포에 포함)): ① `vr.nextRolloverDate`(= 사이클 시작일 + `intervalWeeks`, `StrategyVrDetail.nextRolloverDate`를 롤오버 판정과 공용, 보관 전략·종료 사이클이면 null). 표시 날짜는 dueDate 유지 — 평일이면 그날 마감 리포트에서 교체되고, 미국 휴장일이면 직전 거래일 종가로 평가해 다음 거래일 리포트에서 교체된다(차이는 휴장일뿐이라 응답에 휴장일 조회를 붙이지 않음). ② `ledgerDeposit`을 계좌 통화 자릿수로 내림(이전엔 HALF_UP 반올림), `NO_WITHDRAWABLE_BALANCE` 판정도 내림값 기준이라 0.004 같은 잔액은 인출 막힘 + 한도 0으로 일치 | ui `vr-rollover.ts`·`floorToCents`(`capitalAdjustment.ts`) 삭제, `gen:types` 재생성 | api 먼저(추가·값 정규화만) |
| T9 원칙 문서를 `docs/agents/ui-api-contract.md`로 이동 — **api 완료(2026-11-28, `bab931f1c` push). ui 08 태스크 10 완료(2026-11-28, kista-ui `1d7fc271`, push됨).** 컬렉션 반환 가드(`ListEnvelopeContractTest`)는 T4 묶음 ③에서 완료(`971323582`) | ui 08 태스크 10(루트 CLAUDE.md가 그 경로를 가리킴) | 문서(배포 제약 없음) |

S7 api 완료분의 ui 후속(2026-11-25, 모두 추가만, 2026-11-28 배포 완료(api `9ffa48504`·ui `bb282a50`, 운영 화면 확인 완료(ui 세션 2026-11-28: T7 fieldErrors·S7 A·B·C 폼·K1 통과, 쓰기는 가드로 차단)) — N19 관찰 뒤 api 먼저 배포, ui는 `gen:types` 재생성부터):

- T5: 메타 소비로 runtime-config 통합(`StrategyTypeMeta.enabled·fields·vrRampDefaults`, `BrokerMeta.enabled`, `approvalRequired`, `benchmarkEtf`), `RAMP_DEFAULTS_BY_MODE` 사본 삭제, `userStatuses` 라벨 사용. 메타가 `no-store`가 됐다. `/api/runtime-config`는 ui 전환 뒤 삭제 대상이다.
- T6: `computeOrderReadiness`·`canWithdrawCapital`/`capitalAdjustment`·`apiKeyExpiryState`·`isScheduledStart` 재판정 삭제 → `allowedActions`/`blockedActions`(둘 다에 없으면 버튼 없음, blocked는 비활성 + 사유 라벨=메타), `apiKeyExpiry`, `warnings`. 서버 판정 밖 3건(마감 리포트 창·당일 주문 반영 전 보관·재개 시 1주 미만 잔액)은 서버 400 `detail`로 처리한다.
- 계좌 API 키 만료일 직접 입력(토스 등 추정 증권사): 서버가 KST 오늘을 400으로 거부한다("API 키 만료일은 내일 이후여야 합니다.", Q-36). 날짜 입력 최솟값을 내일로 맞춘다.
- T10: `strategyFormGuards`·`vrDerived`·`useTypeDefaults`·`useStrategySeedPreviewQuery` 삭제, 검증 엔드포인트 3개를 디바운스로 호출한다. 검증은 404(사용자 복제본 없음)·429/503(벤더)을 낼 수 있다. ui 규칙 사본 가운데 평단가만 입력(수량 없음)은 서버가 등록·검증에서 막는다(2026-11-25, 이 행의 후속 커밋). 나머지 4건은 서버가 검증하지 않으므로 `strategyFormGuards`에서 지우지 말고 남긴다: 비VR 예수금>0·PRIVACY 최소 시드(서버에 넣으면 지금 등록되는 null 예수금이 거절돼 사용자 결정 Q-35), NO_PRIVACY_BASE(기준표가 22:00Z 무렵 들어와 시점마다 결과가 달라 ui가 derived.skipReason으로 막는다), VR recurringMode≠HOLD인데 금액 0(폼 모드 개념). 메타가 런타임 값을 실어 `/api/meta`가 정책 조회(worker)에 묶인다 — worker 재기동 중에는 기본 정책이 내려가고 지연은 최대 10초다.
- T11: 계좌 목록 `find` 대신 `GET /api/accounts/{id}`.
- T12: `indicators.ts` 삭제·캔들 `sma*`/`rsi14` 사용(RAW 종가 기준), localStorage 쿨다운 삭제 → `reapplyAvailableAt`.

S7 후속 C(ui `72ff7d9d`·`90432a39`)의 api 요청 처리(2026-11-25, 2026-11-28 배포 완료(api `9ffa48504`·ui `bb282a50`) — 위 S7 묶음과 같이 api 먼저 배포):

- 요청 1 수정 검증 derived 보강(`3b13d6c8f`): `POST /api/trading-cycles/{id}/update-validations`에 `newSeed`가 있으면 등록 검증과 같은 시드 미리보기로 `derived.basePrice`·`minSeed`·`skipReason`·`availableCash`를 채운다(PRIVACY 포함, 시세 실패는 fail-open으로 넷 다 null). INFINITE `minSeed`는 예전 의미(활성 버전 분할 수 기준) 그대로다. 입력 시드가 가용 예수금보다 크면 `warnings`에 `AVAILABLE_CASH_EXCEEDED`. PRIVACY 최소 시드 미만·`NO_PRIVACY_BASE`는 서버가 거절하지 않는다(Q-35) — ui가 derived로 막는다. `newSeed`가 없으면 derived는 전부 null.
  - 후속(ui 요청, `6f897f0ad`): 수정 검증의 `availableCash`는 대상 전략 자신의 원장을 빼지 않는다("이 시드로 쓸 수 있는 최대 현금" = 미배정 현금 + 이 전략 원장). 경고도 같은 값과 비교한다. 등록 검증은 그대로다.
- 요청 2 금액 통화 기호(`3b13d6c8f`): `Currency.display`(USD `$1,234.50`, 그 외 `15,000원`)로 통일하고 가용 예수금 경고는 계좌 통화로 포맷한다. 지금 증권사(메리츠·토스·Mock)가 전부 USD라 KRW 계좌는 만들 수 없고 실제 문장은 바뀌지 않는다. `OrderPreviewWarning`·`InfiniteMinSeedGuard`는 USD 전용 경로라 USD 표기를 유지, `CapitalLedgerService`는 이미 계좌 통화였다.
- 요청 3 `/api/runtime-config` 삭제(`5a6173d7c`): 컨트롤러·테스트·공개 경로 매처 삭제. `RuntimeConfigService`(메타 출처)와 관리자 `GET/PUT /api/admin/settings`는 그대로다. 메타 DTO `@Schema` 설명 문구도 바뀌었다. 배포 순서(2026-11-28): 운영 ui가 아직 호출해서 이 삭제는 1단계 api 배포(`9ffa48504`)에서 되돌려 두었고(`82bfc5735`), ui `bb282a50` 라이브 확인(login의 runtime-config 요청 0건) 뒤 `09f5c3588`로 다시 삭제해 배포했다.
- 참고 Bean Validation 400 `fieldErrors`: 지침서 10 T7(로드맵 N6)로 api 완료(2026-11-25, 2026-11-28 배포) → L절. 검증 POST 3종의 200 `fieldErrors`와 같은 `{field, detail}` 모양이다.
- **ui가 할 일**: `gen:types` 재생성(runtime-config 경로 제거·메타 설명 변경 반영), 수정 화면(보유 0·시드 수정)에서 가용 예수금 힌트·25·50·75·100% 버튼(`derived.availableCash`), 기준가(`derived.basePrice`), PRIVACY 최소 시드 판정(`derived.minSeed`)·기준표 없음 차단(`derived.skipReason`)을 update-validations derived에 다시 연결, `AVAILABLE_CASH_EXCEEDED` 경고 표시는 등록과 같은 방식으로.
- **ui 반영 완료**(ui `1cfbbb4f`, 2026-11-28 `bb282a50` 배포에 포함): `gen:types` 재생성(typecheck 0건). 수정 화면은 이미 derived(가용 예수금 힌트·25~100% 버튼·기준가·`AVAILABLE_CASH_EXCEEDED`)를 쓰고 있었고 `6f897f0ad`로 수정 가용 예수금 값도 맞다. 시드를 실제로 바꾸는 수정(보유 0)에서만 PRIVACY 최소 시드·`NO_PRIVACY_BASE`를 ui가 막는다(시드를 그대로 두고 다른 설정만 바꾸는 저장은 막지 않음). 등록에서 `NO_PRIVACY_BASE`가 표시만 되고 제출되던 결함(`72ff7d9d`부터)도 고쳤다. **배포 순서**: api `3b13d6c8f`·`5a6173d7c`·`6f897f0ad` 먼저, ui는 그 뒤(K1 ui `456011ec`도 같은 원칙).

**테스트 짝 확인**(ui 테스트를 지우기 전에 서버 테스트가 같은 케이스를 갖는지 대조한다. ui 07):

| ui 테스트 | 서버 쪽 대응 |
|---|---|
| `aggregate.test.ts`(346줄) 등 가계부 집계 케이스 | T8 서비스 테스트 — 짝은 M절 |
| `computeOrderReadiness`·`canWithdrawCapital`·`apiKeyExpiryState` 케이스 | T6 도메인 테스트 |
| `strategyFormGuards`·`vrDerived` 케이스 | T10 대칭 테스트 |

ui에만 있던 규칙(서버가 검증하지 않아 지금은 우회 가능한 규칙)이 대조 중 나오면 서버에 먼저 추가한다. T6·T8·T10의 구현자는 위 ui 테스트 파일을 케이스 목록의 입력으로 읽는다.

### 결정·정정 (2026-11-12)

- D1=A 확정(사용자): api와 trading-core를 한 코드베이스로 합치고 web/worker role로 나눈다. **ui의 API 진입점은 하나가 된다** — `TRADING_API_BASE_URL`과 trading 직결 프록시 라우트는 api 지침서 05의 배포 전환 단계에서 삭제한다(fable-ui가 2026-11-12 루트 compose에 추가한 `TRADING_API_BASE_URL`도 그때 지운다). → 완료(ui `02a9d3bd`·`b0f62523`, 2026-11-29~30) infra의 role 정의는 kista-web·kista-worker 2개가 된다.
- 토스 주문 유지(사용자). `brokers[].tradable` 메타는 만들지 않는다(전 브로커가 매매 가능).
- 메타 `userStatuses` REJECTED 라벨은 "반려".
- 관리자 목록·전략 주문 내역은 "더 보기" 방식. 총건수 미제공 규약에 예외 없음.
- PRIVACY `days`/`range`: ui가 틀린 파라미터를 보낸 적은 없다. 처음부터 파라미터 없이 전량을 받았다.
- 진입점 단일화 짝: api 지침서 05의 배포 전환 단계 ↔ ui 지침서 02 태스크 8(`resolveUpstream`이 한 호스트만 반환, `getTradingApiBaseUrl`·`TRADING_API_BASE_URL`·`NEXT_PUBLIC_TRADING_API_BASE_URL` 폴백·루트/deploy compose 값 삭제). **같은 날 배포.** 그 전까지 ui는 두 호스트 매핑을 유지한다. → 완료(ui `02a9d3bd`·`b0f62523`, 2026-11-29~30)
- 매매 공식 변경(api 지침서 08 F1)의 ui 영향(fable-ui grep 확인): `currentRound`는 화면 3곳이 `toFixed(1)`로 표시해 자릿수가 늘어도 깨지지 않는다. `priceOffsetRate`는 표시·비교·계산 코드가 없다. 소수 2자리를 가정한 비교는 없다. 회차 표시는 소수 1자리를 유지한다(ui 변경 없음).

### fable-ui 요청 (2026-11-13) — `fieldErrors` 응답 규약, api 지침서 10의 2-5절·T7에 반영함(실행은 T7, S5 P1 뒤)

ui 지침서 04 "서버 오류의 분담"의 전제다. ui는 실패 토스트를 전역 한 곳에서 항상 `detail`로 띄우고, 폼은 `fieldErrors`를 필드 옆에 더한다.

- `fieldErrors`가 하나라도 있는 응답의 `detail`은 요약 문장 하나로 고정한다("입력값을 확인해 주세요."). 필드별 문장은 `fieldErrors[].detail`에만 싣는다. Bean Validation 실패와, 필드를 지목하는 도메인 검증 실패 둘 다 같다. 이 규약이 없으면 필드 하나짜리 오류에서 같은 문장이 토스트와 필드에 두 번 나온다(동작은 깨지지 않는다).
- `fieldErrors[].field`는 요청 바디의 필드 경로다. Spring 기본 표기(`orders[0].price`) 그대로 보내면 된다. ui가 `orders.0.price`로 바꾼다.
- ui는 폼 필드 이름을 요청 바디 필드 이름과 같게 짓는다. 이름이 맞지 않는 `fieldErrors`는 폼 버튼 위 한 줄로 보인다. api가 필드 이름을 ui에 맞출 필요는 없다.

### fable-ui 요청 (2026-11-13, 2차) — ui 지침서 10(기능 재심)·11(미덮임 영역)에서 나온 것

원본: `kista-ui/docs/superpowers/fable-review/guides/10-feature-review.md`, `11-uncovered-areas.md`. **ui 지침서 10의 항목은 전부 사용자 결정 전이다.** 아래 "결정 대기"는 사용자가 승인하기 전에는 api 태스크로 만들지 않는다. "api 판단 요청"은 결정과 무관하게 api의 답이 필요하다.

api 판단 요청(답이 ui 지침서의 방향을 정한다):

| # | 요청 | ui 근거 | ui 쪽 효과 |
|---|---|---|---|
| U1 | AT 클레임에 `status`·`role`을 넣고, 상태가 바뀌면 옛 AT를 거절해 갱신을 요구한다(역할의 `TOKEN_STALE_ROLE`과 같은 방식) | ui 11의 1절 (나). `kista-ui/proxy.ts:35-64`의 상태·역할 캐시 쿠키와 무효화 규칙 4개가 이 정보가 토큰 밖에 있어서 생겼다 | 캐시 쿠키 2개, `/api/auth/me` 호출 2곳, Route Handler 2개, 약 200줄 삭제 |
| U2 | `/api/auth/status-stream`(승인 대기 SSE)을 지워도 되는가. ui는 `/api/auth/me` 주기 조회(30초 + 화면 복귀 시)로 바꾸려 한다 | ui 11의 2절. 운영 가입 승인 1건(6월) | SSE Route Handler 1개, 구독 1개 삭제. 서버 엔드포인트 삭제는 api 판단 |
| U3 | T6 상태 플래그가 "그 종류가 지원하지 않는 동작"과 "지금은 못 하는 동작(사유)"을 구분하는가(`allowedActions`에도 `blockedActions`에도 없으면 미지원) | ui 10의 B2. 지금은 조건이 안 맞는 버튼이 사유 없이 숨는다 | 버튼을 항상 보이고 비활성 + 사유로 통일 |
| U4 | PRIVACY 기준표(378건)를 관리자가 손으로 넣는 대신 서버가 산출하거나 가져올 수 있는가 | ui 11의 11절. `/admin/privacy-trades` 화면이 1,925줄(관리자 화면의 36%) | 가능하면 화면 대부분이 필요 없다 |
| U5 | 화면이 부르지 않는 엔드포인트의 처리: `/api/accounts/{accountId}/daily-trades`(유저 범위 `/api/daily-trades`로 대체됨), `/api/admin/accounts/{accountId}/strategies/{strategyId}/trade-dates`는 삭제 후보. `/api/admin/trades/manual-fills`, `/api/admin/scheduler/{open,close}`는 화면을 만들지 서버에서 지울지 사용자 결정(ui D6) | ui 10의 A9. `findings/n-feature-inventory.md` 3-1절 | — |
| U6 | 페이지형 목록이 기간을 프리셋 이름으로 받는가(`range=3M`). PRIVACY 목록은 이미 `range`를 받는다 | ui 11의 6절. ui에 기간 프리셋 체계가 3벌이고 KST·UTC가 섞여 있다 | 받으면 ui의 날짜 범위 계산이 사라진다 |
| U7 | 사용자 응답의 `rejectReason` 필드(`MeResponse` 추정)는 반려 사유 기능 폐기(2026-11-12) 뒤에도 남아 있다 | ui 10의 B4 | 서버 필드 삭제 후보 |

api 답(2026-11-13, fable-api — 코드 확인 기준, 실행 전):

| # | 답 | 근거·조건 | 실행 위치 |
|---|---|---|---|
| U1 | **수용.** AT에 `status` 클레임을 더한다. `role`은 이미 있다(`JwtIssuerService.java:41`). 상태가 바뀌면(승인·반려·재신청) 역할 변경과 같은 장치(`BlacklistPort.markRoleChanged` → `JwtAuthFilter.java:58-66`의 `iat` 비교)로 옛 AT를 거절한다. 거절 코드는 `TOKEN_STALE_ROLE`을 그대로 쓴다(ui가 이미 이 코드로 갱신한다. 코드를 하나 더 만들지 않는다) | 지금 장치는 역할 변경(`UserService.java:198`)에만 걸려 있다. 반려는 userId 블랙리스트(`TOKEN_BLACKLISTED`)로 막힌다 — 반려된 사용자가 `/rejected` 화면·재신청을 쓸 수 있는지는 실행 태스크에서 먼저 확인한다(미확인). ui는 클레임을 화면 분기에만 쓰고 권한 강제는 서버가 한다. 클레임 추가는 가산적이라 api가 먼저 배포하고 ui가 캐시 쿠키를 그 뒤에 지운다 | 지침서 13 U1(보안 절 처방에 반영함). **→ 반영됨 — R절(2026-12-05 배포 완료)**. **ui 반영 완료(kista-ui 브랜치 `s9-at-status-claim` `97e12616`, 2026-12-06, 운영 ui `38f68ab2`에 포함 — 2026-12-06 배포 완료, ui 쪽 종료 `4b0fb8a4`)** |
| U2 | **삭제 가능.** ui가 구독을 지운 배포 뒤에 api가 `StatusStreamController`와 사용자 상태용 emitter 등록을 지운다 | 승인 1건(2026-06-17), `approvalRequired=false`. 프로세스 로컬 상태가 하나 준다(`findings/09`). `SseEmitterRegistry`를 다른 SSE가 함께 쓰는지는 삭제 태스크에서 확인한다(미확인). 지침서 13의 "SSE 컨트롤러 2개 유지" 판정은 이 답으로 1개 유지로 바뀐다 | 지침서 13 U1 뒤. 순서: ui 먼저 ui 구독 제거 커밋됨(ui `18b9a1b1`, 2026-11-30, 운영 배포됨 — ui 배포 뒤 api가 지운다). **→ 완료(2026-12-06, ui `18b9a1b1` 운영 배포 확인 뒤, `c9aab372b`, 2026-12-06 배포 완료 — 이미지 `3b8ab2519`)**: `StatusStreamController`·`SseEmitterRegistry`(사용자 상태 전용 — 체결 SSE는 별도 `TradeSseEmitterRegistry`라 영향 없음)와 테스트 2개 삭제. `UserApprovedEvent`·`UserRejectedEvent`는 `CompositeUserNotificationAdapter`(텔레그램·FCM)가 써서 유지. 운영 `event_publication`(public·trading)에 `SseEmitterRegistry` 리스너 row 0건(2026-12-06 조회)이라 정리 SQL 불필요(배포 시 `pre-apply.sh`가 다시 검사) |
| U3 | **구분한다.** 규약: `allowedActions ∪ blockedActions` = 그 전략 종류가 지원하는 동작 전체. 둘 다에 없으면 미지원(버튼 없음). `blockedActions`의 항목은 "지원하지만 지금은 불가"이고 `reasonCode`가 반드시 있다 | 판정은 도메인에 두고 "종류별 지원 동작 집합 = allowed ∪ blocked" 단위 테스트로 고정한다 | 지침서 10의 2-4절·T6(반영함) |
| U4 | **서버 산출은 불가.** 기준표는 KISTA가 계산하는 값이 아니라 FIDA가 외부 매매표를 수집해 `POST /api/internal/fida-orders`로 넣는 원천 데이터다. KISTA에 산출 공식이 없다 | 관리자가 손으로 넣는 것이 주 경로가 아니다. 수동 등록·수정(`AdminPrivacyTradeController.java:52-102`, 5개)은 FIDA 수신 실패 대응용이고 90일 수정 11건이다(지침서 12 B5). 화면을 줄일 근거는 B5(수동 수정 원인 제거) 결과다. 그 전에는 조회 + 건별 수정이 남아야 한다 | 지침서 12 B5 조사 뒤 재판정. ui는 그때까지 화면 축소를 정하지 않는다. → 닫음(2026-12-28): 12 B5를 닫아 재판정하지 않는다 |
| U5 | ① `/api/accounts/{accountId}/daily-trades`: 삭제 확정. `findings/16` 135행의 ui 호출부 표기는 틀렸다 — `entities/trade/api/index.ts:74`는 유저 범위 `/api/daily-trades`를 부른다(fable-ui 회신 + api가 ui 레포 grep으로 확인, 2026-11-13. 계좌별 경로는 생성 타입 `api-types.ts`에만 있다) ② `trade-dates`: 삭제 확정(이 요청을 "쓸 계획 없음" 확인으로 본다). root 컨트롤러·`TradingQueryHttpAdapter.java:65`·내부 API를 함께 지운다 ③ `manual-fills`: 화면을 만들지 않는다. 12 D3이 "유지하되 동결, 삭제 방향"이다 ④ `scheduler/{open,close}`: 서버는 유지(운영 수단, 12 3절). 화면은 api 쪽 필요가 없다 — ui D6 사용자 결정에 따른다 | ①·② 조건 해소 | 지침서 12 F2(반영함) |
| U6 | **지금은 받지 않는다.** 전 목록이 `from`/`to`(`LocalDate`)이고 PRIVACY의 `range`는 정수(`Integer`)라 `3M` 같은 이름이 아니다. **받도록 바꾼다**: `range` 프리셋 코드(메타가 코드·라벨 제공)를 받고 서버가 KST 오늘 기준으로 범위를 계산한다. `from`/`to`와 함께 오면 400 | "날짜 계산은 서버"(`ui-api-principles.md`)와 KST 단일 기준에 맞는다. 차트 시계열의 받은 범위 안 토글은 그대로 ui 소유. PRIVACY의 정수 `range`는 같은 규약으로 바꾼다 | 지침서 10의 2-2절·T4(반영함), 메타는 T5. **ui 요청(2026-12-03): 미반영 — `range` 프리셋은 `listBases` 하나만 받는다. 주문·DCA 실행·사이클 이력·stats·benchmark·관리자 계좌·체결·로그 목록에도 `range`를 받아 달라. ui 11의 9(`kstDateMinusDays`·`BENCHMARK_PERIODS`·`subtractMonths` 삭제)가 이것을 기다린다** **→ 반영됨 — `e97d871b0`(2026-12-05 배포, R3보다 먼저 단독 배포), 배포 후 ui gen:types 가능.** 공용 `DateRangeQuery`로 `range`·`from`·`to`(이름 불변)를 받고, `range`와 `from`·`to`가 함께 오면 400. `range`는 시작일만 정하고(오늘 포함 기간, `ALL`은 하한 없음) 종료일은 엔드포인트 기본값. 프리셋에 `LAST_3_MONTHS`·`LAST_6_MONTHS`·`LAST_1_YEAR`·`LAST_5_YEARS` 추가. 관리자 사용자 목록·benchmark series 3개도 포함 |
| U7 | **양쪽에서 삭제(사용자 결정 2026-11-13, ui D7 — fable-ui 전달).** 필드 위치는 `UserResponse.rejectReason`(`UserResponse.java:34`). 앞서 "폐기(2026-11-12)"로 올라온 것은 ui의 미구현 spec 문서 삭제였고, 서버 삭제는 이 D7 결정이 근거다 | 지울 것: `UserResponse.rejectReason`, `AdminStatusRequest.reason`, `UserUseCase.reject`의 reason 인자, `User.rejectReason`, `NotificationRecipient.rejectReason`, 텔레그램 반려 알림의 사유 줄(`TelegramUserNotificationAdapter.java:46-47`), `users.reject_reason` 컬럼(expand/contract — 코드 삭제 배포 뒤 다음 배포에서 드롭), `constraints.md` "상태 종속 민감 필드 마스킹" 절과 `modules/api/user.md`의 해당 서술. ui는 그 필드를 읽지 않아 순서 제약이 없다 | 지침서 13 U1 묶음(반영함). **ui 제거 완료(kista-ui `9919965c`, 2026-12-03, 운영 배포됨 — 반려 화면 사유 카드·`.rejected-reason-card` 삭제, ui는 `rejectReason`을 읽지 않는다)** **→ api 코드 삭제 완료(2026-12-06, `04c2cb966`, 2026-12-06 배포 완료 — 이미지 `3b8ab2519`)**: 목록 전부 + 감사 로그(`USER_REJECT`) payload의 `reason`(관리자 화면 null, 텔레그램은 actor·chatId만). `UserRejectedEvent(userId)`는 사유가 없어 EPR 영향 없음. 반려 PATCH 본문에 `reason`이 와도 무시되어 204(`AdminUserControllerTest`로 고정). 운영 `users.reject_reason` 값 있는 행 0건(2026-12-06 조회). ~~후속: `users.reject_reason` 컬럼 드롭~~ **→ 완료(2026-12-06, `4e076011f`, root `V11__users_reject_reason_drop.sql`, 2026-12-06 배포 완료 — 이미지 `3b80fdd22`, 운영 이력 V11 성공·컬럼 제거 확인)**: `04c2cb966`이 두 role에 배포된 것(이미지 `3b8ab2519`)과 운영 값 있는 행 0건을 확인한 뒤 contract. **U7 종료** |

ui 결정에서 온 요청(fable-ui 전달 2026-11-13: 사용자가 ui 지침서 10의 결정 목록을 "모두 권장대로" 승인). 태스크 분해는 아직 하지 않았다 — 각 지침서의 해당 태스크를 실행할 때 넣는다:

| ui 결정 | api에 필요한 것 | 넣을 곳 |
|---|---|---|
| D2 `/admin/pending` 병합 | 관리자 사용자 목록의 `status` 필터 파라미터 | 지침서 10 T4 관리자 묶음 |
| D8 "보관" 전략 | 메타의 전략 상태 라벨을 동작에 맞게 바꾼다. 보관 해제 엔드포인트는 만들지 않는다. ui 기본 문구는 "종료됨(기록 보관)"이고 api가 라벨을 정하면 그것을 따른다 **→ 완료(2026-12-05, `38276032d`, 2026-12-05 배포 완료).** 확정 라벨(사용자 결정): `strategyStatuses` `ARCHIVED`="종료됨(기록 보관)", `strategyActions` `ARCHIVE`="종료", `strategyActionBlockReasons` `ARCHIVED`="종료된 전략". enum 코드·`PATCH /{id}/archive`·`ErrorCode`는 불변. 사용자 노출 `detail`도 "보관"→"종료"(예: "종료된 전략은 변경할 수 없습니다.", "보유 수량을 모두 매도한 뒤 종료할 수 있습니다.") — ui가 문구를 단언하면 갱신 | 지침서 10 T5(메타) |
| D9 VR 투자금 경로 통일 | VR 투자금 추가·인출을 재설정 요청에서 분리(다른 종류와 같은 엔드포인트) **→ expand 완료(2026-12-05, `38276032d`, 2026-12-05 배포 완료).** ① `POST /api/trading-cycles/{id}/capital-injection`이 VR도 받는다(요청 불변 `{depositAmount?, shares?, sharePrice?}`, 주식은 수량·단가 함께). ② `POST .../capital-withdrawal`은 `{amount?, shares?}` — `amount` 선택으로 완화, `shares`(양의 정수)는 VR 전용. 둘 다 없으면 400 `fieldErrors[{field:"amount","인출 금액은 필수입니다."}]`, 비VR에 `shares`면 400 field `shares`. ③ VR은 기존 vr-config 투자금과 같은 원장 동작이다: 미체결 주문 취소 + 새 버전 + 강제 롤오버(시작 전이면 첫 사이클 제자리 갱신), 마감 리포트 창 거절 없음. 응답은 `TradingCycleResponse`(시작 후면 새 사이클 기준). VR 거절 fieldErrors의 field는 요청 필드 이름(`shares`·`sharePrice`·`depositAmount`·`amount`). ④ VR `allowedActions`/`blockedActions`에 `INJECT_CAPITAL`·`WITHDRAW_CAPITAL`이 실린다. VR 인출 `NO_WITHDRAWABLE_BALANCE`는 장부 예수금≤0 **이고** 보유 0일 때만(주식 인출 가능). `RESET_VR`은 설정 재설정 전용으로 남는다. ⑤ 투자금+설정을 한 번에 바꾸던 조합은 두 요청(롤오버 두 번)이 된다. **contract 일정**: `PUT .../vr-config`·`vr-config-validations`의 `injectShares`·`injectSharePrice`·`injectDeposit`·`withdrawShares`·`withdrawDeposit`는 이번 배포에서 OpenAPI deprecated(동작 유지). ui S9가 새 경로로 전환·배포된 것을 확인한 뒤 다음 api 배포에서 5필드를 제거한다(지금 지우면 모르는 필드가 조용히 무시돼 옛 ui의 투자금이 400 없이 사라진다). **→ contract 완료(2026-12-06, ui `38f68ab2` 배포 확인 뒤)** **배포 순서**: api 먼저, ui 뒤 | 지침서 03(전략 축) 실행 때 |
| D10 DCA 다음 실행일(사용자 결정 2026-11-13: 다음 실행일만 보인다. 예정 금액·건너뛸 조건 미리보기는 만들지 않는다 — api 12 D4와 같다) | **api 변경 없음.** 규칙별 다음 실행일은 이미 응답에 있다: `DcaRuleResponse.nextExecution{usSessionDate, kstTradeDate}`(`DcaRuleResponse.java:28,33`, `DcaResponse.rules[]`, 보정 반영, 예정이 없으면 null). 화면에는 `kstTradeDate`를 쓴다 | 없음 |
| D13 내보내기 | 가계부 거래·자산 기록의 `text/csv` 응답(목록과 같은 필터 파라미터) | 지침서 10 T4 가계부 묶음 뒤. **→ 반영됨(S절, 배포 완료 2026-12-05)** |
| D14 삭제 실행 취소 | 가계부 5종의 복구 엔드포인트(`POST …/{id}/restore`). 집계(T8)가 복구를 반영해야 한다 | 지침서 10 T8과 함께. **→ 반영됨(S절, 배포 완료 2026-12-05) — 예산 제외 4종** |
| E3·E4 (= U2·U1) | 위 "api 답" 표와 같다 | 지침서 13 U1 |
| D6 스케줄러 수동 실행 화면(추가로 결정, 2026-11-13 2차) | 아래 "D6 확인 답"의 빈칸 둘: 감사 로그, 실행 여부를 알려 주는 응답 | 지침서 06(판정표가 생긴 뒤 — `runNow(step)`의 Decision을 응답으로 돌려준다) |

D6 확인 답(fable-api, 2026-11-13 — 코드와 `docs/agents/workflow-batch.md` 기준, 실행해 보지는 않았다):

- **감사 로그: 남기지 않는다.** `AdminTradingSchedulerController`는 포트만 부른다. 화면을 만들면 추가해야 한다.
- **응답: 본문이 없다.** 항상 202이고 실행은 백그라운드 가상 스레드다(`TradingSchedulerInternalController.triggerAsync`). 결과 요약은 응답이 아니라 관리자 텔레그램으로 간다. 마감은 접수 창(실제 마감 90분 전~10분 전) 밖이면 실행하지 않고 관리자 알림만 보내는데 이때도 202다. 실행 중 예외도 로그에만 남는다. **ui가 "응답을 그대로 보인다"로는 보일 것이 없다.**
- **중복 주문: 주문 슬롯 단위로 막는다.** 같은 job이 돌고 있으면 스케줄러 락(`schedulerLockService.tryRun`)이 건너뛰고, 이미 돈 날 다시 누르면 계획은 다시 계산하되 이미 있는 슬롯은 `TradingOrderSlots.excludeExisting`이 걸러 다시 저장·접수하지 않는다. 개장 수동 실행은 시각 창 판정이 없다(개장 대기 없이 즉시 접수). 결과가 불명(SUBMITTING)으로 남은 주문은 다시 만들지 않는다.
- 그래서 화면에 필요한 api 변경: ① 동기 판정 결과를 응답으로(`{accepted, reasonCode}` — 창 밖·이미 실행 중·휴장), 실행 결과는 지금처럼 텔레그램 ② 감사 로그. 지침서 06의 판정표(Decision)가 이 응답의 원천이라 06 실행 뒤에 한다. 그 전에 화면을 만들면 "요청을 보냈다"까지만 보일 수 있다.

닫힘: D15 CSV 가져오기·D16 반복 거래는 만들지 않는다(사용자 결정). `manual-fills`는 화면 없음. 이로써 ui 지침서 10·11의 사용자 결정은 전부 닫혔다.

infra 요청(fable-infra에 전달함): Caddy access log 켜기(ui D17 — 화면 사용 흔적을 볼 수단이 없다), 보안 헤더(HSTS·`X-Content-Type-Options`·frame 제한·`Referrer-Policy`)가 Caddy와 Next 설정 어디에도 없어 보인다(ui 11의 10-3, 운영 응답은 확인하지 않음).

### fable-ui 요청 (2026-11-30, S8) — `Currency.JPY` 미사용, 삭제 후보

- `shared/kernel/Currency.java`의 `JPY`는 코인 어휘 추가 커밋(`828ab16fe`, 2026-10-17)에서 들어왔고 `src/main`에서 enum 선언 말고 쓰는 곳이 없다(JPY를 내는 증권사·종목 없음). B절 ①(`70cf3ff0d`)로 `currency` 응답 필드가 enum으로 표기되면서 스펙에 `KRW|USD|JPY`가 드러났다. ui는 실제 응답에 맞춰 `Currency = USD | KRW`로 좁혀 둔다(`AccountLedgerTotals`·`DailyTransaction`·`CurrencyTradeSummary`, ui `b098842f`). api가 `JPY`를 지우면 ui의 좁힘 3곳도 지운다. 급하지 않음. → api 삭제(2026-12-06, 이 줄을 고친 커밋). 운영 배포(이미지 `ff89f8d3c`, 2026-12-06) 뒤 ui가 생성 타입을 다시 받고 좁힘 3곳을 지웠다(ui `12b995f9`, 미push).

## C. 인스턴스 구성 (fable-infra, 사용자 결정 2026-11-12)

상세: `kista-infra/docs/superpowers/fable-review/guides/03-instance-topology.md`.

- 결정: **운영 1대 + 최소 대기 1대.** 운영 스택은 1번 한 대에 모으고(fida 포함) 3 OCPU·18GB로 키운다. 2번은 비운 뒤 대기 호스트(주 1회 백업 복구 리허설, 공개 포트 22뿐, 운영 자격증명 없음). web·상태 계층 분리, 스테이징, 자체 러너는 기각.
- 실측(2026-11-12 11:32 KST, 매매 시간대 밖): 1번 2 OCPU·12GB 중 2.5GB 사용(api 531MiB, scheduler 452MiB, trading 551MiB, ui 80MiB, postgres 64MiB, DB 33MB). 2번은 실제로 1 OCPU·6GB. 별도 50GB 볼륨은 어디에도 붙어 있지 않다.
- 백업을 하루 1회(KST 02:00, 매매 세션 한가운데)에서 3회(06:40, 14:00, 22:00)로.
- fida는 KISTA에 합치든 아니든 운영 호스트로 옮긴다. 브라우저 컨테이너는 data_net에 넣지 않는다.
- 미확인: OCI 계정이 Pay As You Go인지(Always Free 전용이면 유휴 인스턴스 회수 대상일 수 있음). → 확인됨(195행)
- **2 role 전환 첫 배포의 이중 실행 위험**: api 지침서 05의 4-3절에 순서를 반영했다. `roles` 순서는 worker → web, EPR 재발행 소유는 worker.
- JVM 힙 참고: 실사용이 각 500MiB 안팎이라 지침서 05 M14의 시작값(web 1280m, worker 2048m)은 여유가 있다.
- Caddy 내부 리스너 실증 완료(fable-infra): api 스니펫 사이트 주소에 `http://:8080` 추가, UI는 `API_BASE_URL=http://caddy:8080` 하나. api 지침서 05의 7절, ui 지침서 02 태스크 8, infra 지침서 03 5-4절이 짝이다.
- infra mem_limit 시작값: web 2048m, worker 3072m, postgres 2048m. OCI 계정은 Pay As You Go 확인.
- infra `reconcile.yml`은 새 dispatch 타입 `deploy`와 옛 타입을 함께 받는다. 앱 레포의 전환은 infra 01 T6(commit status 전환)과 같이.

## D. fida (fable-fida, 사용자 결정 2026-11-12)

상세: `/Users/phs/workspace/kista/fida/docs/superpowers/fable-review/guides/01-merge-or-separate.md`.

- 결정: **fida는 별도 레포·별도 컨테이너 유지**(kista-api에 합치지 않는다). 운영 호스트만 kista-server로 옮긴다(C절).
- 계약 원본은 kista 쪽이다(지침서 05 X5 이후 privacy 모듈 `api` 패키지). fida는 응답에서 `id`만 읽도록 줄인다(fida guides/02 태스크 3). 접점은 `POST /api/internal/fida-orders` 1개, 요청 7필드 + 응답 `id`.
- kista-api 쪽 할 일 (지침서 05 X5에 함께 넣는다):
  1. `ContractWireFormatTest`에 응답 `id` 필드명을 고정하는 단언 추가(fida가 읽는 유일한 응답 필드). ✅(`ContractWireFormatTest.java:64-72`)
  2. ✅(2026-11-13, S1 세션, `820203d13`) `FidaOrderRequest.orders`에 `@NotNull` 추가. 지금은 null이면 `PrivacyTradeValidationService.inspect`·`saveBaseWithOrders`의 `orders().stream()`에서 NPE → 500 가능(코드 추론, 재현 안 함). 400이 되게 하고 테스트로 고정.
  3. fida가 보내는 `tradeDate`(매매표 제목의 M/D)를 kista는 `releaseDate`(발행일, 거래일 D-1)로 저장한다. 두 날짜의 의미를 kista 쪽에서 확정해 계약 타입 주석에 남긴다. ✅(`FidaOrderRequest.java:21` `@JsonAlias("tradeDate")`·주석)
  4. fida의 `requireSubmittable()`은 kista `PrivacyTradeValidationService`와 일부 겹치지만 400 사전 차단이라 fida에 유지. 기준 규칙은 kista.
- 같은 호스트로 옮긴 뒤 fida의 `KISTA_URL`을 내부 주소로 바꾸면 Caddy 경로 의존(2026-09-17 404 사고 원인)이 사라진다. fida 앱 컨테이너는 kista-worker에 닿아야 하고 playwright 컨테이너는 data_net에 넣지 않는다 — 네트워크 설계는 fable-infra.
- 함께 승인: fida `POST /orders/from-image` 삭제, GH Actions 수동 재실행 삭제(kista 영향 없음).

## E. 추가 검토(지침서 11~13)에서 나온 레포 간 항목 (2026-11-13, fable-api)

kista-infra에 요청:

- **엔드포인트별 호출 수 수집**(지침서 12 A1). 운영에 접근 로그와 메트릭 수집이 없어 조회 전용 기능(통계·백테스트·벤치마크·코인 지표)이 쓰이는지 알 수 없다. kista-api는 Actuator `http.server.requests`를 이미 만든다. 운영에서 그것을 모아 30일 보관하는 가장 가벼운 방법을 infra가 정한다(Prometheus 한 컨테이너, 또는 Caddy 접근 로그 집계). 30일치가 쌓이면 12의 D1·D2를 다시 본다. → 완료(infra `7556a9c`, 2026-11-20): Caddy 접근 로그를 `caddy_data` 볼륨 `/data/access/*.log`에 30일(`roll_keep_for 720h`) 보관한다. Prometheus 수집은 하지 않았다. D1·D2 재검토는 2026-12-20 이후 이 로그를 집계해서 한다. → 2026-12-28: D1은 유지하고 더 보지 않는다(12 8절), D2는 대상이 없다(15로 삭제).
- 11의 D4가 승인되면 운영 정리 SQL 2건(죽은 `scheduler_locks` 7행, 옛 `public.flyway_schema_history`)의 실행 절차는 infra 런북을 따른다. → 옛 `public.flyway_schema_history`는 2026-11-16 운영에서 drop 완료(flyway.md).
- 11 T4·T7·T5의 contract 마이그레이션(컬럼·테이블 drop)은 `check-migrations.sh`의 expand/contract 검사를 통과해야 한다. trading 스키마에도 검사가 적용되는 시점(05 D3)을 맞춘다.

kista-ui에 요청·확인:

- `GET /api/admin/accounts/{a}/strategies/{s}/trade-dates`는 ui 호출이 0이다. 쓸 계획이 없으면 삭제한다(12 F2).
- 12의 D1(주택 벤치마크 삭제)이 결정되면 `/stats/benchmark`의 주택 부분을 먼저 걷어낸다. api 코드 삭제는 그 뒤, 테이블 drop은 그 다음 배포다. → 해당 없음(D1 유지, 2026-11-13 결정, roadmap N24).
- 12의 D0이 (나)(본인·가족용 확정)면 `/pending`·`/rejected`·`/admin/pending`·`/admin/settings` 일부·`/admin/{accounts,users,trades}`가 삭제 대상이 된다. 결정 전에는 이 화면들의 리팩토링을 미룬다. → 해당 없음(D0=(가), roadmap N22).
- 13 U8: "이미 그 상태" 충돌 응답이 400에서 409로 바뀐다(`StrategyService`의 일시정지·재개·삭제). ui가 이 경우 400에 기대는 분기가 있는지 확인한다. 같은 날 배포.
- 13 U5: 사용자 알림 문구의 금액 표기가 `Currency.format` 한 가지로 통일된다(`$1234.50` → `1,234.50 USD` 계열). 푸시 알림 본문을 파싱하는 ui 코드가 있으면 알린다.
- 13 U1: 승인 전(PENDING) 사용자의 토큰에는 `role` 클레임이 없어지고, 승인 대기 화면이 쓰는 경로 말고는 403이 된다. 승인 대기 화면이 부르는 api 경로 목록을 ui가 확정해 준다.

fida에 확인:

- 운영자가 PRIVACY 기준표를 90일 동안 11번 손으로 고쳤다(`audit_logs`의 `PRIVACY_BASE_UPDATE`). fida가 보낸 값이 틀렸던 것인지 kista의 수신 검증이 놓친 것인지 원인을 나눈다(12 B5). → 닫음(2026-12-28, 12 B5): 11월 이후 수동 수정이 없다.

정정:

- `findings/09`의 "`fallbackExecution` 리스너는 EPR 기록 없음"은 틀렸다. Spring Modulith 2.1.1은 `fallbackExecution` 리스너도 `event_publication`에 기록한다(`findings/18` C절, `PersistentApplicationEventMulticaster:116-145`). 05의 판단(스트림 경로를 먼저 끊는다, EPR 한 테이블)은 바뀌지 않는다.
- 04 단계 A의 업비트 삭제 범위에서 `tradingcore/stats/adapter/out/upbit`(코인 시장 지표의 김치 프리미엄 시세)는 뺀다. 브로커 어댑터가 아니다(12의 3-4).

## F. infra 추가 검토(지침서 04·05)에서 나온 레포 간 항목 (2026-11-13, fable-infra)

원본은 kista-infra `docs/superpowers/fable-review/guides/04-ops-safety-net.md`·`05-script-workflow-structure.md`다. 둘 다 구현 전이다. 사용자가 2026-11-13에 권장안 전부를 승인했다(04 8절, 05 7절). 접근 로그만 ui D17을 따른다.

| # | 내용 | api | ui | 원본 |
|---|---|---|---|---|
| F1 | fable-ui 요청 2건(B절 2차 끝 문단)의 답. 보안 헤더는 infra `Caddyfile`의 공용 스니펫 `(site)`에 두고 앱 스니펫의 사이트 블록이 `import site <앱>` 한 줄로 받는다. `next.config.ts`에는 두지 않는다(CSP만 앱 몫). 접근 로그는 같은 스니펫에 넣는 형태·보존 30일·한계를 적었고 켤지는 ui D17이다. 순서: infra가 `(site)`를 먼저 배포 → 앱 스니펫이 import. 반대면 caddy reload가 실패해 reconcile이 롤백한다 | `deploy/server/caddy/kista-api.caddy`에 import 1줄, `CaddyRoutingTest`가 import 줄을 허용하는지 확인 | `deploy/server/caddy/kista-ui.caddy`에 import 1줄 | infra 04 2-8, T9. **완료**(2026-11-20, infra `7556a9c`·ui `bdc86260`·api `kista-api.caddy` `import site kista-api`) |
| F2 | 접근 로그의 한계: Next 프리페치(`?_rsc=`)도 요청으로 잡혀 화면 조회 수보다 많이 나온다. 정확한 조회 수가 목적이면 앱 계측이 맞다 | | D17 판단 재료 | infra 04 2-8 |
| F3 | 매매 시각 창 계약: 개장·마감 스케줄러 cron을 바꾸면 `deploy/server/trading-windows`도 바꾼다(2026-12부터 infra 가드가 이 파일을 읽어 사본이 아니다 — A8) | 스케줄러 cron 변경 시 | | infra 04 3절 |
| F4 | redis는 무인증이다. 조건은 `data_net`에 kista-api role만 붙는 것이다. 새 서비스를 `data_net`에 붙이지 않는다 | compose 변경 시 | | infra 04 3절 |
| F5 | **(완료 2026-11-24, infra 5d8601a 짝 — 실제 대상은 api 5곳(`server-deploy.yml:5`·`deploy/server/README.md:40`·`docker-infra.md:11·13`(blue/green은 "결정: blue/green" 절)·`architecture-map.md:145`) + ui 3곳, 줄 번호는 아래 열과 달랐다)** infra `docs/superpowers/specs/2026-10-02-deploy-reconcile-design.md`를 `docs/design.md`로 줄인다(사용자 승인됨, infra 05 T6 — 01~05 실행이 끝난 뒤). infra가 파일을 옮기는 날 링크를 바꾼다 | `deploy/server/README.md:113`, `docs/architecture-map.md:154`, `.github/workflows/server-deploy.yml:5` | `deploy/server/README.md:41`, `.github/workflows/server-deploy.yml:115` | infra 05 2-4, T6 |
| F6 | infra를 설명하는 문서의 어긋난 서술(A절·infra 02 8절 목록에 없던 것): `.gpg`·`scripts/env.sh`·`ENV_PASSPHRASE`·`.env.example`(sops 전환), `scripts/backup.sh`·`0 2 * * *`(경로·주기), `/opt/kista-api/caddy` 마운트(→ `/opt/kista-infra/routes`), 앱 `.env`의 `API_DOMAIN`·`UI_DOMAIN`, "롤백은 헬스 재검증 없음", App 설치 범위, 수동 롤백 명령 3벌 | ✅(2026-11-13, fable-api) `deploy/server/README.md`·`docs/agents/docker-infra.md`·`docs/architecture-map.md` 수정. 백업 서술은 infra README 링크로 바꿔 F7의 api 몫도 함께 끝냈다 | 같음 | infra 05 9절 |
| F7 | 백업 주기를 매시간으로 바꾼다(사용자 승인됨, infra 04 T3) **완료**(2026-11-21, infra `1c6c903`). `docs/agents/docker-infra.md`의 백업 서술은 infra README 링크로 | `docs/agents/docker-infra.md:160-170` | | infra 04 2-4 |

## G. 추가 검토 2차(지침서 14·15)에서 나온 레포 간 항목 (2026-11-14, fable-api)

원본은 `guides/14-market-data-provider.md`(공용 시세를 Alpaca로)와 `guides/15-crypto-removal.md`(크립토 전부 삭제)다. 사용자가 2026-11-13 밤에 방향을 정했고 세부 결정(14 D1~D5, 15 C1~C5)은 답을 기다린다. **G1~G3은 ui가 먼저 배포해야 api가 삭제할 수 있다.**

| # | 내용 | api | ui·infra | 원본 |
|---|---|---|---|---|
| G1 | 코인 화면 제거. ui가 걷을 것: 위젯 `crypto-market-indicators`(`GET /api/crypto-market-indicators`), 계좌 상세의 코인 포트폴리오(`/crypto-portfolio`·`/crypto-prices`), 계좌 등록의 업비트·바이낸스 선택과 허용 IP 안내, 전략 생성·DCA 설정의 코인 분기(BTC·ETH, 시장가, 실행 시각 `executionHour`, 최소 주문 금액), USDT 표기 분기, `BROKER_IP_NOT_ALLOWED` 처리, 관리자 설정의 `allowedIp`. api 쪽 grep 집계로는 ui 160파일에 859회 언급이 있다(`findings/20` 5-4절) | 15 T4는 ui 배포 뒤 | ui: 선행 작업 | 15 단계 U |
| G1 ↳ | **ui 제거 완료(kista-ui `6a3e0a14`, 2026-11-16 운영 배포 — 이미지 `8743fa99`).** 지침서 12 T0~T5를 전부 했다. 메타 `brokers[].market`·`minOrderAmount`·`amountScale` 참조도 지웠다(G2 2차, ui 12 T4). T0 운영 확인(2026-11-15): 코인 계좌·전략 live 0, 미체결 0, 미완료 이벤트 0. 15 T4가 데이터를 지우기 전까지 남는 표시 문제: 과거 USDT 체결이 달력·관리자 체결 표에 `$`로 보이고, 정책 JSON에 `UPBIT`·`BINANCE` 키가 남아 있으면 관리자 설정에 토글이 보인다. api 15 T4 착수 조건이 충족됐다 | 15 T4 진행 가능 | ui: 완료(배포됨) | ui `PROGRESS.md` S1 |
| G1 ↳↳ | **api 15 T4 배포 완료(2026-11-16 16:19 KST, `090dea39d`).** 코인 코드·데이터 삭제(V23)와 응답 필드 삭제(`/api/market/fear-greed`의 `crypto`, `DcaRuleRequest/Response.executionHour`, 관리자 설정 `allowedIp`, `ErrorCode.BROKER_IP_NOT_ALLOWED`·`BROKER_WITHDRAWAL_ENABLED`, `DcaSkipReason` 코인 3상수, `ApiKeyExpirySource.BROKER_API`, enum 상수 BTC·ETH·MARKET·UPBIT·BINANCE·USDT). 배포 뒤 ui: `gen:types` 재생성 + `brokerCredentials.ts:16` 매핑 1줄·테스트 1건 삭제(Q-15) | ui 통지 필요 | api: 배포 완료 | 15 T4 |
| G1 ↳↳↳ | **ui gen:types·brokerCredentials 정리 완료(kista-ui `a08e088b`, 2026-11-16).** 종목·브로커 메타 필드(`brokers[].market`·`minOrderAmount`·`amountScale`, 종목 `markets`·`market`) 참조 0건(`isStockTicker` 제거 — 11-16 회신의 "0건"과 달리 읽고 있었으나 없으면 주식 폴백이라 운영 위험 없음) — **15 T6 배포 가능** | 15 T6 진행 가능 | ui: 완료(push 전) | ui 회신 2026-11-16 |
| G2 | `/api/meta`에서 값이 빠진다: `brokers`의 `UPBIT`·`BINANCE`, `tickers`의 `BTC`·`ETH`, `orderTypes`의 `MARKET`, DCA의 허용 종목·주문 유형. 그 뒤 2차로 `brokers[].market`·`minOrderAmount`·`amountScale` 필드 자체를 지운다(15 C4) | 15 T4, T6 | ui: 1차는 값이 없어도 깨지지 않는지 확인, 2차는 필드 참조를 먼저 제거 | 15 2-2절 |
| G2 ↳ | **api 2차(필드 삭제) 완료(2026-11-20 `599c541df`, 배포됨 — 운영 이미지 조상 확인).** `/api/meta`에서 `brokers[].market`·`minOrderAmount`·`amountScale`과 종목 `markets`·`market`이 빠진다. 최상위 `markets`(가계부)는 남는다. ui 제품 코드의 참조가 0건인 것은 2026-11-20에 다시 확인했다(남은 곳은 생성 파일 `shared/lib/api-types.ts`뿐). api 배포 뒤 ui는 `gen:types`만 다시 돌리면 된다 | api 배포 뒤 ui 세션 | ui: `gen:types` | 15 T6 |
| G3 | `GET /api/market/fear-greed` 응답에서 `crypto` 필드가 사라진다(CNN만 남는다). → 2026-11-23 `c596e5f99`로 되살렸고 유지한다(2026-12-29 결정, api `decisions.md`) | 15 T4 | ui: `widgets/fear-greed-card`에서 먼저 제거 | 15 2-2절 |
| G4 | 벤치마크 비교 응답의 환율이 토스 실시간 값에서 하루 1회 갱신되는 참고 환율(Frankfurter)로 바뀐다. 출처 라벨이 `TOSS_INVEST`에서 바뀌고 환율 기준일이 함께 내려간다 | 14 T4 | ui: 출처 라벨을 값으로 분기하고 있으면 수정, "참고 환율(기준일)" 문구 | 14 4-3절 |
| G5 | `GET /api/market/candles`는 비인증 공개 엔드포인트다. 시세 공급자 약관(재배포 제한) 때문에 로그인 필요로 바꾸려 한다. ui가 로그인 전 화면에서 차트를 쓰는지 알려 달라 | 14 D2 뒤 | ui: 회신 | 14 0절 D2 |
| G6 | 차트 일봉의 출처가 토스에서 Alpaca로 바뀐다. 조정 방식은 지금과 같게 유지한다. 값이 달라지는 것이 확인되면 이 행에 적는다 | 14 T3 | ui: 변경 없음(예정) | 14 9절 |
| G6 ↳ | **api 14 T3 Task 5 완료(2026-11-20, 배포됨).** 차트 일봉이 공용 시세(Alpaca)로 바뀐다. 조정 방식은 토스 호출과 같은 원시가(RAW)다. 출처가 달라 거래량·장중 극값이 토스 값과 소수 단위로 다를 수 있다. 내부 `interval` 인자는 지워졌고 공개 `/api/market/candles`의 파라미터는 그대로다 | 14 T3 | ui: 변경 없음 | 14 9절 |
| G7 | 마감 리포트와 그 알림이 마감+10분에서 마감+20분으로 늦어진다. 화면에 리포트 예정 시각을 적은 곳이 있으면 고친다. infra `trading-guard.sh`의 시각 창(F3)이 리포트 종료 시각을 포함하는지 확인한다 | 14 T3 | ui·infra: 확인 | 14 D3 |
| G7 ↳ | **infra 완료(2026-11-21)**: `trading-guard.sh` 마감 창 화~토 04:20~06:30 KST(경계 bats 포함), infra main `b7f8dc9` — push·배포 완료(사용자 승인, infra Server Deploy 44786728303 success). T3 배포 전 조건 충족. 확정 종가 보류일의 매시 :05 재시도(마감 40분 뒤~KST 자정)는 가드 창을 넓히지 않는다(끊겨도 다음 정각에 재시도, infra 동의) | 14 T3 | infra: 완료(배포됨) | 14 11절 |
| G7 ↳↳ | **해소(2026-12-16)**: infra `trading-guard`가 api의 `deploy/server/trading-windows`를 읽는다(api `90e5f508d`, 12-16 배포). 마감 창은 01:20~06:40 KST라 06 T2의 마감+20분 리포트를 덮는다. 06:30 상향 요구는 이 파일로 대체됐다 | 06 T2 | infra: 완료 | — |
| G8 | 운영 secret에서 뺄 키: `TOSS_ADMIN_CLIENT_ID`·`TOSS_ADMIN_CLIENT_SECRET`(**14 몫 완료 2026-11-29: api T5b `7e293373d` 배포 06:46Z 뒤 kista-infra `68ea1cf`(Server Deploy 46235776555 success 07:00:06Z)로 sops·서버 `.env`에서 제거 0건 확인, worker 06:58:58Z·web 06:59:30Z 재생성, healthy·ERROR 0**; 14 T5b 배포 뒤 — 2026-11-28 T5를 나눠 환율 전환(T4) 전에는 관리자 키를 남긴다), `CMC_API_KEY`·`HEARTBEAT_CRYPTO_URL`·업비트 관련 키(15 T4 배포 뒤). 배포 전에 빼면 기동이 실패할 수 있으니 순서를 지킨다. healthchecks.io의 코인 체크 삭제와 토스 관리자 키 폐기는 사용자 작업이다 | 배포 완료를 이 행에 표시 | infra: 완료(14·15 몫 모두) | 14 8절, 15 3절 |
| G8 ↳ | **15 T4 몫 완료(kista-infra `0f48c57`, 2026-11-16 17:41 KST push, Server Deploy run 43833199985 success).** 서버 `/opt/kista-api/.env`에서 `CMC_API_KEY`·`HEARTBEAT_CRYPTO_URL` 제거 확인, 재적용 뒤 세 role healthy·ERROR 0. `UPBIT_*`·`BINANCE_*`·`KIS_*`는 처음부터 없음. healthchecks.io 코인 DCA 체크는 사용자가 삭제. infra 운영 설정(Caddy·모니터링·alert·runbook)에 코인 잔재 없음. 남은 것: `TOSS_ADMIN_CLIENT_ID`·`TOSS_ADMIN_CLIENT_SECRET`(14 T5b 배포 뒤 — 2026-11-28 T5를 나눠 환율 전환(T4) 전에는 관리자 키를 남긴다) | 14 T5 몫만 남음 | infra: 완료 | infra 회신 2026-11-16 |

| G9 | DCA 종목에 `BITO`·`EETH`가 추가된다(`/api/meta`의 `tickers`와 DCA 허용 종목). ui가 종목 목록·아이콘·설명을 하드코딩한 곳이 있으면 고친다. 메타만 쓰면 변경 없음 | 15 T0 | ui: 확인 | 15 2-4절 |

2026-11-14 사용자 확정: 14 D1 Alpaca·D2~D3 권고대로, 주문 경로의 현재가는 계좌 증권사(14의 3-5절), 15 C2~C5 권고대로. G5(차트 엔드포인트 인증)는 ui 회신을 받았다(아래 "ui 회신" 표). **사용자 확정(2026-11-14): 비회원 차트는 나와야 한다. `GET /api/market/candles`는 공개로 유지하고 api는 14 D2의 인증 전환을 하지 않는다(14의 11절). ui는 할 일이 없다.**

### ui 회신 (2026-11-14, fable-ui — 추가 요청 3차)

근거는 kista-ui `docs/superpowers/fable-review/findings/t-guide-premises-07-11.md` 6절이다. ui 쪽 규칙은 `guides/00-roadmap.md`, 코인 제거는 `guides/12-crypto-removal.md`(신규)다.

| 항목 | ui 상태 |
|---|---|
| G1 코인 화면 제거 | **미실행.** ui 지침서 12로 태스크를 만들었고 실행 순서의 맨 앞(S1)이다. 끝나면 이 행 아래에 "ui 제거 완료(커밋 해시, 배포일)"를 적는다. 그 기록이 없으면 15 T4를 진행하지 않는다. ui도 push 전에 운영 코인 계좌 0건을 본다(12의 T0, 15 T3의 확인 SQL) → 완료(2026-11-16, 259행) |
| G2 메타 값·필드 | 1차(값이 빠짐): 지금 코드도 깨지지 않는다(선택지가 비어 안 보인다). 2차(`brokers[].market`·`minOrderAmount`·`amountScale` 필드 삭제): ui 참조 제거는 12의 T4다. G1과 같은 기록으로 알린다. 지금 읽는 곳은 `entities/meta/model/{types.ts:33-42,marketRules.ts:16-17}`, `shared/lib/api-schema.ts:56-114` |
| G3 fear-greed의 `crypto` | 12의 T1. 미실행 → 완료(2026-11-16, 259행). 2026-11-23 `c596e5f99`에서 크립토 지수 조회를 일부러 되살려 지금 응답에는 `crypto`가 있다 |
| G4 환율 출처 라벨 | ui에 `TOSS_INVEST`나 환율 출처를 값으로 분기하는 코드가 없다(`git grep` 0건). 응답 필드 이름이 바뀌면 타입 재생성으로 드러난다 |
| G5 `GET /api/market/candles`를 로그인 필요로 | **비회원 화면이 쓴다.** `/dashboard`는 비보호 경로이고 비회원에게도 `DashboardMarkets` → `MarketChartCard`(`widgets/dashboard/MarketChartCardInner.tsx:86`)가 차트를 그린다. 로그인 필요로 바꾸면 비회원 대시보드의 차트가 401이 되고, `clientFetch`의 전역 401 처리가 로그아웃·리로드를 되풀이할 수 있다. 바꾸려면 ui가 먼저 비회원에게 차트를 그리지 않게 해야 한다(같은 날이 아니라 ui 먼저). ui 지침서에는 이 태스크가 아직 없다. api가 14 D2를 실행하기로 하면 이 행에 적어 달라 |
| G7 마감 리포트 시각 | 화면에 리포트 예정 시각을 적은 곳이 없다(`git grep "마감 리포트"` 제품 0건) |
| G9 `BITO`·`EETH` | 종목은 메타에서 온다. 하드코딩은 `features/admin/settings/ui/AdminSettingsForm.tsx:31`의 `DCA_TICKER_SUGGESTIONS = ['UPRO','QLD','BTC','ETH']` 하나이고 12의 T2가 `BTC`·`ETH`를 `BITO`·`EETH`로 바꾼다 |
| 13 U5 계좌 범위 `daily-trades` | ui 호출 0건 확인. ui가 부르는 것은 유저 범위 `GET /api/daily-trades` 하나다(`entities/trade/api/index.ts:74`) |
| 13 U8 오류 상태(409·502) | ui 제품 코드에 HTTP 400에 기대는 분기가 없다. 상태 코드 분기는 401(`shared/lib/api-client/index.ts:95,102`), 404(`widgets/strategy-detail/orderBannerCopy.ts:61`), 401·403(`app/api/trades/stream/route.ts:33`), 500 이상(`app/api/auth/reapply-done/route.ts:21`, `shared/lib/proxy/routeHelpers.ts:14`), 204뿐이다. 400 → 409·502 변경은 ui 변경 없이 받을 수 있다. 다만 ui 지침서 06의 "서버 재시작 안내"가 502·503을 상태 코드로 묶으므로, 증권사 오류의 502가 그 안내로 보이지 않게 오류 코드로 구분할 수 있어야 한다(`ENGINE_RESTARTING` 같은 코드가 본문에 있으면 된다) |
| 13 U1 승인 대기 사용자의 허용 경로 | ui가 PENDING·REJECTED 화면에서 부르는 upstream 경로: ① `GET /api/auth/me` ② `GET /api/auth/status-stream`(ui 지침서 11 태스크 4가 ①의 주기 조회로 바꾸고 지운다. ui 먼저) ③ `POST /api/auth/approval-requests` ④ `POST /api/auth/logout` ⑤ `POST /api/auth/refresh` ⑥ `PUT /api/settings/telegram`, `PATCH /api/settings/notification-channel` ⑦ `DELETE /api/settings/telegram` ⑧ `POST /api/client-errors` ⑨ `POST /api/auth/kakao/callback`(로그인 직후). FCM 등록과 계좌·전략 경로는 부르지 않는다. PENDING 토큰에서 `role` 클레임이 빠지는 것은 ui 지침서 11 태스크 2의 보정에 넣었다 (2026-11-30 ui `18b9a1b1`: ②는 빠졌다 — 대기 화면이 ① `GET /api/auth/me`를 30초마다 부른다) |
| 10 T11 | 받았다. 전략 단건은 이미 있는 `GET /api/trading-cycles/{id}`를 쓰고 ui가 기다리는 것은 `GET /api/accounts/{id}` 하나다 |
| 10 T5 | 받았다. ui 05 태스크 2(runtime-config 통합)와 04 태스크 6의 VR 램프 기본값 사본 삭제는 05 단계 M 뒤로 미뤘다. root 소유 값(`userStatuses`, 라벨)은 오는 대로 쓴다 |
| 10 T4·13 U8·15 단계 U의 배포 | 규칙을 맞췄다(ui 로드맵 4-4): 모양이 바뀌는 것은 같은 날, 서버가 지울 것은 ui 먼저. ui 실행 세션이 준비되면 해당 행에 "ui 준비됨(커밋 해시)"을 적는다 |
| 10 T8 가계부 집계 명세 | 다른 명세는 없다. ui 지침서 05의 2-1절 입출력을 그대로 쓴다 |

### ui 회신 (2026-11-16, fable-ui — main `8743fa99` 기준 읽기 전용 조사)

| 항목 | 내용 | api가 할 일 |
|---|---|---|
| 15 T4의 계약 상수 삭제(`questions.md` Q-15) | `BROKER_IP_NOT_ALLOWED` 참조 0건. `BROKER_WITHDRAWAL_ENABLED`는 문구 매핑 1줄(`entities/account/model/brokerCredentials.ts:16`)과 테스트 1건 — 코드가 안 오면 서버 `detail`로 폴백한다. `DcaSkipReason` 셋은 테스트 픽스처뿐이고 모르는 값은 코드 문자열로 폴백한다. `BROKER_API`는 수기 타입의 죽은 멤버. **배포 순서 제약 없음, api가 먼저 지워도 된다** | 15 T4 배포 뒤 이 표에 완료를 적는다. ui는 다음 `gen:types` 때 매핑 1줄·테스트 1건을 지운다 |
| 15 T6 | `brokers[].market`·`minOrderAmount`·`amountScale`·`executionHour`·`allowedIp`를 읽는 제품 코드 0건. 종목의 `markets`·`market`은 없으면 주식으로 판정한다. **최상위 `markets`(가계부 시장)는 지우면 화면이 깨진다** | 최상위 `markets`는 남긴다(15의 11절) |
| H절 로그아웃 | 프록시(`app/api/auth/logout/route.ts:18-27`)는 지금도 RT 쿠키만 보낸다. ui 지침서에 AT를 싣는 항목이 없다. 넣는다면 ui 지침서 11 태스크 2이고 2줄이다. 순서는 api 먼저 | H절의 ①(로그아웃 경로를 무효 토큰 익명 통과에)은 사용자 승인 뒤 S12 남은 작업과 같은 커밋에서 한다. 그 배포 뒤 ui에 알린다 |
| 13 5절 요청 ①~④ | ui 코드로 끝난 것은 없다. ① `status` 클레임: ui는 아직 읽지 않고 생겨도 깨지지 않는다 ② `TOKEN_STALE_ROLE`: ui 변경 없이 받는다(401 → 갱신 → 재시도) ③ **`status-stream`은 ui가 아직 구독한다**(`app/pending/PendingStatusWatcher.tsx:10`) — api는 지우지 않고 PENDING 허용 경로에 남긴다(→ ui 구독 제거 배포 뒤 U2로 삭제, 2026-12-06) ④ `rejectReason`을 읽는 제품 코드 0건 | PENDING 차단 구현 때 허용 경로 9개에 `GET /api/auth/me`·`status-stream`이 들어 있는지 확인 |
| PENDING AT에서 `role` 제거 | 코드 추적으로는 깨지는 화면이 없다(proxy는 JWT의 `role`을 읽지 않고 `/me` 본문을 읽는다, 403은 로그아웃을 일으키지 않는다). 운영은 `approvalRequired=false`라 실제 PENDING 사용자로 본 적은 없다 | 없음 |
| 계좌 등록 `broker` 생략(Q-14) | 생략 경로 0건 | 없음(Q-14는 MOCK 기본값 유지) |
| 2026-11-16 삭제한 `trade-dates`·계좌 범위 `daily-trades` | 제품 호출 0건. 생성 타입에만 남았고 다음 `gen:types`에서 빠진다 | 없음 |
| 10 T7 `fieldErrors`, 13 U8 | ui 스위치는 꺼져 있어 api가 먼저 내도 안전하다. HTTP 400에 기대는 분기는 여전히 0건 | 없음 |

## H. S12(13 U1 중 PENDING 차단 제외) 실행에서 나온 ui 영향 (2026-11-15, fable-api 실행 세션)

ui 코드 변경은 필요 없다. ui가 부르는 `/api/auth` 경로 6개(`kakao/callback`·`refresh`·`logout`·`me`·`approval-requests`·`status-stream`)의 인가 결과는 그대로다.

- `POST /api/auth/logout`: RT 쿠키가 없거나 그 RT가 이미 회전·삭제됐어도 `Authorization`의 AT가 유효하면 그 AT(jti)를 막는다. 전에는 RT가 DB에 있을 때만 막았다. 로그아웃 뒤 같은 AT로 부르면 401 `TOKEN_BLACKLISTED`다(코드는 기존 것).
- `/api/auth/**` 중 공개는 `POST kakao/callback`·`POST refresh`·`POST logout`뿐이다. 그 밖의 경로는 토큰이 없으면 401이다(전에는 없는 경로가 404, 메서드가 틀리면 405였다). ui가 새 비로그인 경로를 `/api/auth` 아래에 원하면 api의 `RootSecurityPolicy` 공개 목록에 더해야 한다.
- **ui 요청(로그아웃 때 AT가 실제로 막히려면)**: ui 프록시 `app/api/auth/logout/route.ts:18-27`은 RT 쿠키만 보내고 `Authorization`을 보내지 않는다(RT가 없으면 api를 부르지도 않는다). 그래서 로그아웃해도 AT의 jti는 한 번도 블랙리스트에 들어가지 않았고, 그 파일의 주석 "AT 블랙리스트 등재"는 사실과 다르다. api는 이제 AT만 와도 막으므로 ui가 `Authorization: Bearer <AT 쿠키>`를 함께 보내면 된다. 순서가 있다: 지금은 만료된 AT를 실으면 `JwtAuthFilter`가 컨트롤러 전에 401로 끊어 RT 삭제까지 건너뛴다(`RootSecurityPolicyTest.authRoutes_invalidTokenStays401WithErrorBody`가 고정한 기존 동작). 그래서 ① api가 먼저 `POST /api/auth/logout`을 무효 토큰 익명 통과 목록(`anonymousFallbackMatchers`)에 넣고 ② 그 배포 뒤 ui가 AT를 싣는다. ①은 이번 범위(13 5절의 5건) 밖이라 하지 않았다 — 사용자 승인 대기. **→ 순서가 뒤집혔다: ui가 ② `6596acbc`(2026-11-30)를 먼저 내 만료·차단 AT로 로그아웃하면 401로 RT가 DB에 남았다. ①을 2026-12-06 사용자 승인으로 반영(`RootSecurityPolicy.LOGOUT`, 커밋은 이 줄을 고친 커밋). 배포 뒤 ui 변경 없음. 2026-12-06 운영 배포 완료(이미지 `1bd021a33`, kista-web·kista-worker healthy — `205492c09` 단독 배포는 문서 예산 bats로 막혀 `99b18ef36`로 고친 뒤 함께 나갔다).**
- PENDING 차단(`role` 클레임 제거, 허용 경로 9개)은 이번에 하지 않았다. E절·G절 회신의 내용은 그대로 유효하다. 차단은 2026-12-24 일정 #2-1(`22e6add3f`)로 따로 나갔다(13의 U1 실행 결과).


## I. 05 단계 M 전환 배포에서 나온 레포 간 항목 (2026-11-15, fable-api 재검토)

근거는 `findings/29-merge-readiness.md` 부록 D(kista-infra 2026-11-15 `7191500` 기준 읽기 전용 조사), 런북은 `guides/05-modules-and-processes.md` 14-3절. kista-infra는 이 세션에서 고치지 않았다.

### I-1. kista-infra가 전환 전에 브랜치로 준비할 것 (main에는 전환 당일 3단계에서 넣는다)

- `state/kista-api.yml`의 `roles` 키를 `kista-worker`·`kista-web` 둘로 바꾼다. **값은 그때의 옛 SHA 그대로 둔다** — `resolve-request.sh:39-43`이 요청이 state보다 새것일 때만 채택하므로, 새 SHA를 미리 적으면 수동 reconcile이 "변경 없음"으로 끝난다.
- 같은 커밋에서 role 3개가 박힌 픽스처를 본다: `.github/tests/{reconcile,drift,request}.bats`, `README.md`의 배포 구성도. 픽스처가 실제 state 파일을 읽지 않으면 고칠 것이 없을 수 있다 — bats를 돌려 판단한다.
- 이 커밋이 main에 들어가는 순간부터 kista-api의 push는 새 role로 자동 배포된다. 그래서 옛 `kista-scheduler`·`kista-trading`을 정지한 **뒤에** 넣는다(먼저 넣으면 worker와 옛 role이 함께 돈다). state는 `reconcile.yml`만 쓰는 파일이라, 진행 중인 `deploy-kista-api` 실행이 없을 때 넣는다.

### I-2. 전환이 기대는 kista-infra의 지금 동작 (바꾸면 05 14-3절을 같이 고친다)

| 동작 | 위치 | 전환에서의 쓰임 |
|---|---|---|
| 번들의 `roles`와 state의 role 키가 다르면 서버를 건드리기 전에 실패 | `build-bundle.sh:17-20` | M 합병 push가 자동으로 배포되지 않게 하는 유일한 장치 |
| roles에서 빠진 서비스의 컨테이너를 지우지 않는다(`--remove-orphans` 없음) | `reconcile.sh:142` | 옛 컨테이너는 사람이 `docker stop`·`rm` 한다. 정지해 둔 옛 컨테이너가 롤백 수단이다 |
| 자동 롤백은 직전 release의 compose로 되돌린다 | `reconcile.sh:76` | 새 role 이름은 직전 compose에 없어 실패한다(exit 2). 전환의 롤백은 서버에서 `reconcile.sh kista-api <옛 release id>` 직접 실행 |
| 수동 `Reconcile App`은 state보다 옛 SHA를 무시한다 | `resolve-request.sh:39-43,70-74` | 워크플로로는 롤백할 수 없다 |
| role 이미지 변수는 role 이름에서 만든다(`KISTA_WORKER_IMAGE`) | `state-lib.sh:22` | api compose의 변수 이름이 여기에 맞아야 한다 |
| 앱 reconcile에는 매매 시간대 가드가 없다 | `server-deploy.yml:103-114` | 시간대는 사람이 지킨다 |
| 릴리스 5개 보존, `previous` 심링크 | `reconcile.sh:182-199` | 전환 전 `current`의 release id를 적어 둔다 |

### I-3. 전환 뒤에 따로 할 것 (kista-infra)

- (완료 — infra `03355b3`·api `476f96d8c`, 2026-11-24 push·배포, 2026-11-29 실표본 확인) 엔진 대역 `lb_try_duration` 5초: 그때 `Caddyfile:9`의 `(upstream)` 스니펫이 전 대역 120초를 준다. 인자를 하나 더 받게 하거나 엔진용 스니펫을 따로 둔다(infra 지침서 03 5-5절, api 05 7절). api 스니펫의 `handle_errors`(`ENGINE_RESTARTING`)와 같은 배포.
- `reconcile.yml:50` 주석과 `timeout-minutes: 45`의 "role 3개" 전제 (해결 — 아래 2026-11-24 줄).
- (2026-11-24 완료, push·배포됨) 엔진 대역: infra `Caddyfile`에 `(upstream-stop-first)`(5초)를 추가했다(`(upstream)` 120초는 그대로, 현 스니펫 adapt 결과 동일). api 스니펫은 `@scheduler`·`@trading`이 `vars engine 1` + `import upstream-stop-first`, `handle_errors 502 503 504`가 `import site-headers` 뒤 `ENGINE_RESTARTING`을 낸다(`import site-headers`가 없으면 `(site)`의 보안 헤더가 빠진다 — 03 5-5). **배포 순서는 infra 먼저**다. api가 먼저 나가면 `upstream-stop-first`가 없어 reload가 하드 실패하고 reconcile이 스니펫을 원복한다. 옛 api release의 `import upstream`은 계속 유효하다. api가 새 스니펫을 쓰는 동안 infra를 이 변경 이전으로 되돌리면 안 된다. `ErrorCode.ENGINE_RESTARTING`은 api 세션이 476f96d8c 위 별도 커밋으로 넣었다(openapi enum에 실려 ui 타입이 code를 안다). 그 아래 미push 커밋(market 소스)이 이미 web·worker 교체를 부르므로 함께 나가면 추가 재시작은 없다. 스니펫만 config 범위로 따로 내보내려면 476f96d8c까지만 push하고 상수 커밋은 다음 코드 배포에 태운다. reconcile.yml의 "role 3개" 주석은 infra `39f71e2`에서 이미 고쳤다. 45분 산식에 worker 정지 유예(200s×2)를 더했고, 다시 계산해도 45분 안이라 값은 유지한다.
- drift-check는 전환 중에는 조용하다(옛 컨테이너를 전부 정지하므로). 무중단 변형을 고르면 `kista-api: 고아 kista-api` 알림이 한 번 온다.

### I-4. 의심 사항 (확인하지 못했다)

- api `deploy/server/README.md`의 롤백 절("state를 그 SHA로 수정·커밋한 뒤 dispatch")은 `resolve-request.sh`의 로직으로는 "변경 없음"이 된다. 실행해 보지는 않았다. 맞다면 README를 "서버에서 `reconcile.sh <app> <release id>`"로 고친다(infra README의 수동 복구 절과 같게). → 해소(README 롤백 절이 reconcile.sh 직접 실행으로 바뀜, infra 05 15절 몫 완료).
- 자동 배포를 잠시 끄는 스위치가 두 레포 어디에도 없다. 전환은 I-2 첫 줄로 버티지만, 다음에 role 구성이 또 바뀔 일이 있으면 워크플로 변수 하나(`DEPLOY_PAUSED`)를 두는 편이 낫다 — 지금은 만들지 않는다.
- api `deploy/server/docker-compose.yml:80` 주석("`TradingSchedulerInternalController`가 게이팅 없이 항상 노출")은 코드와 다르다(`:21`에 게이트가 있다). `compose-invariants.bats`는 재발행 플래그를 `kista-trading`만 단언해 `constraints.md`의 서술보다 좁다. 둘 다 M의 배포 파일 수정에서 없어진다. (2026-11-15 P4: 주석은 고쳤다.)
- P4(2026-11-15): compose `environment:`의 `SCHEDULER_ENABLED`가 `KISTA_ROLE`(kista-api=web, kista-scheduler·kista-trading=worker)로 바뀌었다. kista-infra 쪽 secrets·reconcile에는 두 키 모두 없어 할 일이 없다. M에서 role 이름이 `kista-web`·`kista-worker`로 바뀔 때 값은 그대로 따라간다.

### I-5. kista-infra 회신 (2026-11-16, infra `344da10` 기준 — fable-infra 읽기 전용 조사)

- **I-2 표의 7개 동작은 그대로다.** 줄 번호만 옮겨졌다: `build-bundle.sh:19-23`, `reconcile.sh:144`(`--remove-orphans` 없음), `reconcile.sh:76`(자동 롤백), `resolve-request.sh:39-43`·`:70-72`·`:75-79`, `state-lib.sh:22`, `reconcile.sh:183-194`(release 5개).
- **보정 1**: M 합병 push가 멈추는 첫 지점은 `resolve-request.sh:70-72`("state에 없는 role")이고 `build-bundle.sh`는 두 번째다. 서버는 건드리지 않는다.
- **보정 2**: 전환 배포에서 새 role의 헬스 게이트가 실패하면 자동 롤백이 exit 2로 끝나고 실패한 새 컨테이너가 떠 있는 채로 남는다(코드 읽기 기준). 옛 role을 올리기 전에 `docker stop`이 먼저다.
- **I-1은 시작되지 않았다.** → I-1 완료(2026-11-20, `a163fdd53` 2 role 전환, infra state roles 키 kista-worker·kista-web). infra 로드맵에는 있다(infra `guides/03-instance-topology.md` 5-1·T7). bats 픽스처는 실제 state를 읽지 않는다. 같이 고칠 문서: infra `README.md:30-31`, `server-deploy.yml:98,101` 주석.
- **I-4 첫 항목은 맞다.** 워크플로로는 후퇴할 수 없다. 올바른 롤백: 서버에서 `nohup bash /opt/kista-infra/bin/reconcile.sh kista-api <옛 release id>` 뒤 `state/kista-api.yml`을 실제 적용 SHA로 수동 커밋(infra `README.md:64-69`). api `deploy/server/README.md`의 롤백 절은 05 단계 M의 배포 파일 수정에서 고친다(05의 15절).
- **G7(`trading-guard.sh:13-14`)**: 개장 창 월~금 22:20~23:40 KST, 마감 창 화~토 04:20~06:20 KST, 고정 KST(서머타임·휴장·조기 마감 개념 없음). infra 배포의 compose·`.env` 해시가 바뀔 때만 적용되고 앱 reconcile에는 없다. api 답(2026-11-16 운영 `trading.scheduler_locks`): 마감 배치는 마감 30분 전에 시작해 리포트까지 한 번에 돌고, 2026-11-13 거래일은 05:30:00 → 06:10:10 KST였다(리포트 자체는 약 10초). 14 T3으로 리포트가 마감+20분이 되면 비서머타임 종료가 06:20:10쯤이라 창 상한(06:20)을 넘는다 → **14 T3 배포 전에 infra가 상한을 06:30으로 올린다**(`trading-guard.bats` 포함). 조기 마감일의 마감 배치는 그날 마감 30분 전(비서머타임 02:30 KST, 서머타임 01:30)에 시작해 창 밖이다 — 가드가 덮지 못하는 기존 공백이고 infra 배포를 그 시각에 하지 않는 것으로 버틴다. 백업 cron(06:40 KST)과는 겹치지 않는다.
- **G8(sops `secrets/kista-api.env`)**: `KIS_*`·`UPBIT_*`·`BINANCE_*` 없음. 제거 대상 넷(`TOSS_ADMIN_CLIENT_ID`·`TOSS_ADMIN_CLIENT_SECRET` — 2026-11-29 infra `68ea1cf`, `CMC_API_KEY`·`HEARTBEAT_CRYPTO_URL` — 2026-11-16 infra `0f48c57`)은 모두 제거됐다.
- **전환 방식 사용자 결정(2026-11-16, infra 세션 경유): 전체 정지**(api 05 14-3 기본안). infra 근거: 엔진 경로는 어느 안이든 정지 중이고, 무중단안은 옛 web 코드가 정지된 옛 trading 내부 API를 부르는 시험하지 않은 조합이며, 롤백·drift·pre-apply가 단순해진다. 대가는 web의 첫 배포 stop-first 몇 분 중단(토요일 공지로 충분). infra 후속: 03 5-1을 14-3에 맞춤(I-1과 같은 커밋). api는 14-3 단계 번호·문구가 바뀌면 infra에 알린다.
- 2026-11-16 api 배포 4회(13:47~14:23 KST): reconcile 전부 success, 롤백·경고 0, drift 보고 0, Caddy 5xx 0.

### I-6. 합병 뒤 kista-ui 로컬·스펙 스크립트 (2026-11-20, fable-api N1 — 읽기 전용 확인)

- 운영 ui의 `API_BASE_URL`·`TRADING_API_BASE_URL`은 둘 다 `https://api.kista-app.com`(Caddy 경유)이라 전환에 영향이 없다.
- 깨지는 것은 로컬·e2e뿐이다: `scripts/fetch-spec.mjs`가 8080·8081 스펙을 병합하는데(경로 중복이면 실패) 합병 뒤에는 한 프로세스가 전체 스펙을 낸다. `docker-compose.yml:19`·`e2e/global.setup.ts:5`·`playwright.config.ts:8`의 8081 기본값도 같다. worker role에서는 `/api-docs`가 503(`WRONG_ROLE`)이다.
- ui 후속(M 합병이 main에 들어간 뒤): 스펙은 8080 하나만 받고, 로컬 `TRADING_API_BASE_URL`은 8080(`kista.role=all` 한 프로세스)으로.

## J. 바로 주문(수동 실행) 삭제 (2026-11-21, 사용자 요청)

서버가 지울 것을 ui가 먼저 놓는 변경이다(ui 로드맵 4-4: ui 먼저, api는 이 기록을 보고 지운다).

| # | 변경 | api | ui | 상태 |
|---|---|---|---|---|
| J1 | `POST /api/trading-cycles/{id}/execute`(바로 주문) 삭제. 전체 취소 `DELETE` 같은 경로·미리보기는 유지. `ErrorCode` `ALREADY_ORDERED_TODAY`·`DCA_MANUAL_EXECUTION_UNSUPPORTED`는 발행처 없이 보존(decisions.md) | main `cccd6c1d8` | 버튼·호출·문구 제거, `api-types.ts` 재생성은 api 배포 뒤 | ui 제거 완료(kista-ui 01782862), ui 배포 완료(8b0fb645, 2026-11-21). api 배포 완료(`145cd5080`, 2026-11-21). ui `api-types.ts` 재생성 완료(kista-ui `05df817c`) |

## K. RT 갱신 재시도 안전화 (2026-11-25, 사용자 요청)

api는 `TokenService.refresh`의 후계 RT를 결정적으로 유도해, 회전된 RT를 다시 내면 회전 후 1일 안이면 같은 후계를 돌려준다(후계를 이미 쓴 뒤에만 전체 세션 폐기, 회전 후 60초 안 연속 회전은 체인을 따라가 미사용 후계 반환). 200·401·503의 뜻과 Set-Cookie 형식은 바뀌지 않았다. 규칙 → `docs/agents/modules/api/user.md` "Refresh Token 회전(RTR)".

| # | 변경 | api | ui | 상태 |
|---|---|---|---|---|
| K1 | 응답 유실 후 재시도가 안전해졌으니 세션 유지 범위를 넓힐 수 있다: `shared/lib/auth/refresh.ts`의 서버 쪽 timeout·연결 끊김·500·502도 `REFRESH_UNAVAILABLE`(세션 유지)로. 같은 파일 주석의 "60초 grace 뒤 전체 세션 폐기" 서술 갱신 | 완료(이 커밋) | ui `456011ec` 완료(2026-11-28 `bb282a50` 배포에 포함, 운영 화면 확인 396행), api 배포 뒤 ui 배포. refresh 5xx·408·429·timeout·연결 끊김·200 본문 유실은 세션 유지, 그 밖의 4xx·요청 전 TypeError는 로그아웃. `clientFetch`는 refresh 401만 로그아웃하고 그 밖은 503 한 번(재시도 없음), Route Handler timeout 5초. 받아들인 위험: 같은 RT에 api가 계속 5xx면 자동 로그아웃 없이 재로그인 안내가 남는다 | api `3efb88645`·`1e9e55fd6` 배포·라이브 확인 → ui push(옛 api면 넓힌 재시도가 60초 뒤 전체 세션 폐기) → 완료(2026-11-28, 같은 날 배포) |

## L. 지침서 10 T7 — 필드 거절 400 `fieldErrors`·Bean Validation 한국어화 (2026-11-25, 로드맵 N6)

api 완료(2026-11-28 배포 완료, api `9ffa48504`·ui `bb282a50`, 운영 화면 확인 완료(ui 세션 2026-11-28: T7 fieldErrors·S7 A·B·C 폼·K1 통과, 쓰기는 가드로 차단)). 응답 모양이 바뀌므로 **ui와 같은 날 배포**한다(로드맵 9-4, 사용자 지시, 2026-11-28 완료). G절 표의 "api가 먼저 내도 안전"은 이 결정으로 대체한다 — 필드 거절의 `detail`이 요약 문장으로 바뀌어 ui가 `fieldErrors`를 붙이기 전에는 어느 필드가 틀렸는지 화면에서 사라진다.

- **Bean Validation 위반 400**(`title` "Validation Failed"): `detail`은 "입력값을 확인해 주세요."로 고정, 확장 속성 `fieldErrors[{field, detail}]`. `field`는 Spring 경로 표기(`name`, `dca.rules[0].amount`), 클래스 수준 제약은 `field: null`. 예전 `"[field: message, ...]"` 조립 detail은 없어졌다.
- **필드를 지목한 도메인 거절 400**(`FieldRejectedException`, `title` "Invalid Request"): 같은 모양. 예: 등록에서 시작예정일이 오늘 이전이면 `detail` "입력값을 확인해 주세요." + `fieldErrors[{field: "scheduledStartDate", detail: "시작예정일은 오늘 이후여야 합니다."}]`. 검증 POST 3종(`trading-cycle-validations`·`update-validations`·`vr-config-validations`)의 200 `fieldErrors`와 같은 `{field, detail}`·같은 field 이름이다.
- **바뀌지 않는 것**: 필드를 지목하지 않는 거절(일반 IAE/ISE·409 등)은 `detail`에 원문 문장 그대로이고 `fieldErrors` 키가 없다. `code`·`ErrorCode` 상수·상태 코드는 그대로다.
- 요청 DTO의 Bean Validation `message`는 전부 "~니다." 한국어 문장이다(약 125개, 가드: `ExceptionMessageFormatTest`). 필드 이름 영문·Hibernate 기본 메시지는 더 나가지 않는다. DCA `rules` 누락 detail도 "DCA 규칙은 필수입니다."로 바뀌었다(필드 없는 400).
- 관리자 PRIVACY 주문 추가·FIDA 주문의 "매수 주문은 수량이 필요합니다."(`@AssertTrue`)는 `field: "buyQuantityValid"`로 온다(검사 메서드 이름). 폼 필드와 맞지 않으니 하단 한 줄로 보이면 된다.
- 백테스트(GET 쿼리 파라미터)의 VR 주기 거절은 `field: "intervalWeeks"`로 온다(파라미터 이름은 `vrIntervalWeeks`). 이름이 맞지 않는 `fieldErrors`라 ui 규약대로 폼 하단 한 줄로 보이면 된다.
- OpenAPI에는 오류 응답 스키마가 없어(`ErrorCode`만 독립 스키마) `fieldErrors`도 생성 타입에 나오지 않는다. ui는 ProblemDetail 수기 타입에 `fieldErrors?: {field: string | null; detail: string}[]`를 더한다.

**ui가 할 일**: ① 400 `fieldErrors`를 폼 필드에 붙인다(`field`의 `[0]`을 `.0`으로 바꿔 폼 이름과 대조, 맞는 필드가 없거나 `field`가 null이면 폼 버튼 위 한 줄) ② 전역 실패 토스트는 지금처럼 `detail`(요약 문장)을 그대로 띄운다 — 필드 문장을 토스트에 다시 넣지 않는다 ③ `strategy.md` "서버 검증(api T10)"의 "Bean Validation 위반은 400 ProblemDetail(`detail`만)로 와서 필드 없는 거절로 받는다"를 `fieldErrors` 처리로 바꾼다(실제 제출 400도 같은 경로) ④ 서버 문장을 다시 만드는 ui 오류 문구 맵이 있으면 지운다(ui 05). **배포 순서**: ui 커밋 준비를 사용자가 확인한 뒤 api·ui 같은 날.
- **ui 반영 완료**(ui `d592b8dc`, 2026-11-28 `bb282a50` 배포에 포함): ①~③ 반영(`useAppForm`이 마운트된 필드에 붙이고 안 맞거나 null이면 버튼 위 한 줄, 토스트는 요약 detail). ④ `BROKER_ERROR_MESSAGE`는 필드 거절과 무관해 ui 05 태스크 4로 남김 — 두 코드(`BROKER_PERMISSION_DENIED`·`BROKER_RATE_LIMITED`)는 서버가 고정 한국어 detail을 싣는다고 회신함. 실응답·e2e는 운영 화면 확인(396행)으로 확인됨. **push** 완료(2026-11-28 같은 날 배포).

## M. 지침서 10 T8 — 가계부 집계 엔드포인트와 집계 필드 (2026-11-26, 로드맵 N6)

명세는 ui `findings/j` 2-1절·11-3절(A2·A3·A5·A10·A17·A18·A19)이다. 모두 추가만이라 api를 먼저 내도 된다. 기준일은 서버 `Clock`(KST)이라 `today` 파라미터가 없다. 응답은 전부 객체다(T3 `Items` 전이라 최상위 배열을 피했다). 월은 `yyyy-MM`.

**가계부(A2·A3·A5)** — ui가 지울 것: `entities/finance/lib/{aggregate,flowAggregate,bulkRegisterPreview}.ts`의 계산, `period.ts`의 집계 규칙, `widgets/finance-summary/financeSummaryCalc.ts`.

| 엔드포인트 | 대체하는 ui 함수 | 모양 차이 |
|---|---|---|
| `GET /api/finance/asset-snapshots/summary?month=` | `calcMonthlySummary`·`calcCategoryBreakdown`·`calcAssetClassBreakdown`·`listAvailableMonths`·`previousMonthOf` | `{month, availableMonths, current, previous}`. month 생략 = 최근 기록 월. 전월 요약(`previous`)도 함께 준다 |
| `GET …/asset-snapshots/trend?months=&endMonth=` | `calcMonthlyTrend` | mode·selector 없음. 각 점이 `netWorth`·`totalAssets`·`byCategory`(L1 4개)·`byAssetClass`(6개, 0 포함)를 모두 갖는다. months 생략 = 전체 |
| `GET …/asset-snapshots/composition?basis=CATEGORY\|ASSET_CLASS&months=&endMonth=` | `calcCategoryComposition`·`calcAssetClassComposition` | `percent`는 소수 2자리 |
| `GET …/asset-snapshots/check?month=` | `calcMissingCategories`·`calcMissingAccounts`·`calcDateGroups` | `missingAccounts`는 `{accountName, categoryName, assetClass}` 구조체. "계좌 미지정"·자산군 라벨 조립은 ui가 메타로 |
| `GET /api/finance/transactions/summary?type&mode=MONTHLY\|YEARLY&month` | `calcFlowSummary`·`calcPreviousYearTotal`·`calcYearlyAverage`·`calcRemainingAmount`, `FinanceSummary`의 `incomeRatio` | `{total, count, previousTotal, previousYearTotal, yearlyAverage, remaining, incomeRatio}` |
| `GET …/transactions/trend?type&mode&month&range=` | `calcFlowTrend` | range 1~120, 생략 = 전체. `byCategory`는 Record 대신 `[{categoryId, amount}]`(루트 정렬순) |
| `GET …/transactions/budget-progress?type&mode&month` | `calcBudgetProgress`·`buildBudgetProgressTree`·`calcUnbudgetedCategories` | `{nodes, unbudgeted}`. `usageRatio` 소수 4자리 |
| `GET /api/finance/bulk-register/preview?sourceMonth=` | `buildBulkRegisterItems` | `included`는 내려주지 않는다(ui 상태). 자산군·시장 정렬은 enum 선언 순서 |

ui와 값이 다를 수 있는 곳(선행 테스트 1 "집계 대조"에서 보면 된다): ① 한 카테고리에 같은 기간 유효 예산이 둘 이상이면 서버는 `금액×유효개월`을 합산한다(ui는 Map 마지막 하나만 보였다 — 연간 모드에서 앞뒤로 이어진 두 예산이 해당). 개인·그룹 예산이 같은 카테고리에 겹쳐도 합산한다 — 실적이 개인+그룹 합집합 범위라 배정도 같은 범위로 맞춘다(사용자 결정 2026-11-26). ② 부모가 선택 불가인 고아 카테고리는 ui 인덱스처럼 모든 집계에서 뺀다. ③ 삭제된 자산 카테고리의 루트 이름은 서버의 실제 이름(ui는 L1 라벨 상수). ④ 가나다 정렬은 `Collator(Locale.KOREAN)`. ⑤ 비율·퍼센트는 반올림된 값.

테스트 짝: `aggregate.test.ts` → `AssetSnapshotAggregateTest`(isMonthClosed·formatAssetL1CategoryLabel 제외 — T6·메타 범위), `flowAggregate.test.ts`·`period.test.ts`(집계 규칙) → `FinanceFlowAggregateTest`·`FlowPeriodTest`(조회 윈도우 함수 `windowRange`·`displayWindow`·`autoAdjustedMonth`·`trendWindow`·`yearsRange`는 서버에 없음 — ui가 함께 지운다), `bulkRegisterPreview.test.ts`·`assetSort.test.ts`(compareAssetDetail) → `BulkRegisterPreviewTest`. web은 각 `*ControllerTest`.

**그 외 집계 필드(A10·A17·A18·A19)** — ui 05 태스크 7:

| 응답 | 추가 필드 | 대체하는 ui 코드 |
|---|---|---|
| `GET /api/daily-trades` | `byDate[{date, tradeCount, byCurrency[{currency, buyAmount, sellAmount, buyCount, sellCount}]}]` 날짜 오름차순 | `useDailyTradesRangeQuery.ts:32-56` |
| `GET /api/stats/summary` | `totalActiveCycleCount` | `StatsKpiRow.tsx:13` |
| `GET /api/stats/housing-benchmark/series` · `index-series` · `etf-series` | `quintileCagr{firstQuintile…fifthQuintile}` · `cagr` · `cagr` — **비율**(0.05 = 5%), 소수 6자리, 유효점 2개 미만이면 null | `housingBenchmarkChartFormatters.ts:76-110` |
| `GET /api/admin/privacy-trade-bases`(목록) | 행별 `cash`(추정 현금 USD), `cycleBoundary`, `yearlyReset`. 단건 응답(POST·PATCH)은 뒤 둘이 null | `privacyChartSeries.ts`의 `cashOf`·경계·`yearlyResetFlags` |

A19 보류: 누적 실현손익(`carry`)·연초 재설정 추정 손익·현금 비율은 종가가 필요해 서버가 주지 않는다(admin이 시세에 새로 의존해야 함). ui에 남고, ui는 서버의 `yearlyReset`을 그 계산에 쓰면 된다. `cycleBoundary`·`yearlyReset`은 조회 범위 안의 직전 행으로 판정하므로 `range`를 주면 첫 행이 false다 — ui는 range 없이 받으므로 지금은 같다. T4 관리자 묶음에서 페이지형으로 바꿀 때 이 두 값의 판정을 저장 쪽으로 옮겨야 한다.


## N. 지침서 10 T3·T4 묶음 ① — 가계부 목록 규약 전환 (2026-11-29, 로드맵 N5)

봉투가 바뀌므로 **ui와 같은 날 배포**한다. **배포 완료(2026-11-29 KST 01:2x — api `116edd073` web·worker 16:22Z 교체, ui `40cdeeb0` 16:29Z 교체, ERROR 0).** 운영 화면 확인은 ui 세션 몫. 분류표는 지침서 10 8절 "T4 분류표 확정".

공용 타입(`:shared` `com.kista.shared.platform.page`): 전량형 `Items<T>` = `{items}`, 페이지형 `CursorPage<T>` = `{items, nextCursor?, hasMore}`(`nextCursor`는 마지막 페이지에서 키 생략), 요청 `PageQuery` = `?cursor=&size=`(기본 50, 1~200으로 맞춤).

| 엔드포인트 | 형식 | 파라미터 | ui가 할 일 |
|---|---|---|---|
| `GET /api/finance/transactions` | 페이지형 `CursorPage<FinanceTransactionResponse>` | `from`·`to`(선택), `type`(INCOME·EXPENSE·SAVING, ASSET이면 400), `categoryId`(**하위 트리 포함**으로 뜻이 바뀜), `memo`(대소문자 무시 부분 일치), `userId`, `sort=transactionDate\|category\|memo\|amount,asc\|desc`(기본 `transactionDate,desc`, 동순위 id 같은 방향, category는 카테고리 이름, memo·category 값 없는 행은 방향과 무관하게 맨 뒤, 잘못된 값 400), `cursor`, `size` | 유형·기간·카테고리 하위트리·메모 검색·열 정렬·`useClientPagination`을 지우고 서버 파라미터만 넘긴다. "더 보기"/무한 스크롤은 `nextCursor`. 정렬을 바꾸면 커서를 버리고 첫 페이지부터 다시 받는다(커서는 sort를 담은 불투명 문자열 — 다른 sort의 커서는 400). 미분류 건수(`unclassifiedCount`)는 목록에서 셀 수 없게 된다 — 필요하면 집계 요청으로 올린다 |
| `GET /api/finance/asset-snapshots` | **전량형**(월 필수) `Items<AssetSnapshotResponse>` | `month=yyyy-MM`(필수, 없으면 400), `categoryId`(하위 트리 포함), `assetClass`, `market`, `userId`. `from`·`to`는 없어졌다. 순서는 기준일 최신순·id 역순 | 전 기간 전량 수신을 그 달만 받도록 바꾼다. 월·카테고리·자산군·시장 필터는 서버 파라미터로, 9키 열 정렬은 전량형이라 ui가 받은 한 달 안에서 한다(사용자 결정 2026-11-29). `useClientPagination`은 지워도 되고 한 달치 클라이언트 페이지로 남겨도 규약 위반은 아니다 |
| `GET /api/finance/accounts`·`/categories`·`/budgets`·`/monthly-closings`·`/groups`·`/groups/{id}/members`, `GET /api/admin/finance/categories` | 전량형 `Items<…>` | 그대로 | 배열 → `.items` |
| `GET /api/trading-cycles/{id}/history`, `GET /api/accounts/{id}/cycle-history` | 페이지형(T3 이전, **와이어 불변**) | 그대로(커서는 ISO Instant 문자열 그대로 — **묶음 ②에서 불투명 커서로 바뀜, O절**) | 없음. OpenAPI 스키마 이름만 `CycleHistoryPageResponse` → `CursorPageCycleHistoryResponse`로 바뀐다 — `gen:types` 재생성 뒤 타입 이름 참조를 고친다 |

ui 05 태스크 5 가계부 묶음에서 지울 것: `useClientPagination`(가계부 두 목록 사용처), `entities/finance/lib/period.ts`의 `windowRange`(12개월 윈도우 키 `financeKeys.transactions(from, to)` 포함 — 목록은 커서, 요약·추이는 T8 집계), `FinanceRecordList`의 `filterByType`·기간 재필터·하위트리·메모·정렬 코드, `AssetRecordList`의 필터 코드.

ui 반영 결과(2026-11-29, ui 세션 회신): ① 자산 기록 메모 검색은 api에 `memo` 파라미터가 없어 ui가 받은 한 달 안에서 거른다(전량형 안 즉시 필터 — 규약 안). ② 자산 편집·복제 링크는 단건 GET이 없어 `?month=`를 싣는다. ③ 거래 탭 "분류할 수 없는 내역 N건" 안내는 서버 `type` 필터가 삭제 카테고리 거래를 빼므로 없앴다.

keyset 인덱스: 추가하지 않았다(운영 거래 전체 815행, 근거는 지침서 10 8절).

## O. 지침서 10 T4 묶음 ② — 전략 주문·체결·이력 목록 규약 전환 (2026-11-29, 로드맵 N5)

봉투와 커서 형식이 바뀌므로 **ui와 같은 날 배포**한다. **배포 완료(2026-11-29)**: api `72b509fca`는 `d5ecbc736`과 함께 01:59Z push(Server Deploy 46213644145, worker 02:04Z 교체), ui `52e30ef8`도 같은 시각 01:59Z push. 결정 근거는 지침서 10 8절 "②에서 정한 것".

커서: 묶음 ①과 같은 불투명 문자열(정렬값들|id를 Base64url로 감쌈, `:shared` `KeysetCursor`). ui는 `nextCursor`를 그대로 다음 요청의 `cursor`로 넘기기만 한다. 다른 엔드포인트의 커서, 손상된 커서는 400. `size`는 기본 50, 1~200으로 맞춘다. 전체 건수·페이지 수는 응답에 없다.

| 엔드포인트 | 형식 | 파라미터 | 정렬(서버 고정) | ui가 할 일 |
|---|---|---|---|---|
| `GET /api/trading-cycles/{id}/orders` | 페이지형 `CursorPage<StrategyOrderResponse>` (옛 `{orders:[...]}` 제거) | `from`·`to`(선택, **생략하면 전체** — 기본 30일 없어짐, from>to 400), `direction`(BUY·SELL), `orderType`(LOC·MOC·LIMIT·MOO·LIMIT_VWAP), `status`(OrderStatus 7값, **서버 기본값 없음** — 생략 = 전체), `cursor`, `size` | `trade_date DESC, id DESC` | `StrategyOrderHistory`의 방향·유형·상태 클라이언트 필터와 `slice` 페이징을 지우고 서버 파라미터로 넘긴다(상태 기본 FILLED는 ui 상태로 남아 `status=FILLED`를 보낸다). "더 보기"는 `nextCursor`. 필터·기간을 바꾸면 커서를 버린다. "전체" 프리셋은 `from`·`to`를 빼고 보낸다 |
| `GET /api/trading-cycles/{id}/dca-executions` | 페이지형 `CursorPage<DcaExecutionResponse>` (옛 `{content,page,size,totalElements}` 제거) | `from`·`to`·`direction`·`ruleKey`(그대로), `cursor`, `size`(**기본 20 → 50**, 상한 100 → 200). `page`는 없어졌다 | `trade_date DESC, 현재 버전 규칙 순서 ASC(삭제된 규칙은 그날 맨 뒤), id DESC` | `DcaExecutionHistory`의 페이지 안 재정렬(`ponytail: 페이지 단위 정렬` 주석 부분)과 page 번호 UI를 지우고 커서로. `totalElements` 참조 삭제 |
| `GET /api/stats/cycles` | 페이지형 `CursorPage<CyclePerformanceResponse>` (옛 `{items,page,totalElements,totalPages}` 제거) | `type`·`accountId`·`ticker`·`status`(ACTIVE·CLOSED, 그대로), `cursor`, `size`. `page`는 없어졌다 | `created_at DESC, id DESC`(이전과 같음) | `CyclePerformanceList`의 page 번호·`totalPages` 페이지네이션을 커서 "더 보기"로 |
| `GET /api/trading-cycles/{id}/history`, `GET /api/accounts/{id}/cycle-history` | 페이지형(응답 모양 그대로) | 그대로 | `created_at DESC, id DESC`(id tie-breaker 추가) | 코드 변경 없음(`nextCursor`를 그대로 넘긴다). **커서 문자열이 ISO Instant에서 불투명 문자열로 바뀐다** — 배포 순간 이어 받던 페이지 요청 한 번이 400이 될 수 있다(새로고침으로 회복) |
| `GET /api/daily-trades` | 전량형(모양 그대로 `{items, byDate}`) | `from`·`to` 필수, **from>to 또는 92일(양끝 포함) 초과는 400** | 그대로 | 주간 캘린더 3주 요청은 그대로 통과. 코드 변경 없음 |
| `GET /api/accounts`, `GET /api/trading-cycles`(`includeArchived`), `GET /api/accounts/{id}/trading-cycles`, `GET /api/market/holidays`, `GET /api/market/candles` | 전량형 `Items<…>` | 그대로 | 그대로 | 배열 → `.items` |
| `GET /api/accounts/{id}/trading-cycles/previews` | 그대로(전략 id → 미리보기 JSON 객체) | 그대로 | — | 없음 |

OpenAPI 스키마 이름(`gen:types` 재생성 뒤 참조 수정): 없어짐 `StrategyOrdersResponse`·`StrategyOrderItem`·`DcaExecutionPageResponse`·`DcaExecutionItem`·`CyclePerformancePageResponse`·`CyclePerformanceItem`. 새로 생김 `StrategyOrderResponse`·`CursorPageStrategyOrderResponse`·`DcaExecutionResponse`·`CursorPageDcaExecutionResponse`·`CyclePerformanceResponse`·`CursorPageCyclePerformanceResponse`·`Items…`(계좌·전략·휴장일·캔들). 원소 필드 이름은 바뀌지 않았다.

ui가 지울 코드(findings j 1-2절): L5 `StrategyOrderHistory.tsx`의 `filteredOrders`·`slice`·`totalPages`, L6 `DcaExecutionHistory.tsx`의 페이지 안 재정렬, L7 `CyclePerformanceList`의 번호 페이지네이션. 전량형 5개는 `.items` 접근만 바뀐다.

keyset 인덱스: 추가하지 않았다(운영 orders 3,150행 등, 근거는 지침서 10 8절).

ui 반영 결과(2026-11-29, ui 세션 회신, ui 커밋 `52e30ef8` — 2026-11-29 01:59Z push·배포): ① 주문 상태 기본 FILLED는 ui 상태로 남아 `status=FILLED`를 보낸다. "전체" 기간은 `from`·`to` 없이 보낸다. ② 주문 빈 문구: 방향·유형이 전체이고 상태가 체결 또는 전체면 기간 문구, 그 밖이면 "조건에 맞는 주문이 없습니다."(서버 필터라 원본 유무를 모른다). ③ 커스텀 기간을 다 고르기 전에는 주문·DCA 목록을 비운다(`from`·`to` 없는 쿼리 키가 "전체" 기간과 겹친다). ④ 커서 목록 공용 훅 `useCursorInfiniteQuery`로 가계부 거래·사이클 이력·주문·DCA·사이클 성과를 통일했다. 재조회 중 "더 보기"는 재조회 뒤 새 커서로 받는다. ⑤ DCA 화면은 로컬 시드에 DCA 전략이 없어 visual-diff fixture(합성 DCA 전략)로 확인했다. `scripts/shared/seed.mjs`의 계좌별 trading-cycles도 `.items`로 풀었다(정적 수정만). 검증: typecheck·lint·knip, vitest 263파일 1983건, e2e 18건, 로컬 api(role=all) 화면 확인(주문·사이클 성과 "더 보기" cursor 전달, 계좌·대시보드 캔들·휴장일).

## P. 지침서 14 T4 — 벤치마크 환율 출처 Frankfurter 전환 (2026-11-29, 로드맵 N19)

api `d5ecbc736`(T4, 2026-11-29 02:04Z 배포)·`1acacd448`(T5b, 06:46Z 배포). ui `52e30ef8`은 T4와 같은 시각에 나갔고, P절 변경은 ui `41b30749`(07:00Z push)로 반영. **추가 필드 + 리터럴 변경이라 api 먼저 배포해도 ui가 깨지지 않는다**(비테스트 ui 코드에 `currentExchangeRate` 사용처 0).

| 엔드포인트 | 변경 | ui가 할 일 |
|---|---|---|
| `GET /api/stats/housing-benchmark` 응답 `currentExchangeRate`(`HousingBenchmarkCurrentExchangeRate`) | `source` 리터럴 `"TOSS_INVEST"` → `"FRANKFURTER"`. `rateDate`(LocalDate, `YYYY-MM-DD`, ECB 기준일 — 주말·휴일엔 직전 영업일) 추가. `midRate`·`fetchedAt`(응답 시각) 유지. 환율 조회 실패 시 `currentExchangeRate=null`(이전과 같음) | `gen:types` 재생성(`api-types.ts`), 테스트 픽스처 `HousingBenchmarkComparison.test.tsx`·`entities/stats/api/index.test.ts`의 `source:'TOSS_INVEST'` → `'FRANKFURTER'`와 `rateDate` 추가. 화면에 환율을 표시한다면 `rateDate`를 "기준일"로 보여 준다(하루 1회 갱신 참고 환율) |

ui 반영 결과(2026-11-29, ui 세션 회신, ui 커밋 `41b30749` — 2026-11-29 07:00Z push): ① `openapi.json`·`api-types.ts` 갱신(`source` FRANKFURTER, `rateDate` 추가) — 로컬 api가 T4 이전이라 api 빌드 스펙(spec-root.json)에서 바뀐 스키마 하나만 옮겼고 다른 스키마·경로 차이 없음 확인. ② 픽스처 2개 갱신(`useHousingBenchmarkQuery.test.tsx`는 null이라 그대로). ③ 화면 코드의 `currentExchangeRate`·`midRate` 사용처 0건이라 기준일 표시 대상 없음 — 이번 변경의 화면 영향 없음. 운영 /stats/benchmark 확인은 ui 세션이 사용자 승인 뒤 별도 회신.

UI 세션 요청 문안: "kista-api 14 T4로 벤치마크 비교 응답 `currentExchangeRate.source`가 `FRANKFURTER`로 바뀌고 `rateDate`(기준일)가 추가됐다(cross-repo P절). api 배포 뒤 `gen:types` 재생성, 테스트 픽스처 2파일의 source·rateDate 갱신. 화면에 환율을 보여 주는 곳이 있으면 기준일 표시."


## Q. 지침서 10 T4 묶음 ③ — 관리자 목록 규약 전환·T9 가드 (2026-11-29, 로드맵 N5)

봉투·파라미터가 바뀌므로 **ui와 같은 날 배포**한다. api 커밋 `971323582`. **배포 완료(2026-11-29 10:33Z api·ui 같은 시각 push, web·worker `645074c59`·ui `ff6e89c7` healthy).** 사용자 결정(2026-11-29): ① PRIVACY 차트는 별도 시계열 `/series`(전량형, 최근 5년)로 분리 ② ui의 PRIVACY 'ytd'(종목별 최근 연초 재설정 이후)는 `sinceYearlyReset=true` ③ 드롭다운용 전량은 `userId` 필터와 새 전량형 `/admin/users/{userId}/accounts`로 ④ 관리자 표 열 정렬은 서버 고정(ui 열 정렬 제거).

**ui 준비됨(`ff6e89c7`, 2026-11-29)** — 로컬 api `959af16b7`로 `gen:types`·vitest 1989건·e2e 18건·a11y(관리자 0건)·visual-diff 확인. 표의 "ui가 할 일"을 모두 반영했고, 다른 것: 사용자 드롭다운 후보는 `/admin/users` 첫 페이지(`size=200`), 탈퇴 뒤엔 관리자 캐시 전체를 무효화, 오류 로그 일괄 삭제도 캐시 제거 대신 무효화(받은 행을 다 지우면 남은 페이지에 닿지 못해서). 지운 ui 필터 테스트의 서버 짝은 각 `Admin*ControllerTest`에 있다.

커서·`size`는 묶음 ②와 같다(불투명 문자열, 기본 50·1~200, 다른 엔드포인트 커서·손상 커서 400, 전체 건수 없음). 날짜 `from`·`to`는 KST 날짜 양끝 포함이고 `from>to`는 400이다. 감사·오류 로그는 이전에 UTC 자정으로 잘랐다(버그) — 이제 KST 자정이다.

| 엔드포인트 | 형식 | 파라미터 | 정렬(서버 고정) | ui가 할 일 |
|---|---|---|---|---|
| `GET /api/admin/trades` | 페이지형 `CursorPage<AdminTradeResponse>` | `from`·`to`(선택, **생략 = 전체** — 기본 30일 없어짐), `userId`(삭제 안 된 계좌만)·`accountId`·`strategyId`(새 서버 필터), `cursor`, `size` | `trade_date DESC, id DESC`(동순위가 `created_at`에서 id로) | `AdminTradesWorkbench`의 사용자·계좌·전략 클라이언트 필터를 서버 파라미터로, `useTradeSort`·`useClientPagination` 제거, "더 보기". 헤더 건수(`loaded.length`)는 받은 건수로만 쓸 수 있다. 사용자 드롭다운은 `/admin/users`, 계좌 드롭다운은 `/admin/users/{userId}/accounts` |
| `GET /api/admin/users` | 페이지형 `CursorPage<AdminUserResponse>` | `status`(선택 — 승인 대기 목록은 `status=PENDING`, D2), `from`·`to`(가입일), `cursor`, `size` | `created_at DESC, id DESC` | `AdminUsersTable` 정렬·클라이언트 페이지 제거. `transitionCachedAdminUser`·`removeCachedAdminUser`의 "캐시 목록이 전량" 가정이 깨진다 — 승인·거절·삭제 뒤 무효화(refetch)로 바꾼다. "전체 N명"·대기 N명 헤더는 받은 건수가 아니므로 `/admin/dashboard/stats`의 값으로 |
| `GET /api/admin/accounts` | 페이지형 `CursorPage<AdminAccountResponse>` | `from`·`to`(생성일), `userId`, `broker`, `strategyType`(그 유형의 삭제 안 된 전략이 있는 계좌), `cursor`, `size` | `created_at DESC, id DESC` | `accounts/page.tsx`의 owner·broker·strategyType 필터와 slice 페이지를 서버 파라미터로. 소유자 드롭다운은 `/admin/users` |
| `GET /api/admin/users/{userId}/accounts` (신규) | 전량형 `Items<AdminAccountResponse>` | 없음 | `created_at DESC, id DESC` | `useAdminAllAccountsQuery`·`useAdminAccountsByUserQuery`(전 계좌 + `select`)를 이것으로 |
| `GET /api/admin/accounts/{id}/strategies` | 전량형 `Items<AdminStrategyResponse>` | 그대로 | 그대로 | 배열 → `.items` |
| `GET /api/admin/logs/audit` | 페이지형 `CursorPage<AuditLogResponse>` | `from`·`to`, `cursor`, `size`(**고정 100건 상한 없어짐**) | `created_at DESC, id DESC` | `logs/page.tsx`의 slice·"총 N건" 제거, "더 보기" |
| `GET /api/admin/logs/errors` | 페이지형 `CursorPage<ErrorLogResponse>` | `from`·`to`, `cursor`, `size`. **`limit` 없어짐**(500 상한 포함) | `created_at DESC, id DESC`, 처리 안 된 것만(그대로) | `ERROR_LOG_LIMIT`·`limit` 파라미터·"최근 500건" 문구 제거. 일괄 삭제 뒤 캐시 제거는 그대로 써도 된다 |
| `GET /api/admin/privacy-trade-bases` | 페이지형 `CursorPage<AdminPrivacyBaseResponse>` | `range`(`DateRangePreset` 코드 — 메타 `dateRangePresets`: `LAST_7_DAYS`·`LAST_30_DAYS`·`LAST_90_DAYS`·`LAST_180_DAYS`·`YEAR_TO_DATE`·`ALL`), `from`·`to`, `sinceYearlyReset`(true = 종목별 최근 연초 재설정일 이후, 재설정 없는 종목은 전체). 셋 중 둘 이상이면 400. 정수 `range`(일수)는 400. `LAST_N_DAYS`는 오늘 포함 N일(ui `resolveRange`의 "오늘−N"보다 하루 짧다), `YEAR_TO_DATE`는 1월 1일부터. `cursor`, `size` | `release_date DESC, id DESC` | 표의 기간 필터·`sortAdminPrivacyBases`·slice 페이지 제거, 'ytd' → `sinceYearlyReset=true`, '90d'·'180d' → `range=LAST_90_DAYS`·`LAST_180_DAYS`, 'custom' → `from`·`to`. `findOrder`·`editBase`는 받은 페이지 안에서 찾는다 |
| `GET /api/admin/privacy-trade-bases/series` (신규) | 전량형 `Items<AdminPrivacyBaseResponse>`, 최근 5년(캔들 상한과 같음) | 없음 | `release_date DESC, id DESC` | 차트(`PrivacyBaseChart`)와 종목 드롭다운은 이것을 쓴다. `buildPrivacyChartSeries`는 스스로 오름차순 정렬하므로 그대로 |

PRIVACY `cycleBoundary`·`yearlyReset`은 이제 trading-core 조회 SQL(윈도 함수)이 종목 전체 이력으로 판정한다 — 기간·커서와 무관하게 첫 행도 맞다(M절 A19 보류의 "판정을 저장 쪽으로" 해소). 단건 응답(POST·PATCH)은 여전히 null이다. `cash` 계산은 그대로.

새 메타 필드: `dateRangePresets`(`EnumMeta` 목록). OpenAPI 스키마: `CursorPageAdminTradeResponse`·`CursorPageAdminUserResponse`·`CursorPageAdminAccountResponse`·`CursorPageAuditLogResponse`·`CursorPageErrorLogResponse`·`CursorPageAdminPrivacyBaseResponse`·`ItemsAdminAccountResponse`·`ItemsAdminStrategyResponse`·`ItemsAdminPrivacyBaseResponse`가 생긴다. 원소 필드 이름은 바뀌지 않았다.

T9 가드(`ListEnvelopeContractTest`): 공개 API 핸들러가 배열·Collection을 그대로 반환하면 빌드 실패. 제외는 내부 API·`Map`·단일 객체 응답. ui 영향 없음.

keyset 인덱스: 추가하지 않았다(운영 users 2·accounts 10·orders 3,150·audit 38·error 572·privacy 388 — `docs/agents/decisions.md` "목록 keyset 인덱스").

## R. 13 U1 — AT `status` 클레임·상태 변경 시 옛 AT 거절 (2026-12-05, kista-ui S9 묶음 4 요청)

B절 U1 실행. **배포 완료**(2026-12-05 `489b0a988` 묶음, Server Deploy success). PENDING 차단(`role` 클레임 제거·허용 경로 9개, E절·H절)은 이번에도 하지 않았다.

- AT 클레임: `status`(`UserStatus` 이름 — `PENDING`·`ACTIVE`·`REJECTED` 등, 메타 `userStatuses`와 같은 값)를 더했다. `role`은 그대로다. 가산적이라 ui는 배포 뒤 아무 때나 읽기 시작하면 된다.
- 승인·반려·재신청·관리자 시드 승격 때 상태 변경 시각을 기록하고, 그 시각보다 먼저 발급된 AT를 401 `TOKEN_STALE_ROLE`로 거절한다(역할 변경과 같은 장치, Redis 키 불변). 코드 이름 불변, 메시지만 "계정 상태 또는 권한이 변경되었습니다. 다시 로그인해 주세요."로 바뀌었다. ui는 지금처럼 401 → refresh → 재시도면 된다.
- **반려 동작 변경**: 전에는 반려 즉시 userId 블랙리스트(15분)와 RT 전부 삭제라, 반려 직후 15분 동안은 재로그인해도 새 AT까지 `TOKEN_BLACKLISTED`로 막혀 `/rejected`·`/api/auth/me`를 못 썼다(147행 "미확인"의 답: 막혀 있었다). 이제 RT를 지우지 않고 블랙리스트도 걸지 않는다. 반려된 사용자의 옛 AT는 `TOKEN_STALE_ROLE` → refresh가 `status=REJECTED` AT를 내준다 → `GET /api/auth/me`·`POST /api/auth/approval-requests`를 쓸 수 있다(`RootSecurityPolicyTest.rejectedUser_freshAtReachesMeAndReapply`). ui는 반려 때 로그아웃(`token_blacklisted`)이 아니라 `/rejected`로 가게 된다.
- 관리자 스케줄러 `{accepted, reasonCode}`(S9 묶음 3, 위 D6)는 지침서 06(판정표) 뒤로 보류했다(사용자 결정 2026-12-05).
- **ui 반영(2026-12-06, kista-ui 브랜치 `s9-at-status-claim` `97e12616`, 운영 ui `38f68ab2`에 포함 — 2026-12-06 배포 완료)**: proxy가 `status`·`role` 클레임만 읽고 상태 캐시 쿠키·`/me` 호출을 지웠다. `status` 없는 AT는 proxy가 한 번 갱신하고, 갱신 뒤에도 없으면 보호 경로를 닫는다 — **ui는 이 api가 운영에 나간 뒤에 배포한다**(먼저 나가면 로그인 사용자가 보호 화면을 못 연다). 반대로 api만 나가고 ui가 늦으면 옛 ui에서 반려 직후 보호 화면에 머물거나(상태 캐시 1시간) `/login`으로 튕긴다(캐시 없음, proxy `/me`가 `TOKEN_STALE_ROLE`) — 두 배포 사이를 짧게. 남은 서버 공백: 갱신으로 받은 REJECTED AT로 `GET /api/accounts`가 200(PENDING·REJECTED 차단은 E절·H절 몫).

## S. D13 CSV 내보내기·D14 삭제 실행 취소 (2026-12-05, kista-ui S9 묶음 2 — ui 10의 8·9)

**배포 완료**(2026-12-05 `489b0a988` 묶음, Server Deploy success). 모두 추가만이라 api를 먼저 내도 된다. 추가(2026-12-06, ui S9 요청): `GET /api/finance/asset-snapshots/export`가 선택 `memo`를 받는다 — 앞뒤 공백 제거 후 대소문자 무시 부분 일치, 메모 null 행 제외, 빈 값은 필터 없음(ui 목록 메모 검색과 같은 규칙). 목록 GET은 받지 않는다. 거래 목록에 `range`가 더해진 것도 가산적이다.

**D14 복구 대상은 4종이다(사용자 결정 2026-12-05).** "가계부 5종"은 ui의 삭제 화면 5곳(거래·자산 기록·계좌·카테고리·예산)인데, 예산은 하드 삭제다(`FinanceBudgetEntity` — `finance_budgets_no_overlap` EXCLUDE 제약이 삭제 행까지 감안하면 재등록을 막아 일부러 하드 삭제). 예산은 복구가 없으니 **ui는 예산 삭제의 확인 다이얼로그를 남긴다.** 그룹 탈퇴·강퇴, 관리자 시스템 카테고리 삭제도 대상이 아니다.

| 리소스 | 엔드포인트 | 삭제와 같은 검사 | 그 밖의 거절 |
|---|---|---|---|
| 거래 | `POST /api/finance/transactions/{id}/restore` | 접근(본인 또는 내 그룹 공유 — 아니면 403), 마감월 409 `MONTH_CLOSED` | — |
| 자산 기록 | `POST /api/finance/asset-snapshots/{id}/restore` | 같음 | 연결 계좌가 그 뒤 삭제됐으면 400(계좌 삭제가 활성 기록이 있으면 막히는 규칙을 우회하지 않게) |
| 계좌 | `POST /api/finance/accounts/{id}/restore` | 접근 403 | 삭제 뒤 같은 계좌번호가 새로 등록됐으면 409 |
| 카테고리 | `POST /api/finance/categories/{id}/restore` | 시스템 카테고리 403, 접근 403 | 상위 카테고리가 삭제돼 있으면 400, 삭제 뒤 같은 부모·같은 이름이 새로 생겼으면 409 |

- 4종 공통: 그룹 공유 행의 입력자가 탈퇴했으면(탈퇴 cascade로 지워진 행) 남은 멤버가 복구할 수 없다 — 400 "탈퇴한 사용자의 기록은 복구할 수 없습니다."
- **응답은 4종 모두 204(본문 없음).** ui는 목록·집계 쿼리를 무효화해 다시 받는다. 이미 활성인 항목에 다시 보내도 204(멱등). 없는 id는 404.
- 카테고리는 삭제 때 함께 지워진 하위 카테고리까지 되살린다(같은 `deleted_at`). 그 전에 따로 지운 하위는 그대로다.
- 다중 삭제(자산 기록)의 실행 취소는 id마다 restore를 부른다 — 여러 id를 받는 엔드포인트는 만들지 않았다(삭제도 건별 DELETE 병렬이다).
- 시간 제한은 없다(토스트가 사라진 뒤의 복구 화면은 만들지 않기로 했으므로 서버에 창을 두지 않았다).
- **집계 반영**: 가계부 집계(T8 — 요약·추이·구성·점검·예산 대비)는 캐시·이벤트 없이 요청마다 활성 행을 읽는다. 복구는 `deleted_at`을 NULL로 되돌리므로 다음 집계 요청에 바로 반영된다.

**D13 CSV 내보내기** — 파일 다운로드 링크 하나로 쓰면 된다(`Content-Disposition: attachment`). 인코딩은 **UTF-8 + BOM**, 줄바꿈 CRLF, RFC 4180 따옴표. BOM을 넣은 이유: 한국어 Windows Excel은 BOM 없는 UTF-8 CSV를 CP949로 열어 한글이 깨진다(다른 도구는 BOM을 무시하거나 첫 열 이름 앞 공백 문자로 본다 — 가계부 사용자의 주 사용처가 Excel이라 Excel 쪽을 택했다). 메모·이름이 `=` `+` `-` `@`로 시작하면 수식 실행을 막으려 앞에 `'`를 붙인다. 금액은 원 정수 원값이다(금액 숨김은 ui 설정이라 서버와 무관하고, 원장 금액이 원 정수라 반올림 대상이 없다).

| 엔드포인트 | 파라미터(목록과 같음) | 파일 이름 | 열 |
|---|---|---|---|
| `GET /api/finance/transactions/export` | `range`(U6 프리셋)·`from`·`to`(range와 함께면 400), `type`(ASSET이면 400), `categoryId`(하위 트리 포함), `memo`, `userId`, `sort`(목록과 같은 형식·기본값). `cursor`·`size` 없음 — 전 건 | `finance-transactions.csv` | 거래일, 유형(수입·소비·저축), 카테고리, 금액(절대값), 메모, 공유(개인·그룹) |
| `GET /api/finance/asset-snapshots/export` | `month`(필수, yyyy-MM), `categoryId`(하위 트리 포함), `assetClass`, `market`, `userId` | `finance-asset-snapshots-<yyyy-MM>.csv` | 기준일, 카테고리, 계좌, 금융기관, 소유자, 자산군, 시장, 전략, 메모, 금액, 공유(개인·그룹) |

- **거래 목록 `GET /api/finance/transactions`도 `range`를 받게 됐다**(U6 적용 범위에서 빠져 있었다 — `from`·`to` 이름 불변, 공용 `DateRangeQuery`). 목록과 내보내기가 같은 필터 해석 코드를 쓴다.
- 자산 기록 내보내기는 목록처럼 한 달치다. 전 기간 백업이 필요하면 별도 요청으로 올린다.

## T. 13 U8 — 오류 상태 통일(409·502)과 미매핑 예외 2건 (2026-12-12, 로드맵 N23)

E절 13 U8 행과 G절 "ui 회신"(HTTP 400에 기대는 분기 0건)을 전제로 한다. 응답 모양(ProblemDetail `title`·`detail`·`code`)은 그대로이고, 상태 코드만 바뀐다. 새 `ErrorCode`가 하나 생긴다.

| 경우 | 엔드포인트 | 전 | 후 | `code` |
|---|---|---|---|---|
| 이미 일시정지된 전략 일시정지, 이미 활성인 전략 재개, 이미 종료된 전략 종료 | `PATCH .../pause`·`.../resume`, 전략 종료 | 400 | **409** `Conflict` | 없음(detail이 사용자 문구) |
| 주문 상태 경합(읽은 뒤 배치 접수·취소·삭제가 먼저 일어남) | 주문 취소 등 | 400(detail에 orderId) | **409** `Conflict`, 고정 detail "주문 상태가 그사이 바뀌었습니다. 새로고침한 뒤 다시 시도하시기 바랍니다." | 없음 |
| PRIVACY 배수 산출 불가 | 지금 호출부가 모두 잡아서 HTTP로 나가지 않는다(방어용 매핑) | 400 | **422** | 없음 |
| 증권사·시세 호출의 예상 밖 실패(`BrokerCallGuard.wrap` — 종가 없음 등, 증권사 타입 예외가 아닌 것) | 전략 등록(중간부터 시작), 주문 미리보기(전일 종가), 잔고·통계 조회, 투자금 추가의 주식 추가(계좌 증권사 현재가 — VR은 단가를 넣어도 V 증분에 늘 조회, PRIVACY는 단가를 비우면 조회. 응답에 종목 현재가가 빠진 경우는 `wrap` 밖 검사라 400 "현재가를 조회하지 못했습니다." 그대로)(VR 재설정은 투자금 조정 통일 뒤 현재가를 조회하지 않아 해당 없음) | 400 `Invalid State` | **502** `Bad Gateway` | **`BROKER_CALL_FAILED`(새 상수)** |

동시 재개(같은 종료 사이클 전략에 재개 2회)는 전에 둘째가 500이었고 이제 둘 다 200이다(사이클은 한 번만 열린다). ui 변경 없음.

그대로인 것: 증권사 장애 503 `BROKER_UNAVAILABLE`·자격증명 422·한도 429, 검증 POST(`*-validations`)의 200 `fieldErrors`(502 경우도 거기서는 fieldError다), 경합으로 보관된 전략 변경 400("종료된 전략은 변경할 수 없습니다.").

**ui 요청(같은 날 배포)**:
- 재시작 안내가 502·503을 상태 코드로 묶는다면, 502 + `code=BROKER_CALL_FAILED`는 재시작 안내가 아니라 서버 `detail`(증권사 조회 실패 문구)로 보여 준다. `relayUpstreamError`가 503 + `BROKER_UNAVAILABLE`로 relay를 판별하듯 502 + `BROKER_CALL_FAILED`도 relay 대상에 넣는다.
- `gen:types`로 `ErrorCode` enum에 `BROKER_CALL_FAILED`를 받는다.
- 409(전략 상태·주문 경합)는 ui 변경 없이 detail 토스트로 받는다(400 분기 0건).

**배포**: 06 T2 관찰(12-16 아침 2거래일 확인) 뒤, ui 준비 커밋이 이 절에 적히면 같은 날 배포한다. ui 준비: kista-ui `60ae8f25`(12-12 main·배포, 하위 호환). **api 배포 완료(2026-12-16 오후 `deploy/1216-pm` `5f122a6e7`, ui pm `4dc5d53e` 같은 날)**
