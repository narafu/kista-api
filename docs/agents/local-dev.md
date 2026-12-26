# 로컬 개발 환경 상세

자주 쓰는 한 줄 명령은 `commands.md`, 여기는 통합 테스트 DB 생성·dev 토큰·dev 시드·web+worker 2프로세스 부팅 절차.

### 통합 테스트 DB (최초 1회)
```bash
docker exec <postgres 컨테이너> psql -U kista -d kistadb -c "CREATE DATABASE kistadb_it OWNER kista;"
```
- `test`·`integration` 모두 `-Dkista.test-db-name=<DB>`로 DB를 바꾼다. 아직 배포하지 않은 마이그레이션이 있는 브랜치는 공용 DB 대신 따로 만든 DB로 돌린다(공용 DB에 적용되면 그 파일이 없는 다른 브랜치의 테스트가 깨질 수 있다). 두 태스크는 명령과 DB를 나눠 돌린다 — 한 DB를 같이 쓰면 IT가 커밋한 행이 `test`의 건수 단언을 깨뜨릴 수 있다.

### 로컬 dev 토큰 발급 (DevAuthController, local 프로파일 전용)
```bash
# 일반 사용자 토큰
TOKEN=$(curl -s -X POST localhost:8080/api/auth/dev-token | jq -r .accessToken)
curl -i -H "Authorization: Bearer $TOKEN" localhost:8080/api/admin/users  # 403 기대

# ADMIN 토큰 (고정 UUID 00000000-0000-0000-0000-000000000002)
ADMIN_TOKEN=$(curl -s -X POST localhost:8080/api/auth/dev-admin-token | jq -r .accessToken)
curl -i -H "Authorization: Bearer $ADMIN_TOKEN" localhost:8080/api/admin/users  # 200 기대

# E2E 전용 빈 사용자 토큰 (고정 UUID ...0003, dev 시드 미적용 — kista-ui account-cache E2E가 사용)
E2E_TOKEN=$(curl -s -X POST localhost:8080/api/auth/dev-e2e-token | jq -r .accessToken)
```

### 로컬 dev 시드 (kista-ui 화면 검증용)
```bash
scripts/dev-seed/seed.sh   # web(8080)·worker(8081) local 기동 상태에서 실행, 재실행 가능
```
- dev 유저(`...0001`)에만 적용: `[시드] 모의계좌`(MOCK) + ACTIVE INFINITE SOXL·VR TQQQ(API 등록), 가계부, TOSS `[시드] 토스 계좌`(MOCK 시드 계좌의 가짜 암호문 복사 — 등록 API는 실연결 검증이라 SQL)·INFINITE SOXL 전략(PAUSED) 일별 포지션(equity-curve — MOCK은 집계 제외)·종결 주문(관리자 주문 관리), MOCK 계좌 INFINITE MAGX·USD(PAUSED, SQL) 사이클 25건(진행 중 2·종료 23 — 사이클 성과 목록 필터·페이징)
- Toss가 로컬 IP를 허용하지 않으면(로그 `IP address not allowed`) MOCK 전략 API 등록이 422로 실패한다 — SQL 시드(MAGX·USD 사이클 포함)는 그대로 적용된다
- role이 worker·all이면 스케쥴러가 켜져 ACTIVE MOCK 전략이 실제로 돈다(DB 주문만 생성, 실패 시 관리자 텔레그램 알림)
- 로컬 `application-local.yml`의 `telegram.bot-token`은 운영과 다른 테스트 봇 토큰을 쓸 것 — 운영 봇이면 로컬 알림이 운영 관리자 chat에 섞인다
- `firebase.service-account-json`은 `application-local.yml`에 넣지 않는다(비면 FCM만 꺼진다). 푸시를 시험할 때만 환경변수 `FIREBASE_SERVICE_ACCOUNT_JSON`으로 준다
- 비밀값 파일(`application-local.yml`·`.env*`)은 필요한 줄만 grep으로 본다. Claude 세션은 `.claude/hooks/secret-guard.mjs`가 전체 출력을 막고 출력 속 비밀값을 가린다(Node 필요, 테스트 `node --test .claude/hooks/secret-guard.test.mjs`)
- 로컬 `application-local.yml`에 `kista.role: web`을 넣는다. 기본값도 web이다
- 합병 뒤 trading-core의 `application-local.yml`은 읽히지 않는다. 다른 PC는 키(`alpaca.*`·`toss.*`·`meritz.*`·`telegram.*`)를 root 파일로 옮긴다
- 벤치마크(`kista_ref`)는 가짜 행 없이 수집기 트리거(kbland 2종 + ETF 지수 종가 `/api/admin/scheduler/market-index-prices`) — root를 `KISTA_ROLE=all`로 잠시 띄워야 엔드포인트가 열린다
  - 트리거 후 반드시 `KISTA_ROLE` override 없이 재기동하고 `/api/admin/scheduler/*` 404로 꺼졌는지 확인할 것 — 켜둔 채 두면 로컬 cron이 운영과 같이 돈다(락은 DB별이라 못 막고, 로컬이 운영 봇을 쓰면 시작 알림이 운영 관리자 chat에 중복 발송).


