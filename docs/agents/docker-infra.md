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
- **2-role 배포**: 같은 GHCR 이미지(`app.jar` 하나, trading-core 포함)를 컨테이너 2개로 띄운다 — `kista-web`(HTTP, `KISTA_ROLE=web`)·`kista-worker`(`KISTA_ROLE=worker`, 매매 배치·비-매매 스케쥴러·엔진 HTTP). compose는 role별 이미지 변수(`KISTA_WEB_IMAGE`/`KISTA_WORKER_IMAGE`)를 쓰고 kista-infra가 `images.env`로 주입한다. 한 요청 안의 role은 `deploy/server/roles` 순서(kista-worker → kista-web — 엔진 경로·스케쥴러를 맡는 role 먼저)로 교체되며 하나라도 헬스 실패면 그 요청에서 바꾼 role 전부를 직전 release로 롤백한다. kista-web은 bundle `deploy/server/bluegreen`에 등록돼 blue/green으로 교체된다 — 새 컨테이너를 옆에 띄워 게이트 통과 후 옛 컨테이너를 제거한다(실패 시 새 컨테이너만 제거). 설계: kista-infra `docs/design.md` "결정: blue/green". **매매 시간대 배포 가드는 폐지됐다** — kista-worker는 재기동 시 진행 중 매매 배치를 재개한다(workflow.md "재기동 종료·재개"). 그 전제로 kista-worker는 단일 인스턴스·stop-first 교체·`stop_grace_period` ≥ 200s를 유지해야 하며 `.github/tests/compose-invariants.bats`가 잠근다(blue/green·start-first·scale 금지 — 재개가 잔여 락을 넘겨받아 이중 실행). infra compose(postgres·redis) 변경만 kista-infra가 KST 시각 창으로 막는다. EPR은 `public.event_publication` 하나이고 `SPRING_MODULITH_EVENTS_REPUBLISH_OUTSTANDING_EVENTS_ON_RESTART=true`는 kista-worker에만 둔다(kista-web은 false — 둘 다 true면 이중 claim). 수동 트리거(`/api/admin/scheduler/*`)·엔진 경로는 Caddy가 kista-worker로 라우팅하고 나머지는 kista-web이다. 라우팅은 이 레포 `deploy/server/caddy/kista-api.caddy`가 소유하고(kista-infra Caddyfile은 import만, 설치·reload는 reconcile.sh) `CaddyRoutingTest`가 `@scheduler`·`@trading` regex와 컨트롤러 경로·`RoleRoutingGuard`를 양방향 대조한다 — 엔진 공개 경로를 추가하면 regex 갱신을 요구한다. role과 맞지 않는 요청은 `RoleRoutingGuard`가 503 `WRONG_ROLE`로 거절한다. reconcile은 role 교체가 모두 통과한 뒤 라우팅 스니펫을 설치·reload하므로, 경로를 web→worker로 옮기는 배포는 새 web 기동부터 reload까지(실측 약 10초, 2026-11-29) 그 경로가 503 `WRONG_ROLE`이 된다 — 순서는 바꾸지 않고 그런 배포는 매매 시간 밖에 낸다. deploy 잡은 `production` GitHub 환경을 참조한다 — protection rule 없음(필수 리뷰어를 걸면 미승인 run이 `waiting`으로 concurrency 그룹을 점유해 이후 배포가 멈춘다. 다시 걸 경우 미승인 run은 반드시 취소할 것).
- **503 `ENGINE_RESTARTING`은 Caddy만 낸다**: kista-worker 교체 중 Caddy가 엔진으로 분류한 경로(`vars engine`, `(upstream-stop-first)` 5초 대역)에서 `deploy/server/caddy/kista-api.caddy`의 `handle_errors`가 만든다. 앱이 web→worker 내부 API 연결 실패를 같은 503으로 매핑하던 동작(`01f48022c`)은 내부 API 클라이언트 제거(`16e97eccb`, 2026-11-29 배포)와 함께 없어졌다. 그래서 지금은 비엔진 경로가 worker 교체 때문에 503을 받지 않는다. 엔진 경로 probe 판정은 이 대역만 본다.
- **role별 `mem_limit` 근거**: JVM은 한 번 잡은 힙을 OS에 돌려주지 않는다. 그래서 관측 사용량이 낮아도 `mem_limit`을 낮추지 않는다. kista-web 2048m은 `-Xmx1280m` + 메타스페이스 384m + 코드캐시 96m + 네이티브 여유 기준이고, kista-worker 3072m은 `-Xmx2048m` + 메타스페이스 384m + 코드캐시 80m 기준이다(백테스트 캔들 적재 피크 대비). 값의 원본은 `deploy/server/docker-compose.yml`이다.
- **Flyway 마이그레이션 backward-compat 필수(root 마이그레이션 한정 — trading-core `migration-trading`은 독립)**: kista-web·kista-worker는 같은 요청에서 함께 교체되지만 그 사이(그리고 롤백 시)에 한쪽만 새 이미지인 구간이 있다. 컬럼 추가는 nullable/DEFAULT, 드롭·리네임은 두 배포로 나눠 코드가 참조를 먼저 끊는다(expand/contract). 이 조건을 못 지키는 마이그레이션은 두 role을 같은 커밋에서 함께 배포한다. **롤백 주의**: 신규 마이그레이션이 포함된 배포는 `validate-on-migrate: true`라 이전 이미지로 롤백하면 기동 실패할 수 있다(이력 테이블은 root `flyway_schema_history_api`·trading `flyway_schema_history_trading`으로 서비스별). 스키마 재편 이행은 2026-09 완료, 절차는 git 태그 `archive/docs-2026-11` 참고.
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
- 앱은 텔레그램 Update를 받지 않는다(웹훅·봇 명령·승인 버튼 없음, `decisions.md`). 등록한 봇에 웹훅이 남아 있으면 `curl -X POST "https://api.telegram.org/bot{TOKEN}/deleteWebhook"`로 지운다. 확인: `getWebhookInfo`의 `url`이 빈 문자열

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
- **스케줄러 미실행 감지(dead-man's switch)**: healthchecks.io(무료) — `TradingBatchScheduler#pingDailyHeartbeat`가 매일 07:35 KST에 그날 개장·마감 배치가 모두 끝났거나 휴장이면 `HEARTBEAT_URL`로 핑한다(체크 설정은 매일 07:30 KST, grace 30분 — `scheduler-time-table.md`). 배포는 07:30~07:40을 피한다(그때 worker가 내려가 있으면 핑이 빠진다). `HEARTBEAT_URL` 미설정 시 핑 생략(배포 안전)
- **메트릭 가시성**: Grafana Cloud OTLP push — 호스팅 위치 무관하게 `micrometer-registry-otlp`가 앱에서 직접 `management.otlp.metrics.export.url`로 60초 간격 push (`GRAFANA_CLOUD_OTLP_*` 환경변수, kista-infra의 `secrets/kista-api.env`로 관리 — 값 목록은 저장소 루트 `.env.example` 참고)
  - 운영 HTTP로 여는 actuator는 health뿐(`application-prod.yml` exposure, OpenAPI·Swagger UI도 운영에서 끔). Caddy 스니펫도 health 밖의 `/actuator`와 문서 경로를 404로 막는다 — 지표는 push라 `/actuator/prometheus`를 외부에서 긁지 않는다
  - 직접 만든 지표: `kista.app.errors`(관리자 오류·웹 500), `kista.broker.calls`(증권사 호출 최종 결과), `kista.scheduler.runs`·`kista.scheduler.last.success`(`SchedulerJobRunner` 작업), `kista.orders.submit`(배치 주문 접수 결과). 태그 뜻과 경보 식은 `deploy/grafana/alerts.md`가 원본이며, 경보 규칙은 사용자가 Grafana Cloud에서 만들고 이메일로 받는다
  - 지표를 새로 만들 때: 태그 값이 정해진 카운터는 기동 때 0으로 등록하고(`increase()`는 새 시리즈의 첫 값을 증가로 보지 않는다), 태그 이름에 `job`을 쓰지 않는다(OTLP 변환에서 `service.name`이 덮어쓴다). 계좌·주문 id와 URL은 태그에 넣지 않는다
  - 대시보드 JSON: `deploy/grafana/kista-api-dashboard.json` — Grafana Cloud 계정 유실 시 재구성용, Dashboards → New → Import로 재적용
  - **Import 시 주의**: 대시보드 JSON Model 편집창(Settings → JSON Model)은 계정이 이미 v2 스키마(`elements`/`layout`)로 마이그레이션된 경우 구버전 `panels`/`gridPos` JSON을 거부함(`Missing property "elements"` 등) — 기존 대시보드를 고치려 하지 말고 **Import로 새로 생성** 후 기존 것 삭제
  - Grafana Cloud 메트릭 이름은 Micrometer 관례와 다를 수 있음 — 예: 업타임은 `process_uptime_seconds`가 아니라 **`process_uptime_milliseconds`**(단위도 ms). 확인 방법: Explore에서 `{application="kista-api"}`로 전체 시리즈 조회 후 이름 확인

### 서버(OCI) 환경변수 설정
환경변수는 전부 kista-infra 레포의 sops + age 암호화 시크릿으로 관리한다(절차·필요 도구는 `kista-infra/secrets/README.md`).
```bash
cd ../kista-infra
sops edit secrets/kista-api.env      # $EDITOR로 열기 → 저장 시 바뀐 값만 재암호화 → commit/push하면 다음 배포에 반영
```
- 필수/선택 키 전체 목록은 이 저장소 루트 `.env.example` 참고(JWT_SIGNING_KEY·AES_ENCRYPTION_KEY·ADMIN_KAKAO_IDS·INTERNAL_API_TOKEN·카카오 OAuth·DB_URL/USERNAME/PASSWORD·CORS_ALLOWED_ORIGINS·HEARTBEAT_URL·GRAFANA_CLOUD_OTLP_* 등).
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
UPDATE trading.orders SET status = 'FAILED' WHERE id = '<id>' AND status = 'SUBMITTING';                                          -- 미접수(같은 날 재실행이 leg를 다시 만든다, DCA는 그날 건너뜀)
```
- 리포트가 이미 지난 거래일에 PLACED로 정정했고 실제 체결됐다면, 그날 리포트 마커(`trading_batch_report`)가 있을 때만 관리자 수동 체결 보정으로 포지션을 반영한다. 마커가 없으면 다음 매시 :05 자동 재리포트가 반영하므로 보정하지 않는다(이중 반영). 접수 도중 끊긴 날도 같다 — 정정만 하면 매시 :05 리포트가 이어받는다.

### 미리포트 거래일 수동 해제 런북
지난 거래일 리포트가 매시 재시도에도 계속 실패하는 전략(`[리포트 미반영 전략 제외]` 반복)만 해당한다. 원인을 고칠 수 있으면 기다린다 — 다음 매시 :05에 자동으로 풀린다.
```sql
-- 1. 대상 확인(TradingBatchRunStore.findUnreportedBefore와 같은 조건)
SELECT DISTINCT c.strategy_id, o.trade_date FROM trading.orders o JOIN trading.strategy_cycle c ON c.id = o.strategy_cycle_id
JOIN trading.strategy s ON s.id = c.strategy_id AND s.deleted_at IS NULL
WHERE o.external_order_id IS NOT NULL AND o.order_leg <> 'UNKNOWN' AND c.end_date IS NULL
  AND o.trade_date >= (SELECT MIN(trade_date) FROM trading.trading_batch_report) AND o.trade_date < (now() AT TIME ZONE 'Asia/Seoul')::date
  AND NOT EXISTS (SELECT 1 FROM trading.trading_batch_report r WHERE r.trade_date = o.trade_date AND r.strategy_id = c.strategy_id);
-- 2. 증권사에서 그날 체결을 확인한 뒤 마커 기록(자동 재리포트 중단)
INSERT INTO trading.trading_batch_report (trade_date, strategy_id) VALUES ('<거래일>', '<strategy_id>');
```
3. 곧바로 관리자 수동 체결 보정으로 그날 체결을 넣는다(주문번호 없이 — 번호를 넣으면 우리 주문과 겹쳐 거절된다). 다음 배치 전에 끝내지 않으면 낡은 원장으로 주문한다.

**자동 재리포트를 처음 배포하기 전 1회:** 옛 코드는 리포트가 실패한 날에도 DONE을 남겼고, 그런 날을 마커 없이 수동 보정했다면 배포 뒤 첫 매시 :05에 같은 체결이 다시 더해진다. 배포 전에 1번 SELECT를 돌려, 나온 (거래일, 전략) 중 이미 수동 보정한 것은 배포 전에 2번으로 마커를 넣는다(보정은 다시 하지 않는다). 나머지는 자동 재리포트에 맡긴다.

### 주식 분할·병합 런북
분할이 발효하면(분할일 직전 거래 세션의 마감) 그 종목의 전략은 원장을 환산할 때까지 주문이 막힌다. 환산은 관리자가 전략마다 한 번 한다. **분할 전날 리포트가 끝난 뒤(마감 약 20분 뒤)부터 분할일 개장 전까지** 끝내면 쉬는 날이 없다. 투자금 추가·인출이나 직접 UPDATE로 흉내 내지 않는다. 차단·환산 규칙은 `modules/tradingcore/trading.md` "주식분할", 점검 시각은 `scheduler-time-table.md`.

관리자 화면이 없으면 아래 호출을 쓴다. 400이면 `detail`이 거절 이유다.
```bash
API=<API 주소>; TOKEN=<관리자 액세스 토큰>; SPLIT=<분할 ID>; STRATEGY=<전략 ID>
admin() { curl -sS -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' "$@" | jq; }
```

**1. 알림을 보고 비율과 분할일을 확인한다.** 알림은 `[주식분할 공시]`·`[주식분할 감지]`·`[주식분할 차단]` 등이다. 운용사 공지나 증권사 공지로 확인한다.
```bash
admin "$API/api/admin/stock-splits"
# {"items":[{"id":"<분할 ID>","ticker":"TQQQ","exDate":"2027-03-16","fromQuantity":1,"toQuantity":2,"source":"CORPORATE_ACTION","status":"DETECTED",
#   "effectiveAt":"2027-03-15T20:00:00Z","pendingCount":1,"appliedCount":0}]}
```
- 1주가 2주가 되면 from 1·to 2, 2주가 1주가 되면(병합) from 2·to 1이다. `effectiveAt`은 반영할 수 있는 시각이고, 그 해 시장 캘린더가 없으면 null이다.
- 비율이 null이거나 날짜·비율이 틀리면 확정한다. 목록에 없으면 등록한다(201). 둘 다 `source`가 `ADMIN`이 되고 공시가 덮어쓰지 않는다.
```bash
admin -X PATCH "$API/api/admin/stock-splits/$SPLIT" -d '{"exDate":"<분할일>","fromQuantity":1,"toQuantity":2}'
admin -X POST "$API/api/admin/stock-splits" -d '{"ticker":"<종목>","exDate":"<분할일>","fromQuantity":1,"toQuantity":2}'
```
- 분할이 아니면 해제한다. 현재가만 보고 감지한 급등락은 **비율을 확정하지 말고 그대로** 해제한다. **실제 분할은 해제하지 않는다.** 해제하면 대부분 막히지 않아 환산하지 않은 원장으로 주문이 나갈 수 있다. 비율이 있는 채 해제한 분할은 분할일 당일 현재가가 전일 종가의 0.55배 미만이거나 1.75배를 넘을 때만 막히고, 전일 종가가 이미 분할 뒤 값으로 조정됐으면 2:1도 통과한다. 잘못 해제했으면 그 종목의 전략을 먼저 일시정지하고, 위 PATCH로 날짜와 비율을 다시 확정한 뒤 2단계부터 한다. 이미 나간 주문이 있으면 증권사 보유와 원장을 비교한다.
```bash
admin -X PATCH "$API/api/admin/stock-splits/$SPLIT/dismiss"   # status가 DISMISSED, pendingCount는 0
```

**2. 분할 전날 리포트가 끝났는지 보고, 증권사 화면과 계산값을 비교한다.**
```bash
admin "$API/api/admin/stock-splits/$SPLIT/applications"
# {"items":[{"strategyId":"<전략 ID>","strategyType":"INFINITE","broker":"TOSS","status":"PENDING",
#   "before":{"holdings":100,"avgPrice":50.00,"closingPrice":60.00},"computed":{"holdings":200,"avgPrice":25.00,"closingPrice":30.00,"fraction":0},
#   "applied":null,"brokerQuantity":200,"blockedReason":null,"reasonRequiredMessage":null,"closedTradeDates":[],"cashInLieu":null,...}]}
```
- 발효 전에는 목록이 비어 있을 수 있다. `closedTradeDates`가 비어 있고 두 문구가 null이면 정상이다.
- `closedTradeDates`에 날짜가 있으면 그날 마감 리포트가 끝나지 않았다. **반영하지 말고 리포트를 기다린다**(매시 05분에 다시 시도한다). 그날 결과를 모르는 주문(SUBMITTING)이 있으면 위 "SUBMITTING 잔류 주문 정정 런북"부터 하고, 리포트가 끝난 뒤 다시 조회한다.
- 기다릴 수 없어 사유를 적고 반영하면 그 날짜들을 리포트 없이 닫는다. 그날 체결은 반영할 보유·평단에 직접 넣어야 하고 **예수금은 바뀌지 않는다**. 예수금은 사용자 승인을 받아 따로 정정한다.
- `brokerQuantity`가 `computed.holdings`와 다르면 이유를 먼저 찾는다. 증권사가 아직 분할을 반영하지 않았거나, 같은 계좌에서 직접 매매했을 수 있다. null이면 모의계좌이거나 조회 실패다. 증권사가 아직 반영하지 않았다면 수량으로는 분할일을 확인할 수 없다. 운용사 공지의 분할일을 다시 보고, 확실하지 않으면 증권사 수량이 바뀐 뒤에 반영한다(개장 주문은 빠질 수 있다).
- 비율을 확정했는데 `computed`가 null이면 분할일 개장 뒤에 원장 행이 생겼거나 발효 뒤에 주식을 추가·인출한 것이다. 증권사 값을 보고 반영할 값을 정하고 사유를 적는다. 분할 전날 마감과 리포트 사이 몇 분 동안 주식을 추가·인출했으면 경고가 나오지 않을 수 있으니, 그 무렵 조정이 있었는지 따로 본다.

**3. 전략마다 반영한다.** `expectedBefore`와 `expectedClosedTradeDates`에는 방금 조회한 `before`와 `closedTradeDates`를 그대로 넣는다. 나머지는 `computed` 값이다.
```bash
admin -X POST "$API/api/admin/stock-splits/$SPLIT/applications" -d '{"strategyId":"'$STRATEGY'",
  "expectedBefore":{"holdings":100,"avgPrice":50.00,"closingPrice":60.00},"expectedClosedTradeDates":[],
  "holdings":200,"avgPrice":25.00,"closingPrice":30.00,"cashInLieu":null,"reason":null}'
# status가 APPLIED, applied가 보낸 값, appliedAt이 반영 시각. brokerQuantity는 항상 null
```
- 정지한 전략도 반영해야 재개할 수 있다. 1단계 목록의 `pendingCount`가 0이면 끝났다.
- 개장 배치 뒤에 반영하면 그날 개장 주문은 빠지고 마감 배치부터 주문한다. 이미 체결된 분할일 주문은 매시 05분 리포트가 환산한 원장에 더한다.
- 분할일 주문이 이미 나갔으면 **다음 개장 전 마지막 매시 05분(DST 22:05, 비DST 23:05 KST)보다 먼저** 반영하고, 그 뒤 분할일 리포트가 끝났는지 본다. "미리포트 거래일 수동 해제 런북"의 1번 SELECT에 그 전략이 나오지 않으면 끝난 것이다. 끝나지 않으면 다음 개장 배치가 `[리포트 미반영 전략 제외]`로 전략을 빼 그날 개장 주문이 나가지 않는다.
- 반영한 뒤 분할 전 거래일이 미리포트로 드러나면 매시 `[마감 리포트 보류] … 분할 전 거래일인데 원장이 이미 분할 뒤 기준` 알림이 오고 그 전략의 주문이 계속 막힌다. 저절로 풀리지 않는다. 증권사 보유와 원장을 비교해 그날 체결이 반영 값에 들어 있는지 본 뒤 "미리포트 거래일 수동 해제 런북"의 INSERT로 그날을 닫는다. 분할일 전 체결은 수동 체결 보정이 거절하므로, 빠진 체결이 있으면 사용자 승인을 받아 원장을 따로 정정한다.

**4. 끝수 대금(1주 미만을 정산한 현금)이 입금되면 한 번만 적는다.** 3단계의 `cashInLieu`로 함께 보내도 된다. 투자금 추가로 넣으면 원금으로 잡힌다.
```bash
admin -X PATCH "$API/api/admin/stock-splits/$SPLIT/applications/$STRATEGY/cash-in-lieu" -d '{"amount":<입금액>}'   # cashInLieu에 금액이 찬다
```
- 병합으로 계산값이 0주가 될 수 있다. 사유를 적고 `holdings` 0, `avgPrice` null로 반영한 뒤 끝수 대금을 적는다. 사이클은 끝나지 않고 보유 없이 이어진다.

**5. PRIVACY 전략이 있으면 FIDA 기준표가 분할 뒤 값인지 확인한다.** `GET /api/admin/privacy-trade-bases`에서 분할일 뒤 표의 주문 가격·평단·보유를 본다. 분할 전 값이면 기준표를 고친다. `[PRIVACY 기준표 분할 확인]` 알림은 새 PRIVACY 주문만 막혔다는 뜻이다. **맞는 표도 막힐 수 있다.** 값을 맞지 않게 고치지 않는다. 표가 바뀌어 검사를 통과하거나 분할일부터 10개 세션이 지나면 풀린다.

`[주식분할 차단 전략의 남은 주문]` 알림이 오면 분할 전 수량으로 낸 주문이 증권사에 살아 있을 수 있다. 자동으로 취소하지 않으므로 확인하고 필요하면 취소한다.

자주 나오는 거절:

| `detail` 또는 `blockedReason` | 할 일 |
|---|---|
| 분할 비율이 정해지지 않았습니다 | 1단계에서 날짜와 비율을 확정한다 |
| 분할이 아직 발효되지 않았습니다 | `effectiveAt` 뒤에 한다 |
| 같은 종목의 분할이 가까운 날짜에 하나 더 있습니다 | 잘못된 행을 해제한다(이미 반영한 쪽은 해제할 수 없으니 새 행을 해제). 그 전에는 어느 쪽도 반영할 수 없다 |
| 아직 접수하지 않은 주문이 있습니다 | 전략을 일시정지하거나 주문을 취소한다 |
| 체결 전 주문이 있습니다 | 위와 같다. 아니면 그 거래일 장 마감 뒤에 한다 |
| 접수 여부를 모르는 주문이 있습니다 | "SUBMITTING 잔류 주문 정정 런북"을 먼저 한다 |
| 새 사이클을 여는 중입니다 | 잠시 뒤 다시 한다. 계속되면 일시정지한 뒤 한다 |
| 그 사이 원장이 바뀌어 반영하지 않았습니다 | 2단계부터 다시 한다. 사유로 넘길 수 없다 |
| … 사유를 적어야 반영할 수 있습니다 | 문구의 조건을 확인하고 `reason`을 적는다(500자 이내) |
| 이미 반영한 전략이 있어 분할을 바꾸거나 해제할 수 없습니다 | 비율이 틀렸으면 아래 되돌리기부터, 분할일이 틀렸으면 아래 "분할일을 하루 이르게 등록했을 때"를 한다 |

공시와 등록 값이 다를 때:
- 해제한 분할과 가까운 날짜(10개 세션 안)의 공시는 등록하지 않고 알리기만 한다. 실제 분할이면 해제한 행을 공시 날짜와 비율로 확정하거나 새로 등록한다. 놓치면 배치의 시세 검사가 마지막 방어다.
- 관리자가 등록·확정한 뒤 10개 세션 안의 다른 공시도 알리기만 한다. 공시가 맞으면 다시 확정한다. 비율을 쓸 수 없는 공시는 확정한 뒤에도 조회되는 동안 알림이 이어진다.
- 이미 발효한 분할은 공시가 미래 날짜로 바뀌어도 옮기지 않고 계속 막는다. 벌써 분할됐으면 등록된 날짜로, 아직이면 공시 날짜로 확정한다.

**분할일을 하루 이르게 등록했을 때.** 등록한 분할일의 배치가 `[주식분할 날짜 확인]`(비율이 크면 `[주식분할 감지]`)으로 주문을 막는다. 이 검사는 등록한 분할일 하루만 하므로 **그 종목의 전략을 먼저 일시정지하고** 실제 분할일을 확인한다. 정지하지 않으면 다음 세션에 환산된 수량과 가격으로 분할 전 시장에 주문이 나갈 수 있다. 날짜가 맞으면 재개한다.
- 반영한 전략이 없으면 1단계로 맞는 날짜를 확정한다.
- 반영했고 그날 마감 리포트 전이면 전략마다 아래 되돌리기를 한 뒤 맞는 날짜를 확정하고, 실제 분할일 전날 리포트 뒤에 다시 반영한다.
- 리포트가 끝난 뒤에는 새 원장 행 때문에 되돌리기가 멈출 수 있고, 반영한 분할이라 확정과 해제도 거절된다. 그날 주문이 없었으면 보유와 평단은 실제 분할일부터 맞다. 시세가 실제 분할일로 조정되면 등록한 날짜와 맞지 않아 주문이 약 10개 세션 막힌다. 그 끝에 `[주식분할 감지]`로 실제 분할일의 비율 미정 분할이 새로 생기면, 이미 환산했으므로 **반영하지 말고 해제한다.** 잘못 등록한 날에 VR 새 사이클이 열렸으면 V가 부풀었을 수 있으니 재개하지 말고 새로 판단한다.
- 기다릴 수 없으면 사용자 승인을 받고 백업 뒤에 분할일만 고친다. 실제 분할일이 등록한 날짜의 바로 다음 세션이고 아래 SELECT가 조건을 모두 채울 때만 쓴다. 하나라도 어긋나면 새로 판단한다.
```sql
-- 1. 읽기 전용. close_phase는 DONE, orders와 new_cycles는 0이어야 한다. <거래일> = 잘못 등록한 분할일의 다음 날(KST 거래일)
SELECT s.id, s.type, a.status,
       (SELECT phase FROM trading.trading_batch_run WHERE job_name = 'trading-close' AND trade_date = DATE '<거래일>') AS close_phase,
       (SELECT count(*) FROM trading.orders o JOIN trading.strategy_cycle c ON c.id = o.strategy_cycle_id
         WHERE c.strategy_id = s.id AND o.trade_date = DATE '<거래일>' AND (o.external_order_id IS NOT NULL OR o.status = 'SUBMITTING')) AS orders,
       (SELECT count(*) FROM trading.strategy_cycle c WHERE c.strategy_id = s.id AND c.start_date = DATE '<거래일>') AS new_cycles
FROM trading.strategy_split_application a JOIN trading.strategy s ON s.id = a.strategy_id WHERE a.stock_split_id = '<분할 ID>';
-- 2. 다음 배치가 새 날짜로 판정한다. 같은 종목·날짜의 분할이 이미 있으면 유일키로 실패한다
UPDATE trading_ref.stock_split SET ex_date = DATE '<실제 분할일>', updated_at = now()
WHERE id = '<분할 ID>' AND ex_date = DATE '<잘못 등록한 분할일>';
```
- 고친 뒤 2단계 목록에 새 `PENDING`이 생기면(그 사이 등록한 전략) 반영한다. INFINITE는 그날 리포트가 환산한 평단을 분할 전 종가와 비교했으므로 리버스 진입·이탈이 잘못되지 않았는지 보고 재개한다.

**주식분할 처리를 처음 배포할 때.**
- 배포 전에 시장 캘린더를 본다. 최근 10개 세션을 채우지 못하거나 그 사이 날짜가 비어 있으면 배치 검사가 실패해 모든 종목이 막힌다. 휴장일과 주말도 시각이 비어 있는 행으로 있어야 한다.
```sql
-- 읽기 전용. days는 26, sessions는 10 이상이어야 한다
SELECT count(*) AS days, count(open_at) AS sessions
FROM trading_ref.us_market_sessions WHERE trade_date BETWEEN CURRENT_DATE - 25 AND CURRENT_DATE;
```
- 첫 공시 점검(09:30·14:30·19:30)이 분할일이 지난 10일 안인 분할도 등록하므로, 이미 손으로 원장을 고친 전략이 `PENDING`이 된다. **다시 환산하지 않는다.** 그 종목의 전략을 모두 고쳤으면 분할을 해제한다(1단계). 일부만 고쳤으면 해제하지 말고, 고친 전략은 지금 원장 값을 사유와 함께 그대로 반영하고 나머지는 계산값으로 반영한다.
- 되돌릴 때는 `deploy/server/README.md` "주식분할 롤백 주의"를 먼저 본다.

배치가 주문을 계획하고 저장하는 사이에 수동 체결 보정이 들어가면 그 전략은 그 배치의 주문을 내지 않는다. 빠진 개장(AT_OPEN) 주문은 마감 배치가 다시 만들지 않으므로 보정은 배치 시각을 피한다.

**반영 되돌리기.** API는 없다. 아래 SQL은 반영 뒤에 새 원장 행·투자금 조정·주문이 있으면 스스로 멈춘다. 그때는 쓰지 말고 새로 판단한다. **운영 실행은 사용자 승인을 받고 백업 뒤에 한다.** 전략 하나씩 `docker exec -i kista-postgres psql -U kista -d kistadb`에서 두 자리표시자를 바꿔 실행한다. 기록을 먼저 고치고 원장 행을 지우는 순서를 바꾸지 않는다. 끝나면 전략이 다시 막히고 2단계부터 다시 반영할 수 있다. 같은 SQL을 `src/test/resources/sql/stock-split-undo.sql`로 테스트하므로 고칠 때 둘을 함께 고친다.
```sql
-- 주식분할 수동 반영 되돌리기 — 전략 하나, 분할 하나
-- <STRATEGY_ID>와 <SPLIT_ID>를 바꿔 실행한다. DO 블록 하나라 중간에 멈추면 아무것도 바뀌지 않는다
-- 반영 뒤에 체결·투자금 조정·새 사이클이 원장에 들어왔거나 새 주문이 있으면 멈춘다 — 그때는 이 절차를 쓰지 않고 새로 판단한다
DO $$
DECLARE
    v_strategy uuid := '<STRATEGY_ID>';
    v_split    uuid := '<SPLIT_ID>';
    v_cycle    uuid;                                       -- 최신 사이클
    v_app      trading.strategy_split_application%ROWTYPE; -- 반영 기록
    v_prev     trading.cycle_position%ROWTYPE;             -- 반영 직전 원장 행
    v_first    trading.cycle_position%ROWTYPE;             -- 반영 뒤 첫 행
    v_last     trading.cycle_position%ROWTYPE;             -- 반영 뒤 마지막 행
    v_rows     int;                                        -- 반영 뒤 행 수
BEGIN
    -- 앱과 같은 순서로 잠근다: 분할 → 최신 사이클 → 반영 기록
    PERFORM 1 FROM trading_ref.stock_split WHERE id = v_split FOR NO KEY UPDATE;
    SELECT id INTO v_cycle FROM trading.strategy_cycle WHERE strategy_id = v_strategy ORDER BY created_at DESC LIMIT 1;
    PERFORM 1 FROM trading.strategy_cycle WHERE id = v_cycle FOR NO KEY UPDATE;
    SELECT * INTO v_app FROM trading.strategy_split_application
     WHERE strategy_id = v_strategy AND stock_split_id = v_split AND status = 'APPLIED' FOR UPDATE;
    IF NOT FOUND THEN
        RAISE EXCEPTION '반영한 기록이 없습니다.';
    END IF;
    -- 잠금을 기다리는 동안 열린 사이클도 여기서 걸린다
    IF v_app.strategy_cycle_id IS DISTINCT FROM
       (SELECT id FROM trading.strategy_cycle WHERE strategy_id = v_strategy ORDER BY created_at DESC LIMIT 1) THEN
        RAISE EXCEPTION '반영 뒤에 새 사이클이 열려 되돌리지 않습니다.';
    END IF;
    IF EXISTS (SELECT 1 FROM trading.cycle_capital_event WHERE strategy_cycle_id = v_app.strategy_cycle_id AND occurred_at >= v_app.applied_at) THEN
        RAISE EXCEPTION '반영 뒤에 투자금 조정이 있어 되돌리지 않습니다.';
    END IF;
    -- 환산한 수량과 가격으로 만든 주문이 남았거나 증권사에 나간 적이 있으면 원장을 되돌려도 체결이 분할 뒤 기준으로 들어온다
    IF EXISTS (SELECT 1 FROM trading.orders o JOIN trading.strategy_cycle c ON c.id = o.strategy_cycle_id
                WHERE c.strategy_id = v_strategy AND o.created_at >= v_app.applied_at
                  AND (o.status IN ('PLANNED', 'SUBMITTING', 'PLACED') OR o.external_order_id IS NOT NULL)) THEN
        RAISE EXCEPTION '반영 뒤에 만든 주문이 있어 되돌리지 않습니다.';
    END IF;

    SELECT count(*) INTO v_rows FROM trading.cycle_position
     WHERE strategy_cycle_id = v_app.strategy_cycle_id AND created_at >= v_app.applied_at;
    SELECT * INTO v_prev FROM trading.cycle_position
     WHERE strategy_cycle_id = v_app.strategy_cycle_id AND created_at < v_app.applied_at ORDER BY created_at DESC, id DESC LIMIT 1;
    SELECT * INTO v_first FROM trading.cycle_position
     WHERE strategy_cycle_id = v_app.strategy_cycle_id AND created_at >= v_app.applied_at ORDER BY created_at, id LIMIT 1;
    SELECT * INTO v_last FROM trading.cycle_position
     WHERE strategy_cycle_id = v_app.strategy_cycle_id ORDER BY created_at DESC, id DESC LIMIT 1;

    -- 반영 뒤 행은 환산 행과 따로 기록한 끝수 대금 행뿐이어야 하고, 값도 기록과 같아야 한다(시드 수정처럼 행을 고치는 변경도 잡는다)
    IF NOT (v_rows = CASE WHEN v_app.cycle_position_id IS NULL THEN 0 ELSE 1 END
            OR (v_app.cash_in_lieu IS NOT NULL AND v_rows = CASE WHEN v_app.cycle_position_id IS NULL THEN 1 ELSE 2 END
                AND v_first.deposit = CASE WHEN v_app.cycle_position_id IS NULL THEN v_last.deposit ELSE v_prev.deposit END))
       OR (v_app.cycle_position_id IS NOT NULL AND v_first.id IS DISTINCT FROM v_app.cycle_position_id)
       OR (v_prev.holdings, v_prev.avg_price, v_prev.closing_price)
          IS DISTINCT FROM (v_app.before_holdings, v_app.before_avg_price, v_app.before_closing_price)
       OR (v_last.deposit, v_last.holdings, v_last.avg_price, v_last.closing_price)
          IS DISTINCT FROM (v_prev.deposit + COALESCE(v_app.cash_in_lieu, 0), v_app.applied_holdings, v_app.applied_avg_price, v_app.applied_closing_price) THEN
        RAISE EXCEPTION '반영 뒤에 다른 원장 변경이 있어 되돌리지 않습니다.';
    END IF;

    -- 기록을 먼저 고친다 — 포지션 FK가 ON DELETE CASCADE라 행부터 지우면 기록도 사라져 전략이 막히지 않는다
    UPDATE trading.strategy_split_application
       SET status = 'PENDING', cycle_position_id = NULL, cash_in_lieu = NULL,
           before_holdings = NULL, before_avg_price = NULL, before_closing_price = NULL,
           applied_holdings = NULL, applied_avg_price = NULL, applied_closing_price = NULL,
           applied_by = NULL, applied_at = NULL, updated_at = now()
     WHERE id = v_app.id;
    -- 반영하면서 닫은 거래일을 다시 연다(그 마커만 기록 시각이 반영 시각과 같다) — 남기면 분할 전 체결이 영영 원장에 들어가지 않는다
    DELETE FROM trading.trading_batch_report WHERE strategy_id = v_strategy AND created_at = v_app.applied_at;
    DELETE FROM trading.cycle_position WHERE strategy_cycle_id = v_app.strategy_cycle_id AND created_at >= v_app.applied_at;
END $$;
```

### 패키지 루트 분리 배포

패키지 루트 분리(2026-10, `com.kista.api`/`com.kista.tradingcore`/`com.kista.shared`)는 루트 이동이라 모든 미완료 EPR row가 고아가 된다.
위 "배포 직전 EPR 정리 런북" 절차를 그대로 적용한다.

## 백업/복구 런북

백업·복구·서버 초기 설정은 kista-infra 소관이다 — `kista-infra/README.md` "백업/복구"·"서버 재구축"·"대기 호스트 승격" 참고(여기에 사본을 두지 않는다).

### 복구 뒤 앱 쪽 확인
1. 복원 명령은 `kista-infra/README.md` "백업/복구"를 따른다
2. 복원 후 두 이력 테이블 `flyway_schema_history_api`(root)·`flyway_schema_history_trading`(trading)의 최신 버전이 각각 배포 코드의 `db/migration`·`db/migration-trading` 버전과 일치하는지 확인 — 불일치 시 앱 기동 실패. 2026-11-16 이전 덤프에 남은 옛 공용 `public.flyway_schema_history`는 쓰지 않는 테이블이라 검증 대상이 아니다
3. 앱 재기동 후 `/actuator/health` 200 확인

### 키 백업 (분실 시 복구 불가 — DB 백업과 별도 보관 필수)
- `AES_ENCRYPTION_KEY` — 분실 시 accounts의 암호화 컬럼(계좌번호·API 키) 전체 복호화 불가 → 사용자 재등록 필요
- `JWT_SIGNING_KEY` — 교체·분실해도 RT(DB)로 새 AT를 받는다. 검증 키가 하나라 web·worker가 다른 키로 도는 동안은 401로 로그아웃될 수 있어 두 role을 이어서 교체한다
- `BACKUP_ENCRYPTION_KEY` — 분실 시 Object Storage의 모든 DB 백업 복호화 불가 (백업 자체가 무의미해짐)
- 확인: kista-infra 레포의 GPG 암호화 시크릿 파일에 원본 보관, GH secret은 `gh secret list`로 이름만 확인 가능(값은 안 보임)
