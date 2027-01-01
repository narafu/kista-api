## Docker / 인프라

### JVM 기본 TimeZone (호출부 명시, 전역 설정 금지)
- Docker 컨테이너 기본 TZ = UTC(호스트 무관, JVM 공통) → `LocalDate.now()`/`LocalTime.now()`를 타임존 없이 호출하면 UTC 날짜 반환 → KST 09시 이전 "오늘" 오판
- 정책: 전역 `TimeZone.setDefault()`를 쓰지 않고 모든 `LocalDate.now()`/`LocalTime.now()` 호출부에 `TimeZones.KST`(`com.kista.shared.platform.time.TimeZones`)를 명시. 신규 호출부 추가 시 반드시 `LocalDate.now(TimeZones.KST)` 형태 사용, `ApiApplication`에 전역 설정 재도입 금지
- `build.gradle.kts` test task에 `systemProperty("user.timezone", "Asia/Seoul")` — CI 환경에서도 테스트 일관성 보장
- 시간 기준 정책(거래일 KST 단일 기준, US 외부 데이터만 어댑터 내부 변환): `constraints.md`의 "시간 기준 정책 (KST 단일 기준)" 섹션 참고

### 서버 배포 방식 (현재 OCI)
- 배포 설정 변경은 커밋으로 끝난 게 아니라 **실제 적용 여부를 반드시 확인**할 것 ("커밋했다"≠"적용됐다" — 설정 키 오타는 조용히 무시된다)
- `.github/workflows/server-deploy.yml` — `main` push 시 GitHub Actions가 배포 계획(`plan`) → 전체 테스트 스위트(ArchUnit 포함) 검증 → 네이티브 arm64 러너(`ubuntu-24.04-arm`, QEMU 미사용 — 레포를 private으로 바꾸면 이 러너가 없어 `build` 잡이 대기)에서 `linux/arm64` GHCR 이미지 빌드·push → **kista-infra `reconcile.yml`에 `workflow_dispatch`로 목표 상태와 커밋 SHA를 보내고 끝난다**(대기 없음 — 서버 적용 결과는 kista-infra `reconcile.yml`이 이 커밋의 commit status `deploy/production`으로 되돌려 쓴다. 확인: `gh api repos/narafu/kista-api/commits/<sha>/status`). 이 레포는 서버 SSH 키를 갖지 않는다(kista-infra 접근은 GitHub App 단기 토큰 — 아래 GitHub Secrets). 서버 적용·헬스 게이트·롤백은 kista-infra `deploy/bin/reconcile.sh`가 하고, 성공 시에만 kista-infra `state/kista-api.yml`이 커밋된다 — 설계 `kista-infra/docs/design.md`. GHCR 패키지가 public이라 서버는 로그인 없이 pull한다
- **선행 조건(workflow_dispatch 전환)**: 이 레포의 배포 요청은 kista-infra `improve/02`(`improve/selected`)가 main에 머지돼 `reconcile.yml` `workflow_dispatch`에 `sha` 입력이 생기고, 배포 GitHub App(`kista-infra-dispatch`)에 Actions write를 추가해 설치 승인까지 끝난 뒤에만 성공한다. 그 전에 이 방식이 main에 들어가면 dispatch가 422(`Unexpected inputs provided: ["sha"]`) 또는 토큰 발급 실패로 멈춘다 — 선행 조건을 갖춘 뒤 해당 run을 Re-run하면 된다. App의 Contents write 회수는 kista-ui·fida까지 `workflow_dispatch`로 옮긴 뒤에 한다
- **변경 경로 게이팅**: `plan` 잡이 kista-infra `state/kista-api.yml`(마지막 서버 적용 성공 상태)을 기준점으로 role별 `git diff --name-only <state의 그 role SHA>..HEAD`를 `.github/scripts/detect-deploy-scope.sh`로 분류해 `verify`/`config`/`web`/`worker` 플래그를 내고, `plan-deploy.sh`가 바뀐 role만 이 커밋 SHA·나머지는 state SHA로 채운 **앱 전체 상태** payload를 만든다. role·config·verify 판정 파일 목록은 `.github/scripts/detect-deploy-scope.sh`가 SSOT이고 `.github/tests/deploy-plan.bats`가 잠근다. state SHA가 히스토리에 없으면 그 role은 이 커밋, 이 커밋이 state SHA의 조상(옛 run Re-run)이면 state 유지 — kista-infra도 같은 신선도 병합을 한 번 더 해 과거로 되돌리지 않는다. **기준이 "마지막 적용 성공"이라 헬스 롤백 등으로 빠진 커밋도 다음 push가 함께 배포한다**. `workflow_dispatch`는 config·전 role을 이 커밋으로 판정. 스크립트는 `printf '<경로>\n' | bash .github/scripts/detect-deploy-scope.sh`로 로컬 검증 가능. **배포 로직의 위치**: 판정(`plan-deploy.sh`·`detect-deploy-scope.sh`·`check-migrations.sh`)은 `.github/scripts/`, 서버 적용 직전 검사(`pre-apply.sh`·`epr-orphans.sh`)는 kista-infra `.github/scripts/`, 서버 작업은 kista-infra `deploy/bin/`. 각 레포의 `.github/tests/*.bats`로 검증하며 이 레포는 `deploy-checks` 잡(shellcheck+bats+마이그레이션 검사)을 통과해야 이미지를 빌드·배포 요청한다. 빌드는 verify와 병렬이고 deploy 잡이 둘 다 기다린다
- **2-role 배포**: 같은 GHCR 이미지(`app.jar` 하나, trading-core 포함)를 컨테이너 2개로 띄운다 — `kista-web`(HTTP, `KISTA_ROLE=web`)·`kista-worker`(`KISTA_ROLE=worker`, 매매 배치·비-매매 스케쥴러·엔진 HTTP). compose는 role별 이미지 변수(`KISTA_WEB_IMAGE`/`KISTA_WORKER_IMAGE`)를 쓰고 kista-infra가 `images.env`로 주입한다. 한 요청 안의 role은 `deploy/server/roles` 순서(kista-worker → kista-web — 엔진 경로·스케쥴러를 맡는 role 먼저)로 교체되며 하나라도 헬스 실패면 그 요청에서 바꾼 role 전부를 직전 release로 롤백한다. kista-web은 bundle `deploy/server/bluegreen`에 등록돼 blue/green으로 교체된다 — 새 컨테이너를 옆에 띄워 게이트 통과 후 옛 컨테이너를 제거한다(실패 시 새 컨테이너만 제거). 설계: kista-infra `docs/design.md` "결정: blue/green". **매매 시간대 배포 가드는 폐지됐다** — kista-worker는 재기동 시 진행 중 매매 배치를 재개한다(workflow.md "재기동 종료·재개"). 그 전제로 kista-worker는 단일 인스턴스·stop-first 교체·`stop_grace_period` ≥ 200s를 유지해야 하며 `.github/tests/compose-invariants.bats`가 잠근다(blue/green·start-first·scale 금지 — 재개가 잔여 락을 넘겨받아 이중 실행). 지금 막히는 시각은 매매 하트비트 창(매일 07:25~07:40 KST, kista-infra `deploy/app-policy`)뿐이고, infra compose(postgres·redis) 변경은 kista-infra가 따로 매매 시각 창으로 막는다. EPR은 `public.event_publication` 하나이고 `SPRING_MODULITH_EVENTS_REPUBLISH_OUTSTANDING_EVENTS_ON_RESTART=true`는 kista-worker에만 둔다(kista-web은 false — 둘 다 true면 이중 claim). 수동 트리거(`/api/admin/scheduler/*`)·엔진 경로는 Caddy가 kista-worker로 라우팅하고 나머지는 kista-web이다. 라우팅은 이 레포 `deploy/server/caddy/kista-api.caddy`가 소유하고(kista-infra Caddyfile은 import만, 설치·reload는 reconcile.sh) `CaddyRoutingTest`가 `@scheduler`·`@trading` regex와 컨트롤러 경로·`RoleRoutingGuard`를 양방향 대조한다 — 엔진 공개 경로를 추가하면 regex 갱신을 요구한다. role과 맞지 않는 요청은 `RoleRoutingGuard`가 503 `WRONG_ROLE`로 거절한다. reconcile은 role 교체가 모두 통과한 뒤 라우팅 스니펫을 설치·reload하므로, 경로를 web→worker로 옮기는 배포는 새 web 기동부터 reload까지(실측 약 10초, 2026-11-29) 그 경로가 503 `WRONG_ROLE`이 된다 — 순서는 바꾸지 않고 그런 배포는 매매 시간 밖에 낸다. deploy 잡은 `production` GitHub 환경을 참조한다 — protection rule 없음(필수 리뷰어를 걸면 미승인 run이 `waiting`으로 concurrency 그룹을 점유해 이후 배포가 멈춘다. 다시 걸 경우 미승인 run은 반드시 취소할 것).
- **503 `ENGINE_RESTARTING`은 Caddy만 낸다**: kista-worker 교체 중 Caddy가 엔진으로 분류한 경로(`vars engine`, `(upstream-stop-first)` 5초 대역)에서 `deploy/server/caddy/kista-api.caddy`의 `handle_errors`가 만든다. 앱이 web→worker 내부 API 연결 실패를 같은 503으로 매핑하던 동작(`01f48022c`)은 내부 API 클라이언트 제거(`16e97eccb`, 2026-11-29 배포)와 함께 없어졌다. 그래서 지금은 비엔진 경로가 worker 교체 때문에 503을 받지 않는다. 엔진 경로 probe 판정은 이 대역만 본다.
- **role별 `mem_limit` 근거**: JVM은 한 번 잡은 힙을 OS에 돌려주지 않는다. 그래서 관측 사용량이 낮아도 `mem_limit`을 낮추지 않는다. kista-web 2048m은 `-Xmx1280m` + 메타스페이스 384m + 코드캐시 96m + 네이티브 여유 기준이고, kista-worker 3072m은 `-Xmx2048m` + 메타스페이스 384m + 코드캐시 80m 기준이다(백테스트 캔들 적재 피크 대비). 값의 원본은 `deploy/server/docker-compose.yml`이다.
- **Flyway 마이그레이션 backward-compat 필수(root 마이그레이션 한정 — trading-core `migration-trading`은 독립)**: kista-web·kista-worker는 같은 요청에서 함께 교체되지만 그 사이(그리고 롤백 시)에 한쪽만 새 이미지인 구간이 있다. 컬럼 추가는 nullable/DEFAULT, 드롭·리네임은 두 배포로 나눠 코드가 참조를 먼저 끊는다(expand/contract). 이 조건을 못 지키는 마이그레이션은 두 role을 같은 커밋에서 함께 배포한다. **롤백 주의**: DB에 더 새로운 마이그레이션이 있어도 옛 이미지는 뜬다. 뜨지 못하는 것은 옛 이미지가 쓰는 열·테이블을 지웠거나 타입을 바꿨을 때다(`ddl-auto: validate`). 되돌리는 절차와 그 뒤 재배포 → `deploy/server/README.md` "롤백 Runbook".
- **이벤트·리스너 패키지 이동 커밋 배포 전 필수 체크**: `event_publication` 고아 row 정리 — 절차·SQL은 아래 "배포 직전 EPR 정리 런북" (규칙 배경은 `flyway.md`)
- 배포 파일: `deploy/server/docker-compose.yml`(kista-web + kista-worker 2-role — caddy·redis는 kista-infra 레포가 전담), `deploy/server/README.md`(서버 디렉토리 구조·롤백 runbook — 서버 초기 설정은 kista-infra)
- `kista-infra`(private, `/opt/kista-infra/`) 레포가 caddy(양 도메인 리버스 프록시)·postgres·redis·백업 cron을 전담한다. `shared_net`(caddy↔kista-web/kista-worker/kista-ui)·`data_net`(postgres·redis↔kista-web·kista-worker, kista-ui 미가입) 두 개의 external Docker 네트워크로 앱↔인프라 경계를 분리한다. kista-api-server(A)가 caddy·postgres·redis·kista-web·kista-worker·kista-ui를 올인원으로 호스팅하고 DB는 자체호스팅 postgres(`postgres:5432/kistadb`)다. fida-server만 별도 인스턴스.
- OCI 인스턴스 사양·볼륨·OCPU 조정은 kista-infra 소관이다 — `kista-infra/README.md` 참고. 인스턴스 아키텍처(arm64)와 `server-deploy.yml`의 `platforms`(`linux/arm64`)는 항상 일치해야 한다
- **호스트 교체·재구축**: 절차는 kista-infra 소관이다 — `kista-infra/README.md` "서버 재구축"·"대기 호스트 승격". 앱 쪽 전제만 남긴다: 운영 Reserved IP를 새 호스트로 옮기면 도메인·DNS·카카오 OAuth redirect·`CORS_ALLOWED_ORIGINS`가 전부 그대로다. 옛 호스트는 새 호스트 외부 검증 통과 전까지 종료하지 않는다(문제 시 IP를 되돌려 롤백)
- Caddy가 80/443만 외부에 공개하고 HTTPS를 종료해 `kista-api:8080`으로 reverse proxy — 서버 방화벽에서 `8080`은 절대 공개하지 않는다
- GitHub Secrets/Variables: GitHub App `kista-infra-dispatch`(kista-infra에만 설치, Actions read/write·Contents read — 이 레포 워크플로는 state 조회용 `contents: read`, 배포 요청용 `actions: write` 토큰만 받는다. Contents 쓰기는 infra main push(= 무승인 배포)까지 열어 주어 쓰지 않는다. 이 커밋의 status 쓰기는 kista-infra `reconcile.yml`이 별도 status App으로 한다) — Actions 변수 `INFRA_APP_CLIENT_ID` + secret `INFRA_APP_PRIVATE_KEY`, 워크플로가 실행마다 `actions/create-github-app-token`으로 1시간짜리 설치 토큰 발급(장기 PAT 없음) — 서버 SSH secret은 kista-infra에만 있다. 이 레포의 Actions는 `.env`를 렌더링하지 않는다. `/opt/kista-api/.env`는 `kista-infra` 레포의 배포 워크플로가 `secrets/kista-api.env`(sops + age)를 복호화해 매 배포마다 렌더링·덮어쓰고, 내용이 바뀌면 `reconcile.sh kista-api current`로 재적용한다
- `.env` 필수 키 목록 원본은 레포 루트 `.env.example` — `API_DOMAIN`은 kista-api 쪽 env에 없다 — Caddy 컨테이너가 kista-infra의 `infra.env`에서 받아 `kista-api.caddy` 사이트 주소로 쓴다
- **Redis는 자체 호스팅**(kista-infra 레포의 `docker-compose.yml`의 `redis` 서비스, AOF 영속성) — 단일 인스턴스라 "모든 운영 인스턴스가 같은 Redis를 봐야 함" 제약이 자동 충족된다. `REDIS_URL`은 `docker-compose.yml`에 `redis://redis:6379`로 하드코딩되어 있어 `.env` 설정 불필요

