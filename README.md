# kista-api

[![CI](https://github.com/narafu/kista-api/actions/workflows/ci.yml/badge.svg)](https://github.com/narafu/kista-api/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-25-orange)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4-brightgreen)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-18-blue)

KISTA(Key Investment Strategy & Trading Automation) — 토스증권·메리츠증권 API 기반 해외주식 자동 분할매매 SaaS의 백엔드.
프론트엔드는 별도 저장소 [`kista-ui`](https://github.com/narafu/kista-ui)(Next.js 16)이며, 같은 OCI 인스턴스에서 함께 호스팅된다.

## 주요 기능

- **매매 전략**: PRIVACY(FIDA 기준 매매표) · INFINITE(무한매수) · VR(밸류 리밸런싱) · DCA(조건부 적립식 — 규칙 1~10개, 조건이 안 맞으면 건너뜀, UPRO/QLD/BITO/EETH)
- **증권사**: 메리츠증권(관리자 설정 기본 비활성) · 토스증권 · MOCK(모의 계좌)
- **매매 배치**: 개장(거래일 실제 개장 시각 1회 예약 — DST 22:30·비DST 23:30 KST) · 마감(거래일 실제 마감 30분 전 1회 예약 — 정규장 04:30·05:30, 조기 마감일 대응, 마감 리포트는 마감 20분 뒤) 스케쥴러가 활성 전략을 일괄 실행, 개장 전(월~금 20:00) 미리보기로 예수금·보유 수량 부족을 미리 알림
- **알림**: 사용자 텔레그램 봇 · FCM 푸시 · SSE 실시간 거래 알림
- **부가 기능**: 계좌·전략 통계, 백테스트, 가계부, 주택/ETF 벤치마크 비교, 공포탐욕지수, 관리자 콘솔

## 기술 스택

Java 25 · Spring Boot 4 · Hexagonal Architecture · Spring Modulith · PostgreSQL 18 · Redis · Flyway · Docker Compose · OCI

## 구조

Gradle 프로젝트 하나, 산출물 `app.jar` 하나, 배포 role 2개(`kista-web`·`kista-worker`). 소스는 루트 패키지 셋으로 나뉜다.

| 루트 패키지 | 담당 |
|---|---|
| `com.kista.api` | 앱 조립(`ApiApplication`)·인증·사용자·관리자·가계부·알림·시장 데이터·벤치마크 |
| `com.kista.tradingcore` | 매매 실행·주문 계산·증권사 연동·계좌·통계·매매 알림 |
| `com.kista.shared` | 공용 어휘(sharedkernel)·외부 wire 계약(contract: FIDA·Pub/Sub)·인프라(platform) |

- `KISTA_ROLE`(web·worker·all)이 한 jar의 역할을 가른다 — worker는 매매 엔진·배치·스케쥴러 수동 트리거, web은 그 외 HTTP. role과 맞지 않는 요청은 `RoleRoutingGuard`가 503 `WRONG_ROLE`로 거절한다.
- `api`는 `tradingcore`에 의존하지만 `tradingcore`는 `api`를 참조하지 않는다(역방향 금지). api는 tradingcore 빈을 직접 호출한다(내부 HTTP 없음). 프로세스 경계 wire 타입(FIDA 요청·`trade.event` payload)만 `com.kista.shared.contract`가 선언한다. 엔진 데이터를 쓰는 root 컨트롤러는 `@EngineEndpoint`로 worker 경로가 된다.
- 각 모듈 내부는 Hexagonal(`adapter → application → domain`) 구조다. 레이어 방향은 `HexagonalArchitectureTest`, 모듈 경계는 `ModulithArchitectureTest`(`ApplicationModules.verify()` — 모델 하나), 루트 패키지 방향(`com.kista.api`/`com.kista.tradingcore`/`com.kista.shared`)은 `RootPackageBoundaryTest`가 빌드 시 강제한다.

구조 그림은 [`docs/architecture-map.md`](docs/architecture-map.md), 모듈·흐름·생명주기 인터랙티브 맵은 `./gradlew :test --tests '*ArchitectureMapTest'` 후 `build/architecture-map/index.html`.

## 로컬 실행

```bash
docker compose up -d postgres redis                          # DB·Redis
./gradlew :bootRun --args='--spring.profiles.active=local'  # root (8080)
./gradlew test                                               # 전체 테스트 (postgres 필요)
```

- 로컬 설정은 `src/main/resources/application-local.yml`(gitignored) — 필수 환경변수·키 목록은 [`CLAUDE.md`](CLAUDE.md) "환경 설정"
- 로컬 기동(`KISTA_ROLE`로 web·worker), dev 토큰 발급, 시드 데이터 → [`docs/agents/commands.md`](docs/agents/commands.md)

## 배포

- 두 앱 role(`kista-web`·`kista-worker`)은 **같은 GHCR 이미지**(arm64, `app.jar` 하나)를 `KISTA_ROLE`(web/worker)로 갈라 쓴다.
- `kista-infra`(private)가 Caddy·PostgreSQL·Redis·백업 cron을 소유하고, 앱별 선언(`state/<app>.yml`)대로 서버에 reconcile한다. API 도메인 라우팅 규칙만은 이 레포 `deploy/server/caddy/kista-api.caddy`가 소유하며 `CaddyRoutingTest`가 컨트롤러 경로와 대조한다.
- 매매 시간대 배포 가드는 없다 — `kista-worker`는 재기동 시 진행 중 매매 배치를 재개한다. web 장애는 매매 배치에 영향을 주지 않는다.
- 배포 구성도는 [`docs/architecture-map.md`](docs/architecture-map.md) "L0-1 배포 구성".

## 문서

| 문서 | 내용 |
|---|---|
| [`docs/architecture-map.md`](docs/architecture-map.md) | 줌 레벨별 구조 그림 |
| `src/test/resources/architecture/flows.yml` | 아키텍처 맵 흐름·생명주기 원본 |
| [`docs/agents/architecture.md`](docs/agents/architecture.md) | 모듈 목록·DB 스키마 소유 (SSOT) |
| [`docs/agents/workflow.md`](docs/agents/workflow.md) | 매매 스케쥴러·주문 흐름 |
| [`docs/agents/scheduler-time-table.md`](docs/agents/scheduler-time-table.md) | 배치 실행 시각 |
| [`docs/agents/constraints.md`](docs/agents/constraints.md) | 설계 제약·Flyway·Git 규칙 |
| [`docs/agents/docker-infra.md`](docs/agents/docker-infra.md) | 배포·운영 런북 |
| [`docs/agents/vendors/toss.md`](docs/agents/vendors/toss.md) · [`vendors/meritz.md`](docs/agents/vendors/meritz.md) | 증권사 API 연동 |
