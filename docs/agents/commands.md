## 자주 쓰는 명령어

```bash
./gradlew bootJar                                               # app.jar
./gradlew bootRun --args='--spring.profiles.active=local'      # 로컬 실행(기본 role web)
./gradlew test                                                  # 전체 테스트
./gradlew test --tests 'com.kista.api.architecture.*'           # 아키텍처 가드 전부(ArchUnit·Modulith, tradingcore·shared 클래스 포함)
./gradlew test --tests 'com.kista.tradingcore.trading.domain.*'  # 패키지 단위 필터
grep -l 'failures="[1-9]' build/test-results/test/TEST-*.xml   # 실패 진단은 stdout보다 XML
```
- 한 Gradle 프로젝트라 `--tests`에 서브프로젝트 접두사가 필요 없다
- 배포 스크립트 검증(bats·shellcheck·actionlint) → `.github/CLAUDE.md`
- 로컬 dev 토큰(`POST /api/auth/dev-token` 등)·dev 시드(`scripts/dev-seed/seed.sh`)·매매 로컬 기동(`KISTA_ROLE=all` 또는 web·worker 2프로세스) → `local-dev.md`
- Docker: `docker compose up -d`(PostgreSQL·Redis·Prometheus·Grafana, 앱은 별도 실행), `docker compose down -v`(로컬 DB 초기화)
- 로컬 로그: `logs/kista-api.log`

- `KISTA_ROLE=all` 같은 일회성 override를 원복했으면 재기동 후 실제 동작으로 확인한다 → `local-dev.md` "일회성 role override 원복"