### .env 파일 멀티라인 값 금지
- JSON 환경변수(예: `FIREBASE_SERVICE_ACCOUNT_JSON`)는 반드시 한 줄로 직렬화 — `.env` 파서는 줄바꿈을 값 끝으로 인식, 첫 줄 이후 무시됨
- 변환: `python3 -c "import json; content=open('.env.production').read(); start=content.index('KEY=')+4; print(json.dumps(json.loads(content[start:].strip()), separators=(',',':')))"`

### 텔레그램 로컬 테스트
- `api.telegram.org:443` TCP가 ISP 레벨에서 차단될 수 있음 — 로컬 `curl .../sendMessage` 테스트 시 VPN 필요
- 로컬 승인: `curl -s -X POST http://localhost:8080/api/auth/dev-approve/<UUID>` (`DevAuthController`, `@Profile("local")` 전용)

### Telegram Webhook 없음
- 앱은 텔레그램 Update를 받지 않는다(웹훅·봇 명령·승인 버튼 없음, `decisions.md`). 관리자 봇에 웹훅이 남아 있으면 `curl -X POST "https://api.telegram.org/bot{TOKEN}/deleteWebhook"`로 지운다. 확인: `getWebhookInfo`의 `url`이 빈 문자열

### Docker 빌드 OOM
- `gradle.properties`는 Dockerfile에 복사되지 않음 — JVM이 컨테이너 메모리 ~25%를 힙으로 자동 할당해 BuildKit OOM 유발
- 증상: `docker compose up` 빌드 중 `failed to receive status: ... error reading from server: EOF`
- 해결: `Dockerfile` builder 스테이지에 `ENV JAVA_TOOL_OPTIONS="-Xmx768m"` 