### 로컬 web + worker 2프로세스 부팅
한 앱(`app.jar`)을 `KISTA_ROLE`만 달리해 **각자 다른 포트로 동시에** 띄워 role별 라우팅(`RoleRoutingGuard` — web의 엔진 경로는 503 `WRONG_ROLE`, worker는 200)을 검증할 때 사용. web→worker 내부 HTTP는 없다(root는 trading-core 빈을 직접 호출). 매매·스케쥴러만 보면 `KISTA_ROLE=all` 한 프로세스로 충분하다. 비밀값은 `application-local.yml`(.gitignored)이 공급하므로 환경변수는 배선용만 준다:
```bash
./gradlew bootJar                       # build/libs/app.jar (trading-core 포함)
docker compose up -d postgres redis

# 빌드 타깃이 Java 25라 기본 java가 21 이하면 UnsupportedClassVersionError — Java 25 JDK의 java로 실행
J=/path/to/jdk-25/bin/java

# worker (8081) — 매매·스케쥴러·엔진 경로(`@EngineEndpoint`·trading-core 컨트롤러)
KISTA_ROLE=worker SERVER_PORT=8081 SPRING_PROFILES_ACTIVE=local nohup $J -jar build/libs/app.jar > logs/local-worker-stdout.log 2>&1 &

# web (8080)
KISTA_ROLE=web SPRING_PROFILES_ACTIVE=local nohup $J -jar build/libs/app.jar > logs/local-web-stdout.log 2>&1 &
```
- `SPRING_PROFILES_ACTIVE=local` 누락 시 `DevAuthController`(`/api/auth/dev-token`)가 비활성화돼 404 — 두 프로세스 모두 필요
- `application-local.yml`에 비밀값이 없으면 `JWT_SIGNING_KEY`·`AES_ENCRYPTION_KEY`·`KAKAO_CLIENT_ID`·`INTERNAL_API_TOKEN`·`ALPACA_API_KEY`·`ALPACA_API_SECRET`·`TELEGRAM_BOT_TOKEN`·`TELEGRAM_CHAT_ID`를 환경변수로 더한다
- 종료 시 `pkill -f "app.jar"`가 못 죽이는 경우가 있음 — `jps -l`로 PID 확인 후 `kill <pid>`

### 일회성 role override 원복
**`KISTA_ROLE=all` 같은 일회성 override로 띄웠다가 원복했다면 재기동 후 실제 동작으로 확인한다**(예: `/api/admin/scheduler/*`가 404 — 로컬 root 기본은 `application-local.yml`의 `kista.role: web`). 검증 전에는 "원복 완료"라고 보고하지 않는다. IntelliJ MCP `execute_run_configuration` envs 등은 persist되지 않는다고 안내돼도 믿지 않는다. 로컬과 운영이 관리자 봇을 공유하고 스케줄러 락은 DB별이라, 켜 둔 채면 운영과 같은 cron이 돌아 알림이 중복 발송된다.