### 로컬 Docker Compose / .env 주의
- 컨테이너 필수 env: `AES_ENCRYPTION_KEY`(복호화), `JWT_SIGNING_KEY`(JWT 검증) — **빈 문자열로 주입 시 기동 불가**. AES 키는 32바이트가 아니거나 저장된 계좌 암호문을 하나도 풀지 못해도 기동 불가(`AesCryptoService`·`AesKeyStartupCheck`), `.env`에 반드시 실제 값 설정
- 로컬 `docker-compose.yml`의 postgres는 `env_file: .env`를 그대로 읽는다 — `.env`의 DB 자격증명(`DB_USERNAME=kista` / `DB_PASSWORD=kista`)이 앱 접속 계정과 일치해야 한다. 불일치 시 `FATAL: password authentication failed for user "postgres"`

### 로컬 포트 할당
- Grafana: `3030:3000` (호스트 3030 → 컨테이너 내부 3000) — `3030:3030`은 동작 안 함, kista-ui와 3000 충돌 방지

### Dockerfile `lombok.config` 누락
- 증상: `Parameter 0 of constructor in <Service> required a bean of type 'java.lang.String' that could not be found`
- 원인: `lombok.config`가 `src/`·`gradle/` 외부에 있어 Docker 빌드 시 Lombok이 `@Value` 전파 불가
- 현재 Dockerfile: `COPY gradlew settings.gradle.kts build.gradle.kts lombok.config ./` 
- 새 루트 설정 파일 추가 시 동일하게 COPY 라인에 포함할 것

### docker-compose 서비스
- 로컬 `docker-compose.yml`: `postgres:18.6`(운영 kista-postgres와 동일 — 운영은 kista-infra 소유)(kistadb/kista/kista, 포트 5432)·`redis:7-alpine`·`prometheus`·`grafana` — 앱 서비스는 없다(IntelliJ/bootRun으로 실행)

### PostgreSQL 메이저 버전 업그레이드 (볼륨 재생성 필요)
- PG 메이저 버전 간 데이터 포맷 불호환 — 이미지만 바꾸면 기동 실패
- 18+ 이미지는 `PGDATA=/var/lib/postgresql/18/docker` — 볼륨 마운트 대상을 `/var/lib/postgresql/data`에서 `/var/lib/postgresql`로 함께 바꿔야 한다(옛 경로 마운트가 있으면 기동 거부). 운영 절차는 kista-infra `docs/runbooks/postgres-major-upgrade.md`
- 절차: ① `pg_dump --data-only --disable-triggers -f /tmp/backup.sql` → `docker cp` 로 호스트 보관 ② `docker compose stop postgres && docker compose rm -f postgres` ③ `docker volume rm kista-api_postgres_data` ④ `docker-compose.yml` 이미지 버전 변경 ⑤ `docker compose up -d postgres` ⑥ `CREATE DATABASE kistadb_test OWNER kista;`·`CREATE DATABASE kistadb_it OWNER kista;` 실행(테스트·통합 테스트 DB — 새 볼륨엔 없다) ⑦ 앱 기동(bootRun, Flyway 실행) ⑧ 앱 healthy 확인 후 `psql -f backup.sql` 복원
- 복원 시 이력 테이블(`flyway_schema_history_api`/`flyway_schema_history_trading`) duplicate key 오류는 정상 (Flyway가 이미 채움) — 무시
- `kistadb`는 `.env`의 `POSTGRES_DB=kistadb`로 자동 생성된다 — `POSTGRES_DB`가 비어 있을 때만(기본 DB는 POSTGRES_USER값 "kista") 새 볼륨 후 `CREATE DATABASE kistadb OWNER kista;` 수동 실행
- 백업할 로컬 데이터가 없으면 ①⑧을 건너뛰고 `scripts/dev-seed/seed.sh`로 재시드해도 된다

## 배포/인프라/외부 연동 런북

### 서버(OCI) 운영 모니터링
```bash
# 운영 로그 실시간 조회 (SSH 접속 후, 아무 디렉토리) — 서버 루트엔 compose 파일이 없다(reconcile이 releases/<id>/ 사용)
docker logs -f $(docker ps -qlf label=com.docker.compose.service=kista-web)   # kista-web 운영 로그 — blue/green이라 이름 미고정, 교체 중엔 최신(새) 컨테이너. kista-worker는 docker logs -f kista-worker
docker logs -f kista-ui                                         # kista-ui 운영 로그

# 헬스 체크 / 배포 상태
curl https://api.kista-app.com/actuator/health
gh run list --repo narafu/kista-api                              # 최근 배포 워크플로 상태
gh workflow run "Server Deploy" --repo narafu/kista-api          # 수동 재배포 트리거(push 미인식 시 우회 경로)
```

### 외부 모니터링/알림
컨테이너 자체 healthcheck(`docker-compose.yml`의 `healthcheck:`, `/actuator/health/readiness`)는 배포 헬스 게이트만 쓴다. unhealthy여도 재시작하지 않는다(`restart: unless-stopped`, autoheal 금지). unhealthy 컨테이너는 kista-infra `drift-check.sh`(cron 15분)가 텔레그램으로 1회 알린다 — readiness에 DB·Redis가 있어 연결 장애가 90초(30s×3) 넘게 이어져 drift 회차에 걸리면 알림이 간다(스냅샷 검사라 짧은 장애는 놓칠 수 있다). 아래 3개는 사람이 실제로 장애를 인지하기 위한 외부 계층.

- **가동 여부**: UptimeRobot(무료) → `https://api.kista-app.com/actuator/health` 5분 간격 외부 체크, 알림 채널(이메일/텔레그램) 연결
- **스케줄러 미실행 감지(dead-man's switch)**: healthchecks.io(무료) — `HeartbeatPort`/`HeartbeatAdapter`가 `TradingOpenScheduler`(거래일 실제 개장 시각 1회 예약)·`TradingCloseScheduler`(거래일 실제 마감 30분 전) 정상 완료 시에만 ping(healthchecks.io 체크 cron은 개장 22:30·마감 04:30, 배치가 없는 휴장일 등은 22:35·04:35 하트비트 슬롯이 대신 핑 — `scheduler-time-table.md`)(배치가 예외로 실패하면 미발송 — `SchedulerJobRunner.run`의 완료 여부). `HEARTBEAT_OPEN_URL`/`HEARTBEAT_CLOSE_URL` 미설정 시 핑 생략(배포 안전) — healthchecks.io 콘솔에서 각 체크 예상 주기 등록 필요
- **메트릭 가시성**: Grafana Cloud OTLP push — 호스팅 위치 무관하게 `micrometer-registry-otlp`가 앱에서 직접 `management.otlp.metrics.export.url`로 60초 간격 push (`GRAFANA_CLOUD_OTLP_*` 환경변수, kista-infra의 `secrets/kista-api.env`로 관리 — 값 목록은 저장소 루트 `.env.example` 참고)
  - 운영 HTTP로 여는 actuator는 health뿐(`application-prod.yml` exposure, OpenAPI·Swagger UI도 운영에서 끔). Caddy 스니펫도 health 밖의 `/actuator`와 문서 경로를 404로 막는다 — 지표는 push라 `/actuator/prometheus`를 외부에서 긁지 않는다
  - 대시보드 JSON: `deploy/grafana/kista-api-dashboard.json` — Grafana Cloud 계정 유실 시 재구성용, Dashboards → New → Import로 재적용
  - **Import 시 주의**: 대시보드 JSON Model 편집창(Settings → JSON Model)은 계정이 이미 v2 스키마(`elements`/`layout`)로 마이그레이션된 경우 구버전 `panels`/`gridPos` JSON을 거부함(`Missing property "elements"` 등) — 기존 대시보드를 고치려 하지 말고 **Import로 새로 생성** 후 기존 것 삭제
  - Grafana Cloud 메트릭 이름은 Micrometer 관례와 다를 수 있음 — 예: 업타임은 `process_uptime_seconds`가 아니라 **`process_uptime_milliseconds`**(단위도 ms). 확인 방법: Explore에서 `{application="kista-api"}`로 전체 시리즈 조회 후 이름 확인

### 서버(OCI) 환경변수 설정
환경변수는 전부 kista-infra 레포의 sops + age 암호화 시크릿으로 관리한다(절차·필요 도구는 `kista-infra/secrets/README.md`).
```bash
cd ../kista-infra
sops edit secrets/kista-api.env      # $EDITOR로 열기 → 저장 시 바뀐 값만 재암호화 → commit/push하면 다음 배포에 반영
```
- 필수/선택 키 전체 목록은 이 저장소 루트 `.env.example` 참고(JWT_SIGNING_KEY·AES_ENCRYPTION_KEY·ADMIN_KAKAO_IDS·INTERNAL_API_TOKEN·카카오 OAuth·텔레그램 봇·DB_URL/USERNAME/PASSWORD·CORS_ALLOWED_ORIGINS·HEARTBEAT_*_URL·GRAFANA_CLOUD_OTLP_* 등). 
- 프로세스 경계 Redis 경로는 `trade.event` Pub/Sub만 남는다(체결 푸시·사용자 이벤트·알림 프로필은 한 컨텍스트라 이벤트·직접 호출). 내부 HTTP·`INTERNAL_API_BASE_URL`은 없다(단계 X 제거, `INTERNAL_API_TOKEN`은 FIDA 경로용). **배포는 kista-web·kista-worker를 같은 이미지로 함께 한다** — 단계 X가 worker 내부 엔드포인트를 지워서 옛 web 단독 롤백·SHA 어긋남은 관리자 화면·캔들·투자 지점을 실패시킨다
- `SPRING_PROFILES_ACTIVE=prod`는 `deploy/server/docker-compose.yml`의 `environment:`에 고정
- 편집한 시크릿은 push해야 서버에 반영된다 — kista-infra 배포 워크플로가 `/opt/kista-api/.env`를 렌더링·덮어쓰고 내용이 바뀌면 `reconcile.sh kista-api current`로 재적용한다(위 GitHub Secrets 항목)

### 운영 → 로컬 마이그레이션
SSH로 서버 컨테이너에서 직접 `pg_dump -t`로 테이블을 골라 떠서 로컬로 복원한다. 스키마 재편 이후 테이블은 소유 스키마로 한정해 지정한다(role 기본 search_path에 의존하지 않음).
```bash
# 1. 서버에서 필요한 테이블만 pg_dump (custom format)
ssh kista-server \
  "docker exec kista-postgres pg_dump -U kista -d kistadb -Fc \
     -t trading_ref.privacy_trade_bases -t trading_ref.privacy_trade_base_orders -t kista_ref.fear_greed_snapshots \
     -f /tmp/seed.dump && docker cp kista-postgres:/tmp/seed.dump /tmp/seed.dump"

# 2. 로컬로 다운로드 후 로컬 컨테이너로 복원
scp kista-server:/tmp/seed.dump /tmp/seed.dump
docker cp /tmp/seed.dump kista-api-postgres-1:/tmp/seed.dump
docker exec kista-api-postgres-1 pg_restore -U kista -d kistadb --data-only --disable-triggers /tmp/seed.dump
# 로컬에 기존 데이터가 있으면 먼저 TRUNCATE (FK 순서 주의: orders → bases)
# docker exec kista-api-postgres-1 psql -U kista -d kistadb -c "TRUNCATE trading_ref.privacy_trade_base_orders, trading_ref.privacy_trade_bases, kista_ref.fear_greed_snapshots;"
```

### 배포 직전 EPR 정리 런북
**자동 검사**: kista-infra `Reconcile App`이 서버 적용 직전 kista-infra `.github/scripts/pre-apply.sh`를 실행한다(재발행 role이나 이벤트 저장 스키마를 바꾸면 그 스크립트도 함께 고친다) — 이미지가 바뀌는 role이 kista-worker면 `public.event_publication`의 미완료 row를 조회해, 이벤트 클래스·리스너 클래스·리스너 메서드가 **그 role의 배포 대상 커밋** 소스에 있는지 확인하고(`epr-orphans.sh`) 없거나 `@DurableEventListener`가 없는 리스너(알림 — 재발행이 찾지 못해 계속 실패한다)면 적용을 막는다(조회 실패도 차단). 막히면 아래 절차로 정리한 뒤 앱 커밋의 deploy 잡을 Re-run(또는 kista-infra `Reconcile App` 재실행). 긴급 우회는 kista-infra Actions에서 `Reconcile App`을 직접 실행해 `force=true`와 `config`·`roles`에 목표 SHA를 넣는다(비우면 state 유지라 "변경 없음"으로 끝난다). 이 레포 Server Deploy에는 force 입력이 없다 — App 토큰의 force는 infra가 거부한다. 소스 존재만 보므로 이벤트 필드 구조 변경(역직렬화 불일치)은 잡지 못한다.

**알림 EPR 제외(`fix/notify-delivery`) 첫 배포**: 배포 직전 아래 결과에 알림 리스너 행이 없어야 한다(있으면 확인 뒤 삭제 — 재시도 포기). 교체 중 옛 이미지가 행을 남길 수 있어 kista-web·kista-worker가 모두 바뀐 뒤 한 번 더 조회한다. 이미지를 되돌리면 옛 방식(모든 리스너가 행을 남김)으로 돌아간다.
```sql
SELECT event_type, listener_id, status, publication_date FROM public.event_publication WHERE completion_date IS NULL;
```

이벤트 클래스 또는 리스너(`@TransactionalEventListener`/`@EventListener` 메서드 소유 클래스)를 다른 패키지로 옮기거나 개명한 커밋은, 재발행 role(kista-worker, `public.event_publication`)의 이미지 교체 **직전**에 옛 이름으로 남은 미완료 row를 확인·삭제한다. 삭제된 미완료 알림은 유실되므로 필요하면 배포 공지에 명시한다. `completion_date`를 채워 "완료"로 위장하는 방식은 리스너 실행 없이 완료 처리되므로 금지.

```sql
-- 배포 직전 서버 DB에서 실행 (옛 FQCN을 실제 이관 대상으로 치환. 테이블은 `public.event_publication`)
SELECT count(*) FROM public.event_publication WHERE completion_date IS NULL AND event_type LIKE '<옛 패키지>.%';
-- 0건이 아니면 배포 전 삭제(재시도 포기 — 해당 미완료 알림은 유실됨을 배포 공지에 명시)
DELETE FROM public.event_publication WHERE completion_date IS NULL AND event_type LIKE '<옛 패키지>.%';
```

**리스너만 이동·개명한 경우(이벤트 FQCN·메서드 시그니처 불변, 리스너 멱등)**: 삭제 대신 `listener_id`를 새 id로 UPDATE해 재시도를 유지한다. listener_id 형식은 `FQCN.메서드(이벤트FQCN)`(Spring `ApplicationListenerMethodAdapter` 기본 id, kista-infra `.github/scripts/epr-orphans.sh` 헤더 참고)이고 Modulith 재발행은 이 id로 리스너를 찾는다. 이벤트 클래스를 옮겼거나 리스너가 멱등이 아니면 위처럼 삭제(유실 감수)한다. `public.event_publication` 행은 발행 프로세스(kista-web)가 로드한 리스너 id로 기록되고 kista-worker가 재발행하므로 두 role이 모두 새 이미지로 교체된 뒤 한 번 더 조회·정리한다. 각 이미지 교체 **직전**(매매 시간대 밖) 서버(`ssh kista-server` → `docker exec kista-postgres psql -U kista -d kistadb`)에서 읽기 전용 SELECT로 확인한 뒤 실행하고, 교체 직후 재조회로 blue/green 겹침 동안 옛 id로 쓰인 row가 없는지 확인한다. 옛 id 패턴은 새 코드에 다시 생기지 않으므로 새 이미지 기동 후 재실행해도 무해하다.
```sql
UPDATE public.event_publication SET listener_id = '<새 listener_id>'
 WHERE listener_id = '<옛 listener_id>' AND completion_date IS NULL;
```

### SUBMITTING 잔류 주문 정정 런북
접수 결과 불명 주문은 `orders.status='SUBMITTING'`으로 남아 어떤 재실행도 재접수하지 않는다(관리자 알림 `[접수 결과 불명]`·`[DB 불일치]`·`[접수 결과 불명 — 리포트 제외]`). Toss는 다음 접수 경로가 선점 후 2~9분 창에서 같은 멱등키로 재요청해 자동 대사하지만, Meritz·창 밖은 사람이 정정한다. 잔류 동안 그 사이클의 전략·계좌 삭제와 탈퇴 cascade는 재시도 가능한 취소 실패로 막힌다.
```sql
-- 1. 잔류 확인 (docker exec kista-postgres psql -U kista -d kistadb)
SELECT id, account_id, trade_date, ticker, direction, order_type, quantity, price, updated_at
FROM trading.orders WHERE status = 'SUBMITTING' ORDER BY updated_at;
-- 2. 증권사 앱·당일 주문 조회로 (종목·방향·수량·가격·시각) 주문 존재 여부 확인 후 둘 중 하나
UPDATE trading.orders SET status = 'PLACED', external_order_id = '<증권사 주문번호>' WHERE id = '<id>' AND status = 'SUBMITTING'; -- 접수됨
UPDATE trading.orders SET status = 'FAILED' WHERE id = '<id>' AND status = 'SUBMITTING';                                          -- 미접수(같은 날 재실행이 leg를 다시 만든다)
```
- 지난 거래일 주문이 SUBMITTING으로 남아 있는 동안 그 전략은 계획에서 빠지고 투자금 변경·보관이 막힌다(미리포트로 본다. 그날 사이클이 끝났어도 같다).
- 진행 중 사이클이고 그날 리포트 마커(`trading_batch_report`)가 없으면(접수를 끝내지 못한 날) 매시 :10~:55 사이에 PLACED로 정정만 한다(직전과 직후에 마커가 없는지 확인한다. 그사이 생겼으면 아래 "마커가 있으면"을 따른다) — 다음 매시 :05 자동 재리포트가 체결을 반영한 뒤 풀린다. 보정하면 이중 반영이다. FAILED로 정정하면 그날 다른 접수 주문이 없을 때 바로 풀린다.
- 마커가 있으면(접수가 끝난 날 — 결과 불명 주문만 빼고 리포트됨) 정정하는 순간 제외가 풀린다. 실제 체결됐다면 아래 "미리포트 거래일 수동 해제 런북"의 0·1단계(시간대, 일시중지)를 먼저 하고 정정 → 수동 체결 보정(주문번호 없이) → 확인 → 재개 순서로 한다. 미접수(FAILED)로 정정한 날은 보정할 것이 없다.
- 그 주문의 사이클이 끝났으면(그날이든 뒤든, 청산·롤오버) 정정해도 자동 재리포트가 없고 정정하는 순간 제외가 풀린다. 수동 보정은 현재 사이클에만 들어간다. 실제 체결됐다면 일시중지 뒤 정정하고, 현재 사이클 최신 포지션을 증권사 보유 수량·예수금과 비교해 차이를 수동 체결 보정으로 맞춘다(체결일은 현재 사이클 시작일 이후만 받는다). 열린 사이클이 없으면(청산 뒤 정지) 보정이 거절되므로, 재개해 새 사이클이 생긴 뒤 다음 배치 전에 맞춘다.

### 미리포트 거래일 수동 해제 런북
지난 거래일 리포트가 매시 재시도에도 계속 실패하는 전략(`[리포트 미반영 전략 제외]` 반복)만 해당한다. 원인을 고칠 수 있으면 기다린다 — 다음 매시 :05에 자동으로 풀린다. 결과 불명 주문만 남은 날(1번 SELECT의 `reportable = false`)은 위 "SUBMITTING 잔류 주문 정정 런북"으로 푼다.

마커를 넣는 순간 계획 제외가 풀린다. 보정 전에 배치가 돌거나 보정을 잊으면 낡은 원장으로 주문하므로 순서를 지킨다.
0. 매매 배치가 돌지 않는 KST 08:00~21:00에, 매시 :05 재시도와 겹치지 않게 :10~:55 사이에 한다.
1. 화면에서 전략을 일시중지한다. 정지된 전략은 계획되지 않아 아래 단계 사이에 배치가 돌아도 주문이 나가지 않는다.
2. 1번 SELECT로 대상을 확인하고, 증권사에서 그날 체결을 확인한다. 그 전략의 SUBMITTING 주문이 남아 있으면 날짜와 관계없이 먼저 모두 위 런북으로 PLACED·FAILED로 정정한다. 미리포트일이 하루라도 남으면 보정이 거절되므로, 여러 날이 밀렸으면 3번(모든 날의 마커)을 다 끝낸 뒤 4번을 오래된 날부터 한다. 정정과 마커는 다음 매시 :05 전에 끝낸다.
3. 2번 SQL로 1번 SELECT에 나온 모든 날의 마커를 기록한다(자동 재리포트 중단).
4. 체결이 있으면 곧바로 관리자 수동 체결 보정으로 넣는다(주문번호 없이 — 번호를 넣으면 우리 주문과 겹쳐 거절된다). 체결이 0건이면 마커만 둔다. 번호 없는 보정은 중복 검사가 없다 — 응답이 없거나 오류가 나도 다시 보내지 말고 3번 SELECT로 포지션 행이 늘었는지 먼저 본다.
5. 1번을 다시 돌려 그 전략이 빠졌는지, 3번으로 최신 포지션이 증권사 보유 수량·예수금과 맞는지 본 뒤 재개한다.
```sql
-- 1. 대상 확인(TradingBatchRunPort.findUnreportedBefore와 같은 조건)
SELECT c.strategy_id, o.trade_date, bool_or(o.external_order_id IS NOT NULL AND r.strategy_id IS NULL AND c.end_date IS NULL) AS reportable,
       bool_or(o.status = 'SUBMITTING') AS has_submitting -- 코드에는 없는 확인용 열
FROM trading.orders o JOIN trading.strategy_cycle c ON c.id = o.strategy_cycle_id
JOIN trading.strategy s ON s.id = c.strategy_id AND s.deleted_at IS NULL
LEFT JOIN trading.trading_batch_report r ON r.trade_date = o.trade_date AND r.strategy_id = c.strategy_id
WHERE o.order_leg <> 'UNKNOWN'
  AND o.trade_date >= (SELECT MIN(trade_date) FROM trading.trading_batch_report) AND o.trade_date < (now() AT TIME ZONE 'Asia/Seoul')::date
  AND ((o.external_order_id IS NOT NULL AND r.strategy_id IS NULL AND c.end_date IS NULL) OR o.status = 'SUBMITTING')
GROUP BY c.strategy_id, o.trade_date ORDER BY o.trade_date;
-- 2. 마커 기록
INSERT INTO trading.trading_batch_report (trade_date, strategy_id) VALUES ('<거래일>', '<strategy_id>');
-- 3. 최신 포지션(보정 전후 비교 — 보정 청산으로 사이클이 닫혀도 보이게 사이클 종료를 보지 않는다)
SELECT p.created_at, c.end_date, p.holdings, p.avg_price, p.deposit FROM trading.cycle_position p JOIN trading.strategy_cycle c ON c.id = p.strategy_cycle_id
WHERE c.strategy_id = '<strategy_id>' ORDER BY p.created_at DESC LIMIT 3;
```

**자동 재리포트를 처음 배포하기 전 1회(#13, 이미 했으면 건너뛴다):** 옛 코드는 리포트가 실패한 날에도 DONE을 남겼고, 그런 날을 마커 없이 수동 보정했다면 배포 뒤 첫 매시 :05에 같은 체결이 다시 더해진다. 배포 전에 1번 SELECT를 돌려, `reportable = true`인 (거래일, 전략) 중 이미 수동 보정한 것은 배포 전에 2번으로 마커를 넣는다(보정은 다시 하지 않는다). 나머지는 자동 재리포트에 맡긴다.

**결과 불명 주문 판정을 처음 배포하기 전 1회:** 배포하면 지난 거래일 SUBMITTING이 남은 전략은 바로 계획에서 빠진다. 배포 전에 매매 창 밖에서 1번 SELECT의 `has_submitting = true` 행을 위 SUBMITTING 런북으로 정정한다. 그날 마커가 없는데 그 전략의 뒤 거래일 마커가 이미 있으면(옛 코드가 계획에서 빼지 않은 날) PLACED로 정정해 자동 재리포트에 맡기지 않는다 — 뒤 거래일 위에 그날이 다시 리포트된다. 일시중지 → 2번 마커 → 정정 → 체결이 있으면 번호 없이 수동 보정 → 3번 확인 → 재개 순서로 한다.

### 주식 분할·병합 런북
원장은 분할을 자동 반영하지 않는다(TQQQ·SOXL 등 분할 공시 확인은 수동). 분할 적용일 첫 개장 전에 그 종목의 전략마다 한다. 투자금 추가·인출로 흉내 내지 않는다(VR은 V가 커지고, 인출은 평단이 그대로다).
1. 전략을 일시중지하고(미체결 주문 취소) 마감 리포트까지 끝났는지 확인한다.
2. 백업 뒤 최신 포지션 행을 비율대로 고친다. `r` = 새 주식 수 ÷ 옛 주식 수(2:1 분할 = 2, 1:10 병합 = 0.1). 병합 단수주가 현금으로 정산되면 보유는 내림하고 정산금을 `deposit`에 더한다.
```sql
UPDATE trading.cycle_position SET holdings = holdings * <r>, avg_price = ROUND(avg_price / <r>, 2), closing_price = ROUND(closing_price / <r>, 2)
WHERE id = (SELECT p.id FROM trading.cycle_position p JOIN trading.strategy_cycle c ON c.id = p.strategy_cycle_id
            WHERE c.strategy_id = '<strategy_id>' AND c.end_date IS NULL ORDER BY p.created_at DESC LIMIT 1);
```
3. 증권사 보유 수량과 맞는지 본 뒤 재개한다. `start_amount`·VR `value`는 금액이라 바꾸지 않는다. INFINITE 리버스모드 별지점은 RAW 5거래일 종가 평균이라 분할 뒤 5거래일은 옛 가격이 섞인다 — 리버스모드면 그동안 재개하지 않는다. PRIVACY는 FIDA 매매표가 분할 뒤 값으로 바뀐 것을 확인하고 재개한다.

### 런타임 설정 합치기(V17) 런북
root V17이 설정 두 행을 `public.admin_runtime_settings`의 `runtime-settings` 행으로 복사한다. 옛 두 행은 직전 이미지용으로 남는다.
- **순서**: root V16이 아직 적용되지 않았으면 V17을 내지 않는다. `outOfOrder`가 꺼져 있어 V17 뒤에 V16이 오면 기동이 실패한다. 번호를 바꿔야 하면 파일명과 이 문서를 함께 고친다.
- **배포 전**: root의 `runtime` 행에 옛 `brokers`·`strategies`가 남아 있어도 쓰지 않는다. 운영에서 읽히는 trading 행이 기준이다. 둘을 나란히 보려면 `SELECT setting_key, setting_value FROM public.admin_runtime_settings UNION ALL SELECT setting_key, setting_value FROM trading.trading_runtime_settings;`
- **배포 중**: web·worker가 모두 바뀔 때까지 관리자 설정을 저장하지 않는다(옛 worker의 저장은 새 행에 반영되지 않는다).
- **되돌리기**: 직전 이미지는 옛 두 행을 읽는다. 배포 뒤 설정을 바꿨다면 되돌린 다음 관리자 화면에서 다시 저장한다. 다시 배포할 때 V17은 재실행되지 않으므로 새 이미지에서도 한 번 더 저장한다.
- **배포 후 확인**: 설정을 저장하기 전에 아래가 `t`여야 한다.
```sql
SELECT n.setting_value -> 'brokers' = p.setting_value -> 'brokers'
   AND n.setting_value -> 'auth' -> 'approvalRequired' = r.setting_value -> 'approvalRequired'
   AND n.setting_value -> 'benchmarks' IS NOT DISTINCT FROM r.setting_value -> 'benchmarks'
   AND n.setting_value -> 'strategies' = (SELECT jsonb_strip_nulls(jsonb_object_agg(k, jsonb_build_object('enabled', v -> 'enabled', 'fields', v - 'enabled')))
                                          FROM jsonb_each(p.setting_value -> 'strategies') AS s(k, v)) AS same
FROM public.admin_runtime_settings n, public.admin_runtime_settings r, trading.trading_runtime_settings p
WHERE n.setting_key = 'runtime-settings' AND r.setting_key = 'runtime' AND p.setting_key = 'trading-policy';
```
- **다음 배포(contract)**: root 마이그레이션으로 `runtime` 행 삭제, trading 마이그레이션으로 `trading.trading_runtime_settings` drop(`-- contract-ok:`). `V17RuntimeSettingsMergeMigrationDbTest`와 V23 테스트의 정책 JSON 부분을 함께 지운다.

### 패키지 루트 분리 배포

패키지 루트 분리(2026-10, `com.kista.api`/`com.kista.tradingcore`/`com.kista.shared`)는 루트 이동이라 모든 미완료 EPR row가 고아가 된다.
위 "배포 직전 EPR 정리 런북" 절차를 그대로 적용한다.

## 백업/복구 런북

백업·복구·서버 초기 설정은 kista-infra 소관이다 — `kista-infra/README.md` "백업/복구"·"서버 재구축"·"대기 호스트 승격" 참고(여기에 사본을 두지 않는다).

### 복구 뒤 앱 쪽 확인
1. 복원 명령은 `kista-infra/README.md` "백업/복구"를 따른다
2. 복원 후 두 이력 테이블 `flyway_schema_history_api`(root)·`flyway_schema_history_trading`(trading)의 최신 버전이 각각 배포 코드의 `db/migration`·`db/migration-trading` 버전과 일치하는지 확인 — 불일치 시 앱 기동 실패. 2026-11-16 이전 덤프에 남은 옛 공용 `public.flyway_schema_history`는 쓰지 않는 테이블이라 검증 대상이 아니다
3. 앱 재기동 후 `/actuator/health` 200 확인 + 텔레그램 시작 알림 수신 확인

### 키 백업 (분실 시 복구 불가 — DB 백업과 별도 보관 필수)
- `AES_ENCRYPTION_KEY` — 분실 시 accounts의 암호화 컬럼(계좌번호·API 키) 전체 복호화 불가 → 사용자 재등록 필요
- `JWT_SIGNING_KEY` — 교체·분실해도 RT(DB)로 새 AT를 받는다. 검증 키가 하나라 web·worker가 다른 키로 도는 동안은 401로 로그아웃될 수 있어 두 role을 이어서 교체한다
- `BACKUP_ENCRYPTION_KEY` — 분실 시 Object Storage의 모든 DB 백업 복호화 불가 (백업 자체가 무의미해짐)
- 확인: kista-infra 레포의 GPG 암호화 시크릿 파일에 원본 보관, GH secret은 `gh secret list`로 이름만 확인 가능(값은 안 보임)
